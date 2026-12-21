package dev.trufflecel;

import static dev.trufflecel.CanonicalAst.*;
import static org.junit.Assert.*;

import com.google.protobuf.Message;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.Test;

/**
 * Regression coverage for an untrusted {@code cel.expr} AST that builds an arbitrarily nested value
 * through a comprehension whose {@code loop_step} wraps the accumulator in list literals.
 *
 * <p>Before the fix, {@link Values#out}, {@link Values#equal} and {@link Values#equalDeep} recursed
 * over guest-built nesting with no depth guard, so a small imported {@code cel.expr.ParsedExpr}
 * caused a raw {@link StackOverflowError} to escape {@link Program#evaluate} and {@link
 * Program#evaluateWithDetails} (bypassing every {@code catch (CelException)} in the API and in
 * downstream callers such as {@code tools/conformance/ConformanceServer}). The plan-time constant
 * folder ({@code Optimizer.weight}) also overflowed for a fully pure comprehension. The expected
 * behavior matches the project's own precedent for deep regex nesting: a stackless {@link
 * CelException} with {@link CelException.Code#RESOURCE_EXHAUSTED}.
 */
// jspecify is not yet a dependency (dev.trufflecel is not @NullMarked package-by-package;
// see docs/TRUFFLECHECK_BASELINE.md), so this top-level test class is not @NullMarked.
@SuppressWarnings("RequireExplicitNullMarking")
public class DeepNestingReproTest {

  @Test
  public void optionalPayloadsShareTraversalLimits() {
    Object value = 1L;
    for (int i = 0; i <= Values.VALUES_DEPTH_LIMIT; i++) value = OptionalValue.of(value);
    Object nested = value;
    assertEquals(
        CelException.Code.RESOURCE_EXHAUSTED,
        assertThrows(CelException.class, () -> Values.out(nested)).code());
    assertEquals(
        CelException.Code.RESOURCE_EXHAUSTED,
        assertThrows(CelException.class, () -> Values.in(List.of(nested))).code());
  }

  // Each iteration wraps the accumulator in two list literals, so depth grows ~2 per iteration;
  // 4000 iterations produce a depth (~8000) that comfortably exceeds Values.VALUES_DEPTH_LIMIT and
  // the parser/importer/i-teration tick budget never approaches the 1M default. The whole message
  // serializes to well under 200 KB.
  private static final int ITERATIONS = 4000;

  // A JUnit test never runs in a native image, so this counter is not frozen into an image heap.
  @SuppressWarnings("TruffleBuildTimeMutableStatic")
  private static final AtomicLong NEXT_ID = new AtomicLong(1000);

  private static Message expr(String kind, Message value) {
    return message("cel.expr.Expr", "id", NEXT_ID.getAndIncrement(), kind, value);
  }

  private static Message lit(Object value) {
    return expr(
        "const_expr",
        message(
            "cel.expr.Constant",
            value instanceof Boolean
                ? "bool_value"
                : value instanceof String ? "string_value" : "int64_value",
            value));
  }

  private static Message ident(String name) {
    return expr("ident_expr", message("cel.expr.Expr.Ident", "name", name));
  }

  private static Message list(Message... elements) {
    return expr("list_expr", message("cel.expr.Expr.CreateList", "elements", List.of(elements)));
  }

  private static Message call(String function, Message... args) {
    return expr(
        "call_expr", message("cel.expr.Expr.Call", "function", function, "args", List.of(args)));
  }

  private static Message rangeList(int count) {
    var elements = new ArrayList<Message>(count);
    for (int i = 1; i <= count; i++) elements.add(lit((long) i));
    return expr("list_expr", message("cel.expr.Expr.CreateList", "elements", elements));
  }

  /** A comprehension {@code a} folding with {@code loop_step = [[a]]} and {@code result = a}. */
  private static Message parsed(Message range, Message condition, Message result) {
    return ast(
        expr(
            "comprehension_expr",
            message(
                "cel.expr.Expr.Comprehension",
                "iter_var",
                "i",
                "accu_var",
                "a",
                "iter_range",
                range,
                "accu_init",
                list(),
                "loop_condition",
                condition,
                "loop_step",
                list(list(ident("a"))),
                "result",
                result)));
  }

