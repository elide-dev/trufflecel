package dev.trufflecel;

import static java.util.Objects.requireNonNull;
import static org.junit.Assert.*;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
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
 * <p>Before the fix, {@code Re2Regex.Re2.find} and {@code Re2Regex.Re2.apply} had no backstop, so a
 * raw {@link StackOverflowError} escaped {@code Program.evaluate}/{@code evalAsync}. These tests
 * drive {@code find}, {@code regex.extract}, {@code regex.extractAll}, {@code regex.replace} and
 * {@code matches} with such a pattern on deliberately small stacks (where the overflow is
 * deterministic) and confirm a {@code CelException} with code {@code RESOURCE_EXHAUSTED} is raised
 * rather than a raw {@link Error}.
 */
public class Re2FlatPatternReproTest {

  // Nesting depth 0, programSize ~ ANCHORS + 2, so it passes the compile-side guards. Each anchor
  // compiles to one EMPTY_WIDTH (epsilon) instruction chained to the next, producing N-deep
  // recursion in RE2/J's Machine.add at match time.
  private static final int ANCHORS = 9000;

  private static String flatAnchors() {
    return "^".repeat(ANCHORS);
  }

  @Test
  public void stackOverflowDuringFindIsConvertedToResourceExhausted() throws InterruptedException {
    // Compile on the default stack (RE2/J's parser handles concatenation iteratively, so a flat
    // pattern compiles on a small stack); then drive the recursive matcher on a small stack where
    // the overflow is deterministic, and confirm the backstop converts it to a CelException.
    Regex.Compiled compiled = Regex.compile(flatAnchors(), 10000);
    var thrown = findOnStack(compiled, "x", 128L * 1024L);
    assertNotNull("small-stack find must throw", thrown);
    assertTrue("expected CelException, got " + thrown.getClass(), thrown instanceof CelException);
    assertEquals(CelException.Code.RESOURCE_EXHAUSTED, ((CelException) thrown).code());
  }

  @Test
  public void stackOverflowDuringRegexExtractIsConvertedToResourceExhausted()
      throws InterruptedException {
    var env = Cel.newBuilder().variable("s", CelType.STRING).variable("p", CelType.STRING).build();
    var program = env.compile("regex.extract(s, p)");
    var bindings = Map.<String, Object>of("s", "x", "p", flatAnchors());
    var thrown = evaluateOnStack(program, bindings, 512L * 1024L);
    assertNotNull("small-stack evaluation must throw", thrown);
    assertTrue("expected CelException, got " + thrown.getClass(), thrown instanceof CelException);
    assertEquals(CelException.Code.RESOURCE_EXHAUSTED, ((CelException) thrown).code());
  }

  @Test
  public void stackOverflowDuringRegexExtractAllIsConvertedToResourceExhausted()
      throws InterruptedException {
    var env = Cel.newBuilder().variable("s", CelType.STRING).variable("p", CelType.STRING).build();
    var program = env.compile("regex.extractAll(s, p)");
    var bindings = Map.<String, Object>of("s", "x", "p", flatAnchors());
    var thrown = evaluateOnStack(program, bindings, 512L * 1024L);
    assertNotNull("small-stack evaluation must throw", thrown);
    assertTrue("expected CelException, got " + thrown.getClass(), thrown instanceof CelException);
    assertEquals(CelException.Code.RESOURCE_EXHAUSTED, ((CelException) thrown).code());
  }

  @Test
  public void stackOverflowDuringRegexReplaceIsConvertedToResourceExhausted()
      throws InterruptedException {
    var env = Cel.newBuilder().variable("s", CelType.STRING).variable("p", CelType.STRING).build();
    var program = env.compile("regex.replace(s, p, 'x')");
    var bindings = Map.<String, Object>of("s", "x", "p", flatAnchors());
    var thrown = evaluateOnStack(program, bindings, 512L * 1024L);
    assertNotNull("small-stack evaluation must throw", thrown);
    assertTrue("expected CelException, got " + thrown.getClass(), thrown instanceof CelException);
    assertEquals(CelException.Code.RESOURCE_EXHAUSTED, ((CelException) thrown).code());
  }

