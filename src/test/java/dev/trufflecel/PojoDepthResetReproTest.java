package dev.trufflecel;

import static org.junit.Assert.*;

import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.Test;
import org.jspecify.annotations.Nullable;

/**
 * Regression coverage for the depth counter resetting across {@link PojoType.Value} boundaries in
 * {@link Values#equal} and {@link Values#equalDeep}.
 *
 * <p>The pojo branch of the depth-tracked {@code equal(Object, Object, int)} previously passed a
 * literal {@code 0} instead of {@code depth + 1}, and {@code equalDeep}'s pojo branch delegated to
 * the depth-0 {@code equal(Object, Object)}, so a deeply nested {@link PojoType.Value} chain never
 * accumulated nesting depth. Such a chain compared successfully past {@link
 * Values#VALUES_DEPTH_LIMIT} (returning {@code true}), and a sufficiently deep chain escaped {@link
 * Program#evaluate} as a raw {@link StackOverflowError} instead of a stackless {@link CelException}
 * with code {@link CelException.Code#RESOURCE_EXHAUSTED} — the documented contract of the depth
 * guard, already enforced for lists, maps and optionals by {@link DeepNestingReproTest}.
 *
 * <p>The expected behavior is identical to the sibling recursive branches: {@code
 * RESOURCE_EXHAUSTED} ("value nesting depth limit exceeded") once the chain exceeds {@code
 * VALUES_DEPTH_LIMIT}. A {@link PojoType} subclass whose {@code snapshotFields} embeds a
 * previously-built {@link PojoType.Value} verbatim (a public extension point) grows a chain by one
 * shallow shell per {@code snapshot} call, so chain construction itself never overflows; the depth
 * guard is the only defense once such a chain is bound (via {@link Activation#snapshot}, where
 * {@link Values#in} passes a {@link PojoType.Value} through unaudited).
 */
// dev.trufflecel is not @NullMarked package-by-package (see docs/TRUFFLECHECK_BASELINE.md), so this
// top-level test class is not @NullMarked; the @Nullable on the LinkedPojo.prev field below is the
// only jspecify annotation used, narrowing that single host-typed field to the design's leaf
// sentinel.
@SuppressWarnings("RequireExplicitNullMarking")
public class PojoDepthResetReproTest {

  /**
   * A {@link PojoType} that wraps the previously-snapshotted {@link PojoType.Value} under a single
   * {@code next} field. {@link PojoType.SnapshotContext#object} does not re-inspect a {@link
   * PojoType.Value} returned by {@code snapshotFields} (only {@code construct}'s {@code owned()}
   * path does, via {@code inspectOwned}), so each {@link PojoType#snapshot} call grows the chain by
   * exactly one shallow shell and construction never recurses into the prior levels.
   */
  private static final class LinkedPojo extends PojoType<Object> {
    // Null leaf sentinel; assigned externally per wrap level in deepPojoChain below, and the
    // == null arm distinguishes the leaf from its wraps. The declared type comes from the
    // @NullMarked main package PojoType.Value, so the field is @Nullable to match the design.
    private PojoType.@Nullable Value prev;

    LinkedPojo() {
      super("Linked", Map.of("next", CelType.DYN));
    }

    @Override
    protected Map<String, Object> snapshotFields(Object value, SnapshotContext context) {
      return prev == null ? Map.<String, Object>of() : Map.<String, Object>of("next", prev);
    }
  }

  /**
   * Builds a chain of {@code depth + 1} {@link PojoType.Value} levels (one leaf plus {@code depth}
   * wraps).
   */
  private static PojoType.Value deepPojoChain(int depth) {
    var type = new LinkedPojo();
    // The leaf holds no fields, so every recursive level of Values.equal/equalDeep exercises only
    // the PojoType.Value branch (no list/map/optional/scalar arm is mixed in).
    PojoType.Value link = type.snapshot(new Object(), 1_000_000, 10_000_000);
    for (int i = 0; i < depth; i++) {
      type.prev = link;
      link = type.snapshot(new Object(), 1_000_000, 10_000_000);
    }
    return link;
  }

  /**
   * Direct depth-guard on {@link Values#equal}: a {@link PojoType.Value} chain nested deeper than
   * {@link Values#VALUES_DEPTH_LIMIT} compares to itself via the pojo branch and must raise {@code
   * RESOURCE_EXHAUSTED} rather than returning {@code true}. Before the fix the pojo branch passed a
   * literal {@code 0}, so the counter reset on every level and this returned {@code true}.
   */
  @Test
  public void deeplyNestedPojoEqualThrowsResourceExhausted() {
    final PojoType.Value chain = deepPojoChain(Values.VALUES_DEPTH_LIMIT + 50);
    var thrown = assertThrows(CelException.class, () -> Values.equal(chain, chain));
    assertEquals(CelException.Code.RESOURCE_EXHAUSTED, thrown.code());
  }

  /**
   * Direct depth-guard on {@link Values#equalDeep}: the same chain compared through {@code
   * equalDeep} (no registered object type, so the pojo branch is entered directly) must raise
   * {@code RESOURCE_EXHAUSTED}. Before the fix the pojo branch delegated to depth-0 {@code equal(x,
   * y)}, resetting the counter and returning {@code true}.
   */
  @Test
  public void deeplyNestedPojoEqualDeepThrowsResourceExhausted() {
    final PojoType.Value chain = deepPojoChain(Values.VALUES_DEPTH_LIMIT + 50);
    var thrown = assertThrows(CelException.class, () -> Values.equalDeep(chain, chain));
    assertEquals(CelException.Code.RESOURCE_EXHAUSTED, thrown.code());
  }