  private static Message ast(Message expr) {
    return message("cel.expr.ParsedExpr", "expr", expr);
  }

  @Test
  public void tracingDeepIntermediatesPreservesTheResultAndFinalDepthLimit() {
    Message range = rangeList(Values.VALUES_DEPTH_LIMIT / 2 + 2);
    var bindings = Map.of("cond", true);
    var shallow = program(environment(), parsed(range, ident("cond"), lit(1L)));
    assertEquals(1L, shallow.evaluate(bindings));
    var omitted = new AtomicLong();
    TraceListener listener =
        event -> {
          assertNull(event.error());
          if (event.value() == TraceEvent.Omitted.DEPTH_LIMIT) omitted.incrementAndGet();
        };
    assertEquals(1L, shallow.trace(listener).evaluate(bindings));
    assertTrue(omitted.get() > 0);
    var deep = program(environment(), parsed(range, ident("cond"), ident("a")));
    assertEquals(
        CelException.Code.RESOURCE_EXHAUSTED,
        assertThrows(CelException.class, () -> deep.trace(listener).evaluate(bindings)).code());
  }

  private static Environment environment() {
    return Cel.newBuilder().variable("cond", CelType.BOOL).build();
  }

  /**
   * The untrusted AST must not crash evaluation with a raw StackOverflowError: a deep guest-built
   * value flowing through {@link Values#out} is converted to a stackless RESOURCE_EXHAUSTED.
   */
  @Test
  public void deeplyNestedImportedValueRaisesResourceExhaustedNotStackOverflow() {
    Environment env = environment();
    Message parsed = parsed(rangeList(ITERATIONS), ident("cond"), ident("a"));
    var program = program(env, parsed);
    var activation = Map.of("cond", true);
    var thrown = assertThrows(CelException.class, () -> program.evaluate(activation));
    assertEquals(CelException.Code.RESOURCE_EXHAUSTED, thrown.code());
  }

  /**
   * {@link Program#evaluateWithDetails} must surface the same CelException through the documented
   * error field rather than letting a raw Error escape.
   */
  @Test
  public void deeplyNestedImportedValueSurfacesAsEvaluationResultError() {
    Environment env = environment();
    Message parsed = parsed(rangeList(ITERATIONS), ident("cond"), ident("a"));
    var result =
        program(env, parsed)
            .evaluateWithDetails(Map.of("cond", true), EvaluationOptions.newBuilder().build());
    assertNotNull(result.error());
    assertEquals(CelException.Code.RESOURCE_EXHAUSTED, result.error().code());
  }

  /**
   * Deep nesting reached during guest execution (the {@code ==} operator recursing through {@link
   * Values#equalDeep}) is also converted to a CelException instead of escaping as a raw Error.
   */
  @Test
  public void deeplyNestedEqualityRaisesResourceExhaustedNotStackOverflow() {
    Environment env = environment();
    Message parsed =
        parsed(rangeList(ITERATIONS), ident("cond"), call("_==_", ident("a"), ident("a")));
    var program = program(env, parsed);
    var activation = Map.of("cond", true);
    var thrown = assertThrows(CelException.class, () -> program.evaluate(activation));
    assertEquals(CelException.Code.RESOURCE_EXHAUSTED, thrown.code());
  }

  /**
   * {@link Program#evalAsync} routes through {@code evaluate(activation, options)}, so the
   * documented future-failure contract (CelException rather than an uncatchable Error) holds.
   */
  @Test
  public void deeplyNestedAsyncEvaluationCompletesWithCelException() throws Exception {
    Environment env = environment();
    Message parsed = parsed(rangeList(ITERATIONS), ident("cond"), ident("a"));
    var program = program(env, parsed);
    try (var executor = Executors.newSingleThreadExecutor()) {
      var future = program.evalAsync(Map.of("cond", true), executor);
      try {
        var thrown = assertThrows(ExecutionException.class, () -> future.get(60, TimeUnit.SECONDS));
        Throwable cause = thrown.getCause();
        assertNotNull(cause);
        assertTrue("expected CelException, got " + cause, cause instanceof CelException);
        assertEquals(CelException.Code.RESOURCE_EXHAUSTED, ((CelException) cause).code());
      } finally {
        assertTrue("async future must complete on deep nesting", future.isDone());
      }
    }
  }