  @Test
  public void stackOverflowDuringMatchesIsConvertedToResourceExhausted()
      throws InterruptedException {
    // Default regexParserTreeLimit routes dynamic matches through RE2/J's find; a flat anchor chain
    // overflows the matcher on a small stack.
    var env = Cel.newBuilder().variable("s", CelType.STRING).variable("p", CelType.STRING).build();
    var program = env.compile("s.matches(p)");
    var bindings = Map.<String, Object>of("s", "x", "p", flatAnchors());
    var thrown = evaluateOnStack(program, bindings, 512L * 1024L);
    assertNotNull("small-stack evaluation must throw", thrown);
    assertTrue("expected CelException, got " + thrown.getClass(), thrown instanceof CelException);
    assertEquals(CelException.Code.RESOURCE_EXHAUSTED, ((CelException) thrown).code());
  }

  @Test
  public void asyncFlatPatternEvaluationCompletesWithCelExceptionNotRawError()
      throws InterruptedException {
    var env = Cel.newBuilder().variable("s", CelType.STRING).variable("p", CelType.STRING).build();
    var program = env.compile("regex.extract(s, p)");
    var bindings = Map.<String, Object>of("s", "x", "p", flatAnchors());
    var thrown = evalAsyncOnStack(program, bindings, 128L * 1024L);
    assertNotNull("small-stack async evaluation must throw", thrown);
    assertTrue(
        "expected ExecutionException, got " + thrown.getClass(),
        thrown instanceof ExecutionException);
    var cause = requireNonNull(((ExecutionException) thrown).getCause());
    assertTrue(
        "expected CelException cause, got " + cause.getClass(), cause instanceof CelException);
    assertEquals(CelException.Code.RESOURCE_EXHAUSTED, ((CelException) cause).code());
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

  private static Throwable findOnStack(Regex.Compiled compiled, String text, long stackSize)
      throws InterruptedException {
    var ref = new AtomicReference<Throwable>();
    var done = new CountDownLatch(1);
    var t =
        new Thread(
            null,
            () -> {
              try {
                compiled.find(text);
              } catch (Throwable e) {
                ref.set(e);
              } finally {
                done.countDown();
              }
            },
            "re2-find-" + stackSize,
            stackSize);
    t.start();
    done.await(30, TimeUnit.SECONDS);
    return ref.get();
  }

  private static Throwable evaluateOnStack(Program program, Map<String, ?> bindings, long stackSize)
      throws InterruptedException {
    var ref = new AtomicReference<Throwable>();
    var done = new CountDownLatch(1);
    var t =
        new Thread(
            null,
            () -> {
              try {
                program.evaluate(bindings);
              } catch (Throwable e) {
                ref.set(e);
              } finally {
                done.countDown();
              }
            },
            "cel-eval-" + stackSize,
            stackSize);
    t.start();
    done.await(30, TimeUnit.SECONDS);
    return ref.get();
  }

  private static Throwable evalAsyncOnStack(
      Program program, Map<String, ?> bindings, long stackSize) throws InterruptedException {
    var ref = new AtomicReference<Throwable>();
    var done = new CountDownLatch(1);
    var t =
        new Thread(
            null,
            () -> {
              try {
                Executor inline = Runnable::run;
                program.evalAsync(bindings, inline).get(30, TimeUnit.SECONDS);
              } catch (InterruptedException e) {
                ref.set(e);
                Thread.currentThread().interrupt();
              } catch (Throwable e) {
                ref.set(e);
              } finally {
                done.countDown();
              }
            },
            "cel-async-" + stackSize,
            stackSize);
    t.start();
    done.await(30, TimeUnit.SECONDS);
    return ref.get();
  }
}
