package dev.trufflecel;

import static org.junit.Assert.*;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.Test;

/**
 * Regression test for the per-evaluation {@code PartialState.walked} flag.
 *
 * <p>The flag deciding whether an attribute read's candidate names include container-qualified
 * spellings was a single mutable per-evaluation field, overwritten by every root read and never
 * restored with an attribute path. Hops on one variable's path were then pattern-matched using
 * another read's walk state, so the same receiver produced different pattern-match results
 * depending on an unrelated sibling read (an {@code INDEX} key or a comprehension body sibling):
 * declared unknown attributes were silently resolved from the activation (wrongly-complete partial
 * results) or spuriously reported as {@link Unknown}s.
 *
 * <p>The walk state now travels with the attribute path: it is recorded alongside {@code attribute}
 * at every root read, saved into {@link PartialState.Slot} (so {@code readStored} restores both),
 * and restored together with the cached attribute by {@code cel.bind}, {@code cel.block} and
 * comprehensions. A parse-only bare name matches both spellings and an absolute (".x") name only
 * the bare one, deterministically, regardless of sibling reads.
 */
// jspecify is not a direct test dependency (Gazelle drops it), so this class is not @NullMarked;
// see docs/TRUFFLECHECK_BASELINE.md and DeepPatternReproTest.
@SuppressWarnings("RequireExplicitNullMarking")
public final class PartialWalkStateReproTest {

  private static Environment acme() {
    return Cel.newBuilder().container("acme").inferVariables(true).build();
  }

  // --- Evidence 1: an absolute INDEX key must not flip the receiver's match (false negative) ----

  /** A bare INDEX key is the control: the declared deep pattern surfaces an Unknown. */
  @Test
  public void indexWithBareKeySurfacesUnknown() {
    Environment env = acme();
    var pattern = AttributePattern.of("acme.m").qualify(0L).qualify("b");
    var activation =
        PartialActivation.of(Map.of("acme.m", map(0L, map("b", 42L)), "a", 0L), pattern);
    var partial = env.parse("m[a].b").partialEvaluate(activation);
    assertNull(partial.error());
    assertEquals(Unknown.of("m[0].b"), partial.value());
    assertEquals(Set.of("m[0].b"), partial.unknownAttributes());
    assertFalse("bare key control should be incomplete", partial.isComplete());
  }

  /**
   * An absolute (".a") INDEX key executes after the receiver's root read and previously overwrote
   * the shared walk flag, so the container-qualified pattern silently stopped matching and the
   * activation-supplied value was returned. The receiver's walk state is now carried with its
   * attribute path, so the pattern matches and a retryable Unknown is surfaced.
   */
  @Test
  public void indexWithAbsoluteKeySurfacesSameUnknownAsBareKey() {
    Environment env = acme();
    var pattern = AttributePattern.of("acme.m").qualify(0L).qualify("b");
    var activation =
        PartialActivation.of(Map.of("acme.m", map(0L, map("b", 42L)), "a", 0L), pattern);
    var partial = env.parse("m[.a].b").partialEvaluate(activation);
    assertNull(
        "absolute key must not dead-end with a hard error: " + partial.error(), partial.error());
    assertEquals(
        "absolute INDEX key must not flip the receiver's match",
        Unknown.of("m[0].b"),
        partial.value());
    assertEquals(Set.of("m[0].b"), partial.unknownAttributes());
    assertFalse("absolute key should be incomplete", partial.isComplete());
  }

  /** Resolving the reported unknown completes evaluation for the previously-failing case. */
  @Test
  public void indexWithAbsoluteKeyResolvesAndCompletes() {
    Environment env = acme();
    var pattern = AttributePattern.of("acme.m").qualify(0L).qualify("b");
    var activation =
        PartialActivation.of(Map.of("acme.m", map(0L, map("b", 42L)), "a", 0L), pattern);
    var partial = env.parse("m[.a].b").partialEvaluate(activation);
    var advanced =
        partial.advanceEvaluation(Map.of(Attribute.of("m").qualify(0L).qualify("b"), 42L));
    assertTrue("after resolving, evaluation should complete", advanced.isComplete());
    assertEquals(42L, advanced.value());
    assertEquals(Set.of(), advanced.unknownAttributes());
  }

  // --- Evidence 2: a bare INDEX key must not over-expand an absolute receiver (false positive) ---

  /** An absolute receiver with a constant key is the control: it reads the value and completes. */
  @Test
  public void absoluteReceiverWithConstantKeyReadsValue() {
    Environment env = acme();
    var pattern = AttributePattern.of("acme.m").qualify(0L).qualify("b");
    var activation = PartialActivation.of(Map.of("m", map(0L, map("b", 42L)), "a", 0L), pattern);
    var partial = env.parse(".m[0].b").partialEvaluate(activation);
    assertNull(partial.error());
    assertEquals(42L, partial.value());
    assertTrue("absolute receiver constant key should be complete", partial.isComplete());
  }

