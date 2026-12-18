package dev.trufflecel;

import static java.util.Objects.requireNonNull;
import static org.junit.Assert.*;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.Test;

/**
 * Regression test for the deep unknown-pattern dead-end in field-level partial evaluation.
 *
 * <p>When a declared unknown {@link AttributePattern} is deeper than the receiver chain evaluated
 * at some attribute hop, {@code PartialState.override()} previously only consulted patterns where
 * {@link AttributePattern#matches} returned true (pattern shallower-or-equal to the hop), so a
 * missing receiver fell through to a hard {@code UNDECLARED} / {@code NO_SUCH_KEY} / {@code
 * NO_SUCH_FIELD} error instead of an {@link Unknown}. That dead-ended the documented
 * resolve-and-retry loop: {@link PartialResult#isComplete()} was {@code false} while {@link
 * PartialResult#unknownAttributes()} returned an empty set, and the caller had no attribute to
 * resolve.
 *
 * <p>A missing hop whose path overlaps a deeper pattern now carries its failure ({@code
 * PartialState.Missing}) through later hops. The final read surfaces an {@link Unknown} at its
 * complete path when that path still overlaps a pattern, and otherwise rethrows the original
 * failure, so a missing ancestor never masks a disjoint sibling.
 */
// jspecify is not yet a dependency (dev.trufflecel is not @NullMarked package-by-package;
// see docs/TRUFFLECHECK_BASELINE.md), so this top-level test class is not @NullMarked.
@SuppressWarnings("RequireExplicitNullMarking")
public class DeepPatternReproTest {

  private static final AttributePattern SECRET_DEEP =
      AttributePattern.of("data").qualify("secret").qualify("deep");

  /**
   * A deep unknown pattern with no bindings yields an {@link Unknown} on every read shape that
   * intersects the pattern, instead of a hard {@code UNDECLARED} error.
   */
  @Test
  public void deepPatternWithMissingAncestorsYieldsUnknownInsteadOfUndeclared() {
    var activation = PartialActivation.of(Map.of(), SECRET_DEEP);
    for (String expr :
        List.of("data.secret", "data['secret']", "data.secret.deep", "has(data.secret)")) {
      var partial = Cel.compile(expr).partialEvaluate(activation);
      assertNull(expr + " should not produce a hard error", partial.error());
      assertTrue(expr + " should yield an Unknown", partial.value() instanceof Unknown);
      assertFalse(expr + " should be incomplete", partial.isComplete());
      assertFalse(
          expr + " should report resolvable unknown attributes",
          partial.unknownAttributes().isEmpty());
    }
  }

  /**
   * A failed {@code has()} on a present container whose missing key overlaps a deeper unknown
   * pattern yields an {@link Unknown} (not a definitive {@code false}), so a {@code &&}-guarded
   * read surfaces a retryable unknown instead of silently short-circuiting to a wrong {@code
   * false}. Resolving the missing key (an ancestor of the declared pattern) then completes.
   */
  @Test
  public void hasOnPresentContainerWithDeepPatternYieldsUnknownInsteadOfFalse() {
    var activation = PartialActivation.of(Map.of("data", Map.of()), SECRET_DEEP);

    var direct = Cel.compile("has(data.secret)").partialEvaluate(activation);
    assertNull(direct.error());
    assertEquals(Unknown.of("data.secret"), direct.value());
    assertFalse(direct.isComplete());
    assertEquals(Set.of("data.secret"), direct.unknownAttributes());

    // Parity with the non-presence read on the same activation.
    assertEquals(
        Unknown.of("data.secret"), Cel.compile("data.secret").partialEvaluate(activation).value());

    // The &&-guarded read no longer short-circuits to a terminal false; the right operand runs and
    // the merged unknowns drive the resolve-and-retry loop.
    var guarded =
        Cel.compile("has(data.secret) && data.secret.deep > 1").partialEvaluate(activation);
    assertNull(guarded.error());
    assertTrue(guarded.value() instanceof Unknown);
    assertFalse(guarded.isComplete());
    var unknowns = guarded.unknownAttributes();
    assertTrue(unknowns.contains("data.secret"));
    assertTrue(unknowns.contains("data.secret.deep"));

    // Resolving the missing key (an ancestor of the declared pattern leaf) is legal and completes.
    var advanced =
        guarded.advanceEvaluation(
            Map.of(Attribute.of("data").qualify("secret"), Map.of("deep", 2L)));
    assertTrue(advanced.isComplete());
    assertEquals(true, advanced.value());
    assertEquals(Set.of(), advanced.unknownAttributes());

    // Resolving only the declared leaf does not resolve the ancestor presence test, so the presence
    // of data.secret stays unknown rather than collapsing to a wrong false.
    var leafOnly =
        Cel.compile("has(data.secret) && data.secret.deep > 1")
            .partialEvaluate(activation)
            .advanceEvaluation(Map.of(Attribute.of("data").qualify("secret").qualify("deep"), 2L));
    assertFalse(leafOnly.isComplete());
    assertTrue(leafOnly.value() instanceof Unknown);
    assertTrue(leafOnly.unknownAttributes().contains("data.secret"));
  }

