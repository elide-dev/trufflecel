package dev.trufflecel;

import static org.junit.Assert.*;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.Test;

public class Re2NestedPatternReproTest {

  @Test
  public void countedExpansionIsBoundedBeforeCompilation() {
    var env = Cel.newBuilder().variable("p", CelType.STRING).build();
    String pattern = "(a{400}){300}";
    assertEquals(
        CelException.Code.RESOURCE_EXHAUSTED,
        assertThrows(CelException.class, () -> env.compile("'a'.matches('" + pattern + "')"))
            .code());
    var program = env.compile("'a'.matches(p)");
    for (String input : List.of(pattern, "(a{400,}){1,300}", "(a{400})(?i){300}")) {
      var error = assertThrows(CelException.class, () -> program.evaluate(Map.of("p", input)));
      assertEquals(CelException.Code.RESOURCE_EXHAUSTED, error.code());
      assertTrue(error.getMessage().contains("expansion limit"));
    }
  }

  @Test
  public void expansionCountsRespectRe2Syntax() {
    assertTrue(Regex.compile("(a{2,3}){2}", 100).find("aaaa"));
    assertTrue(Regex.compile("a{0}b{1,}c{2}", 100).find("bcc"));
    assertTrue(Regex.compile("(?i)a{2}", 100).find("AA"));
    assertTrue(Regex.compile("\\Q(a{400}){300}\\E", 100).find("(a{400}){300}"));
    assertTrue(Regex.compile("\\x{61}{2}", 100).find("aa"));
    assertTrue(Regex.compile("[\\d]{2}", 100).find("12"));
    assertTrue(Regex.compile("\\Q(a", 100).find("(a"));
    assertTrue(Regex.compile("\\Qabc", 100).find("abc"));
    assertTrue(Regex.compile("a\\Q\\E{2}", 100).find("aa"));
    assertTrue(Regex.compile("[^]({}]{2}", 100).find("ab"));
    assertTrue(Regex.compile("[[:digit:]()]{2}", 100).find("12"));
    assertTrue(Regex.compile("[[:]{2}", 100).find("::"));
    for (String invalid : List.of("a{1001}", "a{2,1}", "a{2})", "[(", "\\x{")) {
      assertEquals(
          CelException.Code.INVALID_ARGUMENT,
          assertThrows(CelException.class, () -> Regex.compile(invalid, 100)).code());
    }
  }

  private static String nested(int depth) {
    return "(".repeat(depth) + "a" + ")".repeat(depth);
  }

  @Test
  public void deeplyNestedConstantPatternIsRejectedAsCelExceptionNotStackOverflow() {
    var env = Cel.newBuilder().variable("s", CelType.STRING).build();
    var source = "s.matches('" + nested(5000) + "')";
    var thrown = assertThrows(CelException.class, () -> env.compile(source));
    assertEquals(CelException.Code.RESOURCE_EXHAUSTED, thrown.code());
  }

  @Test
  public void deeplyNestedDynamicPatternSyncIsRejectedAsCelExceptionNotStackOverflow() {
    var env = Cel.newBuilder().variable("s", CelType.STRING).variable("p", CelType.STRING).build();
    var program = env.compile("s.matches(p)");
    var bindings = Map.of("s", "a", "p", nested(5000));
    var thrown = assertThrows(CelException.class, () -> program.evaluate(bindings));
    assertEquals(CelException.Code.RESOURCE_EXHAUSTED, thrown.code());
  }

  @Test
  public void deeplyNestedDynamicPatternAsyncCompletesExceptionallyWithoutHanging()
      throws Exception {
    var env = Cel.newBuilder().variable("s", CelType.STRING).variable("p", CelType.STRING).build();
    var program = env.compile("s.matches(p)");
    try (var executor = Executors.newSingleThreadExecutor()) {
      var future = program.evalAsync(Map.of("s", "a", "p", nested(20000)), executor);
      try {
        var thrown = assertThrows(ExecutionException.class, () -> future.get(30, TimeUnit.SECONDS));
        assertTrue(thrown.getCause() instanceof CelException);
        assertEquals(
            CelException.Code.RESOURCE_EXHAUSTED, ((CelException) thrown.getCause()).code());
      } finally {
        assertTrue("async future must complete even on a hostile pattern", future.isDone());
      }
    }
  }

  @Test
  public void asyncEvaluationCompletesExceptionallyOnRawError() throws Exception {
    var env =
        Cel.newBuilder()
            .variable("x", CelType.INT)
            .function(
                "bomb",
                List.of(CelType.INT),
                CelType.INT,
                args -> {
                  throw new StackOverflowError("simulated overflow");
                })
            .build();
    var program = env.compile("bomb(x)");
    try (var executor = Executors.newSingleThreadExecutor()) {
      var future = program.evalAsync(Map.of("x", 1L), executor);
      try {
        var thrown = assertThrows(ExecutionException.class, () -> future.get(30, TimeUnit.SECONDS));
        assertTrue(thrown.getCause() instanceof StackOverflowError);
      } finally {
        assertTrue("async future must complete on a raw Error", future.isDone());
      }
    }
  }

  @Test
  public void shallowlyNestedPatternsStillCompileAndMatch() {
    var env = Cel.newBuilder().variable("s", CelType.STRING).build();
    for (int depth : List.of(0, 1, 5, 50, 200)) {
      var program = env.compile("s.matches('" + nested(depth) + "')");
      assertTrue("depth " + depth, program.test(Map.of("s", "a")));
      assertFalse("depth " + depth, program.test(Map.of("s", "b")));
    }
  }

  @Test
  public void escapesAndCharacterClassesDoNotInflateNestingDepth() {
    assertTrue(Regex.compile("[(]".repeat(2000), 10000).find("(".repeat(2000)));
    assertTrue(Regex.compile("\\(".repeat(2000), 10000).find("(".repeat(2000)));
    // An escape inside a character class must not be treated as a group open/close.
    assertTrue(Regex.compile("[\\d]", 10000).find("1"));
    assertTrue(Regex.compile("[a\\-z]", 10000).find("-"));
  }

  @Test
  public void stackOverflowDuringCompileIsConvertedToResourceExhausted()
      throws InterruptedException {
    // Depth 1000 passes the nesting guard (max <= MAX_NESTING_DEPTH) and compiles on a
    // normal stack, but RE2/J's recursive compile pipeline overflows a deliberately small
    // stack; the backstop catch must convert that StackOverflowError into a CelException
    // rather than letting a raw Error escape.
    String pattern = nested(1000);
    assertNull("pattern compiles on a default stack", compileOnStack(pattern, 0L));
    var thrown = compileOnStack(pattern, 128L * 1024L);
    assertNotNull("small-stack compile must throw", thrown);
    assertTrue(thrown instanceof CelException);
    assertEquals(CelException.Code.RESOURCE_EXHAUSTED, ((CelException) thrown).code());
  }

  private static Throwable compileOnStack(String pattern, long stackSize)
      throws InterruptedException {
    var ref = new AtomicReference<Throwable>();
    var done = new CountDownLatch(1);
    var t =
        new Thread(
            null,
            () -> {
              try {
                Regex.compile(pattern, 10000);
              } catch (Throwable e) {
                ref.set(e);
              } finally {
                done.countDown();
              }
            },
            "re2-compile-" + stackSize,
            stackSize);
    t.start();
    done.await(30, TimeUnit.SECONDS);
    return ref.get();
  }
}