  /**
   * A bare INDEX key previously over-expanded an absolute (".m") receiver's candidates to include
   * the container-qualified form, yielding a spurious Unknown. The absolute read's walk state (that
   * it never walked the container) is now preserved across the bare key read.
   */
  @Test
  public void absoluteReceiverWithBareKeyReadsSameValueAsConstantKey() {
    Environment env = acme();
    var pattern = AttributePattern.of("acme.m").qualify(0L).qualify("b");
    var activation = PartialActivation.of(Map.of("m", map(0L, map("b", 42L)), "a", 0L), pattern);
    var partial = env.parse(".m[a].b").partialEvaluate(activation);
    assertNull(partial.error());
    assertEquals("bare INDEX key must not over-expand an absolute receiver", 42L, partial.value());
    assertTrue("absolute receiver should stay complete", partial.isComplete());
  }

  // --- Evidence 3: a restored local's walk state is restored (comprehension body sibling) ------

  /** A single-field comprehension body is the control: the deep field unknown is surfaced. */
  @Test
  public void comprehensionWithSimpleBodySurfacesUnknown() {
    Environment env = acme();
    var pattern = AttributePattern.of("acme.xs").qualify(0L).qualify("f");
    var activation =
        PartialActivation.of(
            Map.of("acme.xs", List.of(map("f", 7L)), "z", map("g", 1L), "a", 0L), pattern);
    var partial = env.parse("xs.map(i, i.f)").partialEvaluate(activation);
    assertNull(partial.error());
    assertEquals(Unknown.of("xs[0].f"), partial.value());
    assertEquals(Set.of("xs[0].f"), partial.unknownAttributes());
    assertFalse("control comprehension should be incomplete", partial.isComplete());
  }

  /**
   * The iteration variable is stored as a Slot(item, xs[0]); reading {@code i.f} restores the
   * attribute path but, before the fix, not the walk state, so the unrelated {@code .z.g} sibling
   * left the path bare-only and the declared unknown never matched. The Slot now carries the walk
   * state and {@code readStored} restores both.
   */
  @Test
  public void comprehensionSiblingRootDoesNotFlipIterationVariableMatch() {
    Environment env = acme();
    var pattern = AttributePattern.of("acme.xs").qualify(0L).qualify("f");
    var activation =
        PartialActivation.of(
            Map.of("acme.xs", List.of(map("f", 7L)), "z", map("g", 1L), "a", 0L), pattern);
    var partial = env.parse("xs.map(i, [.z.g, i.f])").partialEvaluate(activation);
    assertNull("sibling should not produce a hard error: " + partial.error(), partial.error());
    assertEquals(
        "unrelated sibling root must not flip the iteration variable's match",
        Unknown.of("xs[0].f"),
        partial.value());
    assertFalse("sibling comprehension should be incomplete", partial.isComplete());
  }

  /** The same reads in swapped order must produce the same Unknown (order independence). */
  @Test
  public void comprehensionSiblingOrderIsIrrelevant() {
    Environment env = acme();
    var pattern = AttributePattern.of("acme.xs").qualify(0L).qualify("f");
    var activation =
        PartialActivation.of(
            Map.of("acme.xs", List.of(map("f", 7L)), "z", map("g", 1L), "a", 0L), pattern);
    assertEquals(
        Unknown.of("xs[0].f"),
        env.parse("xs.map(i, [.z.g, i.f])").partialEvaluate(activation).value());
    assertEquals(
        Unknown.of("xs[0].f"),
        env.parse("xs.map(i, [i.f, .z.g])").partialEvaluate(activation).value());
    // A bare walking sibling is a control that already worked.
    assertEquals(
        Unknown.of("xs[0].f"),
        env.parse("xs.map(i, [a, i.f])").partialEvaluate(activation).value());
  }

  /** A bare sibling (control) does not affect the match, and neither does an absolute one now. */
  @Test
  public void comprehensionSiblingResolvedLocalCompletes() {
    Environment env = acme();
    var pattern = AttributePattern.of("acme.xs").qualify(0L).qualify("f");
    var activation =
        PartialActivation.of(
            Map.of("acme.xs", List.of(map("f", 7L)), "z", map("g", 1L), "a", 0L), pattern);
    var partial = env.parse("xs.map(i, [.z.g, i.f])").partialEvaluate(activation);
    var advanced =
        partial.advanceEvaluation(Map.of(Attribute.of("xs").qualify(0L).qualify("f"), 7L));
    assertTrue(advanced.isComplete());
    assertEquals(List.of(List.of(1L, 7L)), advanced.value());
  }

  // --- cel.bind: the cached attribute's walk state is restored with it -----------------------

  /**
   * A {@code cel.bind} initializer is an absolute (".m") root read that never walks the container;
   * a bare sibling in the body previously left the bound variable's path with the sibling's
   * over-expanded candidates, so a container-qualified pattern spuriously matched.
   */
  @Test
  public void bindAbsoluteInitializerIgnoresContainerQualifiedPatternUnderBareSibling() {
    Environment env = acme();
    var pattern = AttributePattern.of("acme.m").qualify("k");
    var activation = PartialActivation.of(Map.of("m", map("k", 2L), "z", 1L), pattern);
    var partial = env.parse("cel.bind(x, .m, [z, x.k])").partialEvaluate(activation);
    assertNull(partial.error());
    assertEquals(
        "absolute initializer must not match the container-qualified pattern",
        List.of(1L, 2L),
        partial.value());
    assertTrue("absolute initializer should stay complete", partial.isComplete());
  }