  /** A deep pattern with a present container with a missing intermediate key still Unknowns. */
  @Test
  public void deepPatternWithPresentContainerMissingKeyYieldsUnknownInsteadOfNoSuchKey() {
    var activation = PartialActivation.of(Map.of("data", Map.of("other", 1L)), SECRET_DEEP);
    for (String expr : List.of("data.secret", "data['secret']", "data.secret.deep")) {
      var partial = Cel.compile(expr).partialEvaluate(activation);
      assertNull(expr + " should not produce a hard error", partial.error());
      assertTrue(expr + " should yield an Unknown", partial.value() instanceof Unknown);
      assertFalse(
          expr + " should report resolvable unknown attributes",
          partial.unknownAttributes().isEmpty());
    }
  }

  /** Resolving the exact patterned leaf and retrying completes the evaluation. */
  @Test
  public void resolvingExactLeafAfterDeepPatternCompletes() {
    var activation = PartialActivation.of(Map.of(), SECRET_DEEP);
    var partial = Cel.compile("data.secret.deep").partialEvaluate(activation);
    assertTrue(partial.value() instanceof Unknown);
    var advanced =
        partial.advanceEvaluation(
            Map.of(Attribute.of("data").qualify("secret").qualify("deep"), 4L));
    assertTrue("after resolving the deep leaf, evaluation should complete", advanced.isComplete());
    assertEquals(4L, advanced.value());
    assertEquals(Set.of(), advanced.unknownAttributes());
  }

  /** Resolving an ancestor of the deep pattern also completes the evaluation. */
  @Test
  public void resolvingAncestorAfterDeepPatternCompletes() {
    var activation = PartialActivation.of(Map.of(), SECRET_DEEP);
    var partial = Cel.compile("data.secret.deep").partialEvaluate(activation);
    assertTrue(partial.value() instanceof Unknown);
    var advanced =
        partial.advanceEvaluation(
            Map.of(Attribute.of("data"), Map.of("secret", Map.of("deep", 7L))));
    assertTrue("after resolving an ancestor, evaluation should complete", advanced.isComplete());
    assertEquals(7L, advanced.value());
  }

  /** Wildcard-deep patterns behave the same as concrete-deep patterns. */
  @Test
  public void wildcardDeepPatternYieldsUnknownInsteadOfUndeclared() {
    var activation =
        PartialActivation.of(Map.of(), AttributePattern.of("data").wildcard().wildcard());
    var partial = Cel.compile("data.secret.deep").partialEvaluate(activation);
    assertNull("wildcard-deep pattern should not produce a hard error", partial.error());
    assertTrue(partial.value() instanceof Unknown);
    assertFalse(partial.isComplete());
    assertFalse(partial.unknownAttributes().isEmpty());
  }

  /** Reverse-depth reads still produce an Unknown rooted at the pattern (existing behavior). */
  @Test
  public void shallowPatternWithDeeperReadStillUnknownsAtPatternGranularity() {
    var activation = PartialActivation.of(Map.of(), AttributePattern.of("data").qualify("secret"));
    assertEquals(
        Unknown.of("data.secret"),
        Cel.compile("data.secret.deep").partialEvaluate(activation).value());
  }

