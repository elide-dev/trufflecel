package dev.trufflecel;

import static org.junit.Assert.*;

import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.junit.Test;

/**
 * Regression tests for match-time (evaluation-side) stack overflow in the RE2/J backend.
 *
 * <p>The compile side converts a {@link StackOverflowError} from RE2/J's recursive compile pipeline
 * into a {@code CelException} with code {@code RESOURCE_EXHAUSTED}. RE2/J's <em>matcher</em> is
 * also recursive ({@code Machine.add}), and its recursion depth follows epsilon-instruction chains
 * whose length is bounded by the program size, not by the parenthesis-nesting guard. A flat pattern
 * such as {@code "^" } repeated N times has nesting depth 0 and a {@code programSize} of roughly
 * N+2, so it passes every compile-side guard but still drives {@code Machine.add} N frames deep at
 * {@code find()} time.
 *
 * <p>The JVM can round up thread stack sizes and optimize recursive frames. Check the exact result
 * if a match fits, or the CEL resource error if it exhausts the stack.
 */
public class Re2FlatPatternReproTest {
  @Test
  public void matchTimeOverflowIsBounded()
      throws InterruptedException, ExecutionException, TimeoutException {
    String pattern = "^".repeat(9000);
    var compiled = Regex.compile(pattern, 10000);
    checkOnSmallStack(true, () -> compiled.find("x"));
    var env = Cel.newBuilder().variable("s", CelType.STRING).variable("p", CelType.STRING).build();
    var bindings = Map.<String, Object>of("s", "x", "p", pattern);
    var extract = env.compile("regex.extract(s, p)");
    checkOnSmallStack(OptionalValue.of(""), () -> extract.evaluate(bindings));
    checkOnSmallStack(
        OptionalValue.of(""),
        () -> {
          try {
            return extract.evalAsync(bindings, Runnable::run).get(30, TimeUnit.SECONDS);
          } catch (ExecutionException failure) {
            if (failure.getCause() instanceof CelException error) throw error;
            throw failure;
          }
        });
    var all = env.compile("regex.extractAll(s, p)");
    checkOnSmallStack(List.of(""), () -> all.evaluate(bindings));
    var replace = env.compile("regex.replace(s, p, 'x')");
    checkOnSmallStack("xx", () -> replace.evaluate(bindings));
    var matches = env.compile("s.matches(p)");
    checkOnSmallStack(true, () -> matches.evaluate(bindings));
  }

  private static void checkOnSmallStack(Object expected, Callable<Object> action)
      throws InterruptedException, ExecutionException, TimeoutException {
    var task = new FutureTask<>(action);
    new Thread(null, task, "regex-small-stack", 512L * 1024L).start();
    try {
      assertEquals(expected, task.get(30, TimeUnit.SECONDS));
    } catch (ExecutionException failure) {
      if (!(failure.getCause() instanceof CelException error)) throw failure;
      assertEquals(CelException.Code.RESOURCE_EXHAUSTED, error.code());
    }
  }

  @Test
  public void flatAnchorPatternsStillMatchCorrectly() {
    // The backstop must not fire for patterns that match within an ordinary stack.
    for (int anchors : List.of(1, 5, 50, 200, 500)) {
      var compiled = Regex.compile("^".repeat(anchors), 10000);
      assertTrue("anchors " + anchors, compiled.find("abc"));
      assertTrue("anchors " + anchors, compiled.find("hello"));
    }
  }

  @Test
  public void flatAnchorChainExceedingProgramSizeIsRejectedAtCompile() {
    var thrown = assertThrows(CelException.class, () -> Regex.compile("^".repeat(20000), 10000));
    assertEquals(CelException.Code.RESOURCE_EXHAUSTED, thrown.code());
  }

  @Test
  public void regexExtractWithShallowFlatPatternStillWorks() {
    // End-to-end happy path: extract and replace honor flat patterns that fit an ordinary stack.
    assertTrue(Cel.compile("regex.extract('abc', 'b').hasValue()").test());
    assertEquals("axc", Cel.compile("regex.replace('abc', 'b', 'x')").evaluate(Map.of()));
  }
}