  /** The bare-init control: a bare root reads under the container walk and the pattern matches. */
  @Test
  public void bindBareInitializerSurfacesUnknownUnderContainerWalk() {
    Environment env = acme();
    var pattern = AttributePattern.of("acme.m").qualify("k");
    // acme.m is bound under the container-qualified key so the bare init walks and resolves it.
    var activation = PartialActivation.of(Map.of("acme.m", map("k", 2L), "z", 1L), pattern);
    var partial = env.parse("cel.bind(x, m, [z, x.k])").partialEvaluate(activation);
    assertNull(partial.error());
    assertEquals(Unknown.of("m.k"), partial.value());
    assertFalse(partial.isComplete());
  }

  // --- cel.block: the cached attribute's walk state is restored on each binding read -----------

  /**
   * A {@code cel.block} initializer is a bare root read that walks the container; {@link
   * ExprNode.BlockScope} caches its attribute path together with the walk state and restores both
   * on each binding read, so a deep hop into the binding is pattern-matched with the initializer's
   * own walk state. Mirrors {@link #bindBareInitializerSurfacesUnknownUnderContainerWalk} for the
   * {@code cel.block} binding cache.
   */
  @Test
  public void blockBareInitializerCachesWalkedAttributePath() {
    Environment env = acme();
    var pattern = AttributePattern.of("acme.m").qualify("k");
    var activation = PartialActivation.of(Map.of("acme.m", map("k", 2L), "z", 1L), pattern);
    var partial = env.parse("cel.block([m], cel.index(0).k)").partialEvaluate(activation);
    assertNull(partial.error());
    assertEquals(Unknown.of("m.k"), partial.value());
    assertFalse(partial.isComplete());
  }

  // --- Missing attribute: staleness previously threw UNDECLARED instead of an Unknown ----------

  /**
   * When the declared-unknown attribute is not provided at all, the same walk-state staleness
   * previously dead-ended in a hard {@code UNDECLARED} instead of returning a retryable Unknown.
   * The fix surfaces the Unknown for resolve-and-retry, as the contract requires.
   */
  @Test
  public void missingAttributeUnderAbsoluteKeySurfacesUnknownNotUndeclared() {
    Environment env = acme();
    var pattern = AttributePattern.of("acme.m").qualify(0L).qualify("b");
    // No "m"/"acme.m" binding; "a" provided so the absolute key reads successfully.
    var activation = PartialActivation.of(Map.of("a", 0L), pattern);
    var partial = env.parse("m[.a].b").partialEvaluate(activation);
    assertNull(
        "missing attribute under absolute key must not dead-end with UNDECLARED: "
            + partial.error(),
        partial.error());
    assertTrue("missing attribute should surface an Unknown", partial.value() instanceof Unknown);
    assertFalse(partial.isComplete());
    assertFalse(
        "should report resolvable unknown attributes", partial.unknownAttributes().isEmpty());
  }

  @Test
  public void missingAttributeUnderBareKeySurfacesUnknownNotUndeclared() {
    Environment env = acme();
    var pattern = AttributePattern.of("acme.m").qualify(0L).qualify("b");
    var activation = PartialActivation.of(Map.of("a", 0L), pattern);
    var partial = env.parse("m[a].b").partialEvaluate(activation);
    assertNull(
        "missing attribute must not dead-end with UNDECLARED: " + partial.error(), partial.error());
    assertTrue(partial.value() instanceof Unknown);
    assertFalse(partial.isComplete());
  }

  // --- No regression: absolute and bare spellings remain deterministic on pure chains ---------

  /** An absolute single-name read ignores a container-qualified pattern (no intervening key). */
  @Test
  public void absoluteNameIgnoresContainerQualifiedPatternOnDeepHop() {
    Environment env = acme();
    var pattern = AttributePattern.of("acme.m").qualify(0L).qualify("b");
    var activation = PartialActivation.of(Map.of("m", map(0L, map("b", 42L))), pattern);
    var partial = env.parse(".m[0].b").partialEvaluate(activation);
    assertNull(partial.error());
    assertEquals(42L, partial.value());
    assertTrue(partial.isComplete());
  }

  /** A bare single-name read matches a container-qualified pattern on a deep hop. */
  @Test
  public void bareNameMatchesContainerQualifiedPatternOnDeepHop() {
    Environment env = acme();
    var pattern = AttributePattern.of("acme.m").qualify(0L).qualify("b");
    var activation = PartialActivation.of(Map.of("acme.m", map(0L, map("b", 42L))), pattern);
    var partial = env.parse("m[0].b").partialEvaluate(activation);
    assertNull(partial.error());
    assertEquals(Unknown.of("m[0].b"), partial.value());
    assertFalse(partial.isComplete());
  }

  private static Map<Long, Object> map(Long key, Object value) {
    return Map.of(key, value);
  }

  private static Map<String, Object> map(String key, Object value) {
    return Map.of(key, value);
  }
}