  /** A non-intersecting sibling still raises the existing hard {@code UNDECLARED} error. */
  @Test
  public void nonIntersectingSiblingStillRaisesUndeclared() {
    var activation = PartialActivation.of(Map.of(), SECRET_DEEP);
    var partial = Cel.compile("data.known").partialEvaluate(activation);
    assertNotNull("non-intersecting sibling should still raise UNDECLARED", partial.error());
    assertEquals(CelException.Code.UNDECLARED, partial.error().code());
    assertEquals(Set.of(), partial.unknownAttributes());
  }

  /**
   * A resolved ancestor that supplies (or has supplied) the receiver still surfaces the existing
   * {@code NO_SUCH_KEY} error for non-intersecting descendants.
   */
  @Test
  public void resolvedAncestorStillRaisesNoSuchKeyForMissing() {
    var activation =
        PartialActivation.of(Map.of(), AttributePattern.of("data").qualify("secret"))
            .resolve(Map.of(Attribute.of("data"), Map.of()));
    var partial = Cel.compile("data.secret").partialEvaluate(activation);
    assertNotNull(
        "resolved ancestor with missing key should still raise NO_SUCH_KEY", partial.error());
    assertEquals(CelException.Code.NO_SUCH_KEY, partial.error().code());
    assertEquals(Set.of(), partial.unknownAttributes());
  }

  /**
   * A deep unknown pattern inside a comprehension produces a merged {@link Unknown} across
   * iterations instead of a hard {@code NO_SUCH_KEY} inside the loop body.
   */
  @Test
  public void deepPatternInComprehensionMergesUnknownsAcrossIterations() {
    var activation =
        PartialActivation.of(
            Map.of("rows", List.of(Map.of("known", 1L), Map.of("known", 2L))),
            AttributePattern.of("rows").wildcard().qualify("leaf").qualify("deep"));
    var partial = Cel.compile("rows.map(r, r.leaf.deep)").partialEvaluate(activation);
    assertNull("comprehension with deep pattern should not raise a hard error", partial.error());
    assertTrue(partial.value() instanceof Unknown);
    var unknowns = partial.unknownAttributes();
    assertEquals(Set.of("rows[0].leaf.deep", "rows[1].leaf.deep"), unknowns);
    assertFalse(partial.isComplete());
    var advanced =
        partial.advanceEvaluation(
            Map.of(
                Attribute.of("rows").qualify(0).qualify("leaf").qualify("deep"), 11L,
                Attribute.of("rows").qualify(1).qualify("leaf").qualify("deep"), 22L));
    assertTrue(advanced.isComplete());
    assertEquals(List.of(11L, 22L), advanced.value());
  }

  /** A deep unknown pattern via INDEX also yields an {@link Unknown} instead of a hard error. */
  @Test
  public void deepPatternViaIndexYieldsUnknownInsteadOfNoSuchKey() {
    var activation = PartialActivation.of(Map.of(), SECRET_DEEP);
    var partial = Cel.compile("data['secret']['deep']").partialEvaluate(activation);
    assertNull("INDEX path with deep pattern should not raise a hard error", partial.error());
    assertTrue(partial.value() instanceof Unknown);
    assertFalse(partial.unknownAttributes().isEmpty());
    assertFalse(partial.isComplete());
  }

  /**
   * The optional null-coalescing path is unchanged when an ancestor resolution supplies the
   * receiver: a missing optional key still yields {@link OptionalValue#none()} rather than an
   * {@link Unknown}. The deep-pattern fallback consults the resolved-ancestor check first and
   * declines to surface an Unknown.
   */
  @Test
  public void optionalAccessPreservesNullCoalescingForResolvedAncestor() {
    var activation =
        PartialActivation.of(Map.of(), SECRET_DEEP).resolve(Map.of(Attribute.of("data"), Map.of()));
    var partial = Cel.compile("data[?'secret']").partialEvaluate(activation);
    assertNull(partial.error());
    assertEquals(OptionalValue.none(), partial.value());
    assertTrue(partial.isComplete());
    assertEquals(Set.of(), partial.unknownAttributes());
  }