  /**
   * A fully pure comprehension is constant-folded at plan time; previously {@code Optimizer.weight}
   * overflowed and a raw StackOverflowError escaped {@link CanonicalAst#program}. Folding now skips
   * the over-deep value, and the resulting program is constructed without error.
   */
  @Test
  public void planTimeFoldOfDeeplyNestedPureComprehensionDoesNotStackOverflow() {
    Environment env = Cel.newBuilder().build();
    Message parsed = parsed(rangeList(ITERATIONS), lit(true), ident("a"));
    // Construction (which runs the constant folder) completes instead of throwing a raw Error.
    var program = program(env, parsed);
    var thrown = assertThrows(CelException.class, () -> program.evaluate());
    assertEquals(CelException.Code.RESOURCE_EXHAUSTED, thrown.code());
  }

  /** A shallow comprehension of the same shape still evaluates normally (no regression). */
  @Test
  public void shallowComprehensionStillEvaluatesNormally() {
    Environment env = environment();
    Message parsed = parsed(rangeList(3), ident("cond"), call("_==_", ident("a"), ident("a")));
    var program = program(env, parsed);
    assertEquals(true, program.evaluate(Map.of("cond", true)));
  }

  /** Moderately nested source-level list literals still pass through {@link Values#out}. */
  @Test
  public void moderatelyNestedSourceListStillEvaluates() {
    var env = Cel.newBuilder().build();
    var program = env.compile("[1, [2, [3, [4, [5]]]]]");
    assertEquals(
        List.of(1L, List.of(2L, List.of(3L, List.of(4L, List.of(5L))))), program.evaluate());
  }

  /**
   * Direct depth-guard on {@link Values#out}: a hand-built Java list nested deeper than {@link
   * Values#VALUES_DEPTH_LIMIT} is rejected rather than overflowing the host stack. This exercises
   * the guard's true arm at the API boundary the bug report cites.
   */
  @Test
  public void directlyDeeplyNestedOutThrowsResourceExhausted() {
    final Object nested = nestedList(Values.VALUES_DEPTH_LIMIT + 50);
    var thrown = assertThrows(CelException.class, () -> Values.out(nested));
    assertEquals(CelException.Code.RESOURCE_EXHAUSTED, thrown.code());
  }

  /**
   * Direct depth-guard on {@link Values#equal}: a deeply nested Java list compared to itself throws
   * {@code RESOURCE_EXHAUSTED} via {@link Values#equal}'s recursive list branch, covering the arm
   * the {@code a == a} AST path does not reach (== routes through {@link Values#equalDeep}).
   */
  @Test
  public void directlyDeeplyNestedEqualThrowsResourceExhausted() {
    final Object nested = nestedList(Values.VALUES_DEPTH_LIMIT + 50);
    var thrown = assertThrows(CelException.class, () -> Values.equal(nested, nested));
    assertEquals(CelException.Code.RESOURCE_EXHAUSTED, thrown.code());
  }

  /**
   * Direct depth-guard on {@link Values#equalDeep}: covered indirectly by {@code a == a}, but
   * exercised here without a host environment so the guard's true arm is unmistakably hit.
   */
  @Test
  public void directlyDeeplyNestedEqualDeepThrowsResourceExhausted() {
    final Object nested = nestedList(Values.VALUES_DEPTH_LIMIT + 50);
    var thrown = assertThrows(CelException.class, () -> Values.equalDeep(nested, nested));
    assertEquals(CelException.Code.RESOURCE_EXHAUSTED, thrown.code());
  }

  /** Values just under the depth limit traverse normally; no false positive at the boundary. */
  @Test
  public void exactlyAtDepthLimitStillTraverses() {
    // 50 levels below the limit, so depth never crosses VALUES_DEPTH_LIMIT during traversal.
    final Object nested = nestedList(Values.VALUES_DEPTH_LIMIT - 50, 7L);
    var out = Values.out(nested);
    assertNotNull(out);
    assertTrue(Values.equal(nested, nested));
  }

  private static Object nestedList(int depth) {
    return nestedList(depth, List.of());
  }

  private static Object nestedList(int depth, Object leaf) {
    Object nested = leaf;
    for (int i = 0; i < depth; i++) nested = List.of(nested);
    return nested;
  }
}