  /**
   * End-to-end: a deep {@link PojoType.Value} chain bound as an activation variable (passed through
   * {@link Values#in} unaudited) and compared via the guest {@code ==} operator must surface {@code
   * RESOURCE_EXHAUSTED} from {@link Program#evaluate}. With a registered {@link PojoType} the
   * {@code ==} operator routes through {@code ObjectType.equal} → {@link Values#equal(Object,
   * Object)}, whose pojo branch now accumulates depth; before the fix a raw {@link
   * StackOverflowError} escaped for chains deep enough to overflow the host stack.
   */
  @Test
  public void deeplyNestedPojoEqualityRaisesResourceExhaustedNotStackOverflow() {
    var type = new LinkedPojo();
    Environment env =
        type.register(Cel.newBuilder())
            .variable("a", CelType.of("Linked"))
            .variable("b", CelType.of("Linked"))
            .build();
    var program = env.compile("a == b");
    final PojoType.Value chain = deepPojoChain(Values.VALUES_DEPTH_LIMIT + 50);
    var activation = Map.of("a", chain, "b", chain);
    var thrown = assertThrows(CelException.class, () -> program.evaluate(activation));
    assertEquals(CelException.Code.RESOURCE_EXHAUSTED, thrown.code());
  }

  /**
   * {@link Program#evaluateWithDetails} must surface the same {@link CelException} through the
   * documented error field instead of letting a raw {@link Error} escape.
   */
  @Test
  public void deeplyNestedPojoEqualitySurfacesAsEvaluationResultError() {
    var type = new LinkedPojo();
    Environment env =
        type.register(Cel.newBuilder())
            .variable("a", CelType.of("Linked"))
            .variable("b", CelType.of("Linked"))
            .build();
    var program = env.compile("a == b");
    final PojoType.Value chain = deepPojoChain(Values.VALUES_DEPTH_LIMIT + 50);
    var result =
        program.evaluateWithDetails(
            Map.of("a", chain, "b", chain), EvaluationOptions.newBuilder().build());
    assertNotNull(result.error());
    assertEquals(CelException.Code.RESOURCE_EXHAUSTED, result.error().code());
  }

  /**
   * {@link Program#evalAsync} routes through {@code evaluate}, so the documented future-failure
   * contract (a {@link CelException}, not an uncatchable {@link Error}) holds for deep pojo
   * equality. Before the fix the future completed exceptionally with a raw {@link
   * StackOverflowError} for chains deep enough to overflow the executor thread's stack.
   */
  @Test
  public void deeplyNestedPojoAsyncEvaluationCompletesWithCelException() throws Exception {
    var type = new LinkedPojo();
    Environment env =
        type.register(Cel.newBuilder())
            .variable("a", CelType.of("Linked"))
            .variable("b", CelType.of("Linked"))
            .build();
    var program = env.compile("a == b");
    final PojoType.Value chain = deepPojoChain(Values.VALUES_DEPTH_LIMIT + 50);
    try (var executor = Executors.newSingleThreadExecutor()) {
      var future = program.evalAsync(Map.of("a", chain, "b", chain), executor);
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
   * Values well under the depth limit traverse normally; no false positive at the boundary,
   * matching {@link DeepNestingReproTest#exactlyAtDepthLimitStillTraverses} for the pojo branch.
   */
  @Test
  public void shallowPojoChainStillComparesEqual() {
    final PojoType.Value chain = deepPojoChain(Values.VALUES_DEPTH_LIMIT - 50);
    assertTrue(Values.equal(chain, chain));
    assertEquals(Boolean.TRUE, Values.equalDeep(chain, chain));
  }

  /**
   * Two distinct but structurally-equal pojo chains compare equal, confirming the field recursion
   * still compares nested values (not just object identity) after the depth fix.
   */
  @Test
  public void distinctEqualShallowPojoChainsCompareEqual() {
    final PojoType.Value a = deepPojoChain(50);
    final PojoType.Value b = deepPojoChain(50);
    assertTrue(Values.equal(a, b));
    assertEquals(Boolean.TRUE, Values.equalDeep(a, b));
  }

  /**
   * Pojos with differing type names remain unequal, confirming the typeName short-circuit is
   * unchanged by the depth fix.
   */
  @Test
  public void differentlyTypedPojosAreUnequal() {
    var a = new LinkedPojo();
    PojoType.Value left = a.snapshot(new Object(), 1_000_000, 10_000_000);
    var b =
        new PojoType<Object>("Other", Map.of("next", CelType.DYN)) {
          @Override
          protected Map<String, Object> snapshotFields(Object value, SnapshotContext context) {
            return Map.<String, Object>of();
          }
        };
    PojoType.Value right = b.snapshot(new Object(), 1_000_000, 10_000_000);
    assertFalse(Values.equal(left, right));
    assertEquals(Boolean.FALSE, Values.equalDeep(left, right));
  }
}