  /**
   * When the receiver is missing (undeclared) and the index key is itself an {@link Unknown}, the
   * unknown key propagates instead of a hard {@code UNDECLARED} error, so resolve-and-retry can
   * supply the key's attribute. No pattern intersects the read path (the key is the unknown), so
   * the missing receiver is not carried and the {@code b instanceof Unknown} arm fires.
   */
  @Test
  public void missingReceiverWithUnknownIndexKeyYieldsUnknownKey() {
    var activation =
        PartialActivation.of(
            Map.of(), AttributePattern.of("data").qualify("secret"), AttributePattern.of("k"));
    var partial = Cel.compile("data[k]").partialEvaluate(activation);
    assertNull("missing receiver with unknown key should not raise a hard error", partial.error());
    assertTrue(partial.value() instanceof Unknown);
    assertFalse(partial.isComplete());
  }

  /**
   * A deep unknown pattern intersecting a missing field on a runtime {@link ObjectType} surfaces an
   * {@link Unknown} instead of a hard {@code NO_SUCH_FIELD}; the field is reached via {@code dyn}
   * so the static type checker does not reject it.
   */
  @Test
  public void deepPatternOnRuntimeObjectMissingFieldYieldsUnknownInsteadOfNoSuchField() {
    var schema =
        new ProtoSchema(
            Map.of(
                "Msg", Map.of("count", new ProtoSchema.Field(1, 5, "", false, false, false, 0L))));
    var builder = Cel.newBuilder();
    schema.register(builder);
    var env = builder.variable("m", CelType.of("Msg")).build();
    var activation =
        PartialActivation.of(
            Map.of("m", schema.construct("Msg", Map.of("count", 1L))),
            AttributePattern.of("m").qualify("missing").qualify("deep"));
    var partial = env.compile("dyn(m).missing").partialEvaluate(activation);
    assertNull(
        "missing field on runtime object with deep pattern should not raise a hard error",
        partial.error());
    assertTrue(partial.value() instanceof Unknown);
    assertFalse(partial.isComplete());
  }

  /**
   * Two deeper-than-the-hop patterns intersecting the same SELECT path yield one {@link Unknown} at
   * the read path.
   */
  @Test
  public void multipleDeepPatternsIntersectingSameHopMergeUnknowns() {
    var activation =
        PartialActivation.of(
            Map.of(),
            AttributePattern.of("data").qualify("secret").qualify("deep"),
            AttributePattern.of("data").qualify("secret").qualify("deeper"));
    var partial = Cel.compile("data.secret").partialEvaluate(activation);
    assertNull("merged deep patterns should not produce a hard error", partial.error());
    assertTrue(partial.value() instanceof Unknown);
    assertFalse(partial.isComplete());
    assertFalse(partial.unknownAttributes().isEmpty());
  }

  /**
   * A missing ancestor that only overlaps a deep pattern must not mask a sibling read: {@code
   * data.secret.public} is disjoint from {@code data.secret.deep}, so the absent {@code secret} key
   * keeps its {@code NO_SUCH_KEY} error instead of an {@code Unknown("data.secret")}.
   */
  @Test
  public void deepPatternDoesNotMaskMissingSiblingKey() {
    var activation = PartialActivation.of(Map.of("data", Map.of()), SECRET_DEEP);
    for (String expr :
        List.of("data.secret.public", "data['secret']['public']", "has(data.secret.public)")) {
      var partial = Cel.compile(expr).partialEvaluate(activation);
      assertNotNull(expr + " should keep the missing-key error", partial.error());
      assertEquals(expr, CelException.Code.NO_SUCH_KEY, partial.error().code());
      assertTrue(
          expr, requireNonNull(partial.error().getMessage()).contains("no such key: secret"));
      assertEquals(expr, Set.of(), partial.unknownAttributes());
    }
  }

  /** A missing root that only overlaps a deep pattern keeps its error on disjoint sibling paths. */
  @Test
  public void deepPatternDoesNotMaskMissingRootSibling() {
    var activation = PartialActivation.of(Map.of(), SECRET_DEEP);
    for (String expr : List.of("data.secret.public", "data['secret'].public")) {
      var partial = Cel.compile(expr).partialEvaluate(activation);
      assertNotNull(expr + " should keep the missing-attribute error", partial.error());
      assertEquals(expr, CelException.Code.UNDECLARED, partial.error().code());
      assertEquals(expr, Set.of(), partial.unknownAttributes());
    }
  }

  /** A missing runtime-object field that only overlaps a deep pattern keeps its error. */
  @Test
  public void deepPatternDoesNotMaskMissingSiblingField() {
    var schema =
        new ProtoSchema(
            Map.of(
                "Msg", Map.of("count", new ProtoSchema.Field(1, 5, "", false, false, false, 0L))));
    var builder = Cel.newBuilder();
    schema.register(builder);
    var env = builder.variable("m", CelType.of("Msg")).build();
    var activation =
        PartialActivation.of(
            Map.of("m", schema.construct("Msg", Map.of("count", 1L))),
            AttributePattern.of("m").qualify("missing").qualify("deep"));
    for (String expr : List.of("dyn(m).missing.other", "has(dyn(m).missing.other)")) {
      var partial = env.compile(expr).partialEvaluate(activation);
      assertNotNull(expr + " should keep the missing-field error", partial.error());
      assertEquals(expr, CelException.Code.NO_SUCH_FIELD, partial.error().code());
      assertEquals(expr, Set.of(), partial.unknownAttributes());
    }
    assertEquals(
        Unknown.of("m.missing.deep"),
        env.compile("dyn(m).missing.deep").partialEvaluate(activation).value());
    assertEquals(
        Unknown.of("m.missing"),
        env.compile("has(dyn(m).missing)").partialEvaluate(activation).value());
  }

  /**
   * Reads that do overlap the deep pattern still surface an {@link Unknown} at the read path
   * (prefix reads, the patterned leaf, its descendants and presence tests), for missing roots,
   * missing keys and missing indexes alike.
   */
  @Test
  public void overlappingReadsThroughMissingAncestorsStillYieldUnknown() {
    for (Map<String, Object> bindings :
        List.<Map<String, Object>>of(Map.of(), Map.of("data", Map.of()))) {
      var activation = PartialActivation.of(bindings, SECRET_DEEP);
      for (var entry :
          Map.of(
                  "data.secret",
                  "data.secret",
                  "data.secret.deep",
                  "data.secret.deep",
                  "data.secret.deep.x",
                  "data.secret.deep",
                  "data['secret']['deep'][1]",
                  "data.secret.deep",
                  "has(data.secret.deep)",
                  "data.secret.deep",
                  "has(data.secret.deep.x)",
                  "data.secret.deep",
                  "has(data.secret)",
                  "data.secret",
                  "dyn(data.secret).deep",
                  "data.secret.deep",
                  "[data.secret][0].deep",
                  "data.secret")
              .entrySet()) {
        var partial = Cel.compile(entry.getKey()).partialEvaluate(activation);
        assertNull(entry.getKey(), partial.error());
        assertEquals(entry.getKey(), Unknown.of(entry.getValue()), partial.value());
      }
    }
  }

  /** The restored failure keeps the location of the hop that first failed. */
  @Test
  public void restoredFailureKeepsItsOriginalLocation() {
    var empty = Map.<String, Object>of("data", Map.of());
    var prefix = Cel.compile("data.secret");
    var original = assertThrows(CelException.class, () -> prefix.evaluate(empty));
    var partial =
        Cel.compile("data.secret.public")
            .partialEvaluate(PartialActivation.of(empty, SECRET_DEEP))
            .error();
    assertNotNull(partial);
    assertEquals(original.offset(), partial.offset());
    var root =
        Cel.compile("data.secret.public")
            .partialEvaluate(PartialActivation.of(Map.of(), SECRET_DEEP))
            .error();
    var direct =
        Cel.compile("data.public")
            .partialEvaluate(PartialActivation.of(Map.of(), SECRET_DEEP))
            .error();
    assertNotNull(root);
    assertNotNull(direct);
    assertEquals(direct.offset(), root.offset());
    assertEquals(direct.getMessage(), root.getMessage());
  }

  /** Receivers without an attribute path never carry a missing read in partial evaluation. */
  @Test
  public void missingReadsOnUnattributedReceiversKeepTheirErrors() {
    var activation = PartialActivation.of(Map.of(), SECRET_DEEP);
    for (String expr : List.of("{'a': 1}.b", "{'a': 1}['b']")) {
      var partial = Cel.compile(expr).partialEvaluate(activation);
      assertNotNull(expr, partial.error());
      assertEquals(expr, CelException.Code.NO_SUCH_KEY, partial.error().code());
    }
    // A failed key leaves no qualifiable path, so the missing receiver's own failure is kept.
    var partial = Cel.compile("data[{'a': 1}['b']]").partialEvaluate(activation);
    assertNotNull(partial.error());
    assertEquals(CelException.Code.UNDECLARED, partial.error().code());
  }

  /** Common-subexpression blocks carry missing reads to the final read like plain selects. */
  @Test
  public void commonSubexpressionBlocksCarryMissingReads() {
    var env = Cel.newBuilder().inferVariables(true).commonSubexpressions(true).build();
    var activation = PartialActivation.of(Map.of("data", Map.of()), SECRET_DEEP);
    var partial = env.compile("data.secret.other + data.secret.other").partialEvaluate(activation);
    assertNotNull(partial.error());
    assertEquals(CelException.Code.NO_SUCH_KEY, partial.error().code());
    assertEquals(
        Unknown.of("data.secret.deep"),
        env.compile("data.secret.deep + data.secret.deep").partialEvaluate(activation).value());
    assertEquals(
        Unknown.of("data.secret"),
        env.compile("size(data.secret) + size(data.secret)").partialEvaluate(activation).value());
  }

  /** A missing list index that only overlaps a deep pattern keeps its index error. */
  @Test
  public void deepPatternDoesNotMaskMissingSiblingIndex() {
    var activation =
        PartialActivation.of(
            Map.of("rows", List.of()), AttributePattern.of("rows").qualify(0).qualify("deep"));
    var partial = Cel.compile("rows[0].shallow").partialEvaluate(activation);
    assertNotNull(partial.error());
    assertEquals(CelException.Code.INDEX, partial.error().code());
    assertEquals(
        Unknown.of("rows[0].deep"),
        Cel.compile("rows[0].deep").partialEvaluate(activation).value());
    assertEquals(Unknown.of("rows[0]"), Cel.compile("rows[0]").partialEvaluate(activation).value());
  }

  /**
   * Carrying a missing read is a no-op outside partial evaluation: a non-partial read of a missing
   * map key still raises {@code NO_SUCH_KEY}. This exercises the {@code evaluation.partial == null}
   * arm of {@link EvalContext#missing}. The {@code evaluate(Map, EvaluationOptions)} entry is used
   * (not the bare {@code evaluate(Map)}) because only the options-bearing path configures an {@link
   * EvaluationState} with a non-null {@code evaluation} and a null {@code partial}.
   */
  @Test
  public void nonPartialMissingKeyStillThrowsNoSuchKey() {
    var env = Cel.newBuilder().variable("m", CelType.map(CelType.STRING, CelType.INT)).build();
    var program = env.compile("m.missing");
    var bindings = Map.<String, Object>of("m", Map.of("other", 1L));
    var options = EvaluationOptions.newBuilder().build();
    var thrown = assertThrows(CelException.class, () -> program.evaluate(bindings, options));
    assertEquals(CelException.Code.NO_SUCH_KEY, thrown.code());
  }

  /**
   * A failed presence test on a computed container has no attribute path, so it stays a definitive
   * {@code false} under partial evaluation: no declared pattern can name a value the caller cannot
   * resolve.
   */
  @Test
  public void hasOnComputedContainerStaysDefinitiveUnderPartialEvaluation() {
    var activation = PartialActivation.of(Map.of("data", Map.of(), "other", Map.of()), SECRET_DEEP);
    // The literal is built from a variable disjoint from the pattern, so it holds no Unknown.
    var result = Cel.compile("has({'a': other}.secret)").partialEvaluate(activation);
    assertNull(result.error());
    assertEquals(false, result.value());
    assertTrue(result.isComplete());
    assertEquals(Set.of(), result.unknownAttributes());
  }
}
