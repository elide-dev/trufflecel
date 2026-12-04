package dev.trufflecel;

import static org.junit.Assert.*;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import org.junit.Test;

/**
 * Regression tests pinning agreement between the macro frontend ({@code Cel.compile}) and the
 * canonical frontend ({@code CanonicalAst.program}) for partial evaluation of comprehensions that
 * produce per-iteration {@link Unknown} values.
 *
 * <p>Before the fix, {@link ComprehensionNode#executeComprehension} dropped per-iteration unknowns
 * and the partially built accumulator: a loop step evaluating to {@link Unknown} replaced the
 * accumulator wholesale (last-writer-wins) and an unknown loop condition short-circuited the whole
 * comprehension. For the same source, activation and unknown pattern, the canonical frontend
 * therefore reported strictly fewer {@code unknownAttributes()} than the macro frontend. These
 * tests pin the fixed, merged semantics for both frontends so the divergence cannot silently
 * return.
 */
// jspecify is not yet a dependency (dev.trufflecel is not @NullMarked package-by-package;
// see docs/TRUFFLECHECK_BASELINE.md), so this top-level test class is not @NullMarked.
@SuppressWarnings("RequireExplicitNullMarking")
public class PartialComprehensionCanonicalTest {

  private static final AttributePattern ROWS_SECRET =
      AttributePattern.of("rows").wildcard().qualify("secret");

  private static final Map<String, Object> BINDINGS =
      Map.of("rows", List.of(Map.of("name", "a"), Map.of("name", "b")));

  private static PartialActivation activation() {
    return PartialActivation.of(BINDINGS, ROWS_SECRET);
  }

  private static Program compileMacro(Environment env, String source) {
    return env.compile(source);
  }

  private static Program compileCanonical(Environment env, String source) {
    return CanonicalAst.program(env, CanonicalAst.check(env, CanonicalAst.parse(env, source)));
  }

  private static Environment env() {
    return Cel.newBuilder().variable("rows", CelType.DYN).build();
  }

  /**
   * Both frontends must report the same merged unknown attributes when an earlier iteration yields
   * an element-level unknown and a later iteration yields a predicate-level unknown.
   */
  @Test
  public void filterWithMixedPredicateMergesElementAndPredicateUnknowns() {
    var env = env();
    var activation = activation();
    var source = "rows.filter(r, r.name == 'a' || r.secret == 1)";
    var expected = new Unknown(Set.of("rows[0]", "rows[1].secret"));
    assertEquals(expected, compileMacro(env, source).partialEvaluate(activation).value());
    assertEquals(expected, compileCanonical(env, source).partialEvaluate(activation).value());
    assertEquals(
        Set.of("rows[0]", "rows[1].secret"),
        compileCanonical(env, source).partialEvaluate(activation).unknownAttributes());
    assertFalse(compileCanonical(env, source).partialEvaluate(activation).isComplete());
  }

  /** Both frontends must merge per-iteration predicate unknowns across two iterations. */
  @Test
  public void filterWithUnknownPredicateOnEveryIterationMergesAcrossIterations() {
    var env = env();
    var activation = activation();
    var source = "rows.filter(r, r.secret == 1)";
    var expected = new Unknown(Set.of("rows[0].secret", "rows[1].secret"));
    assertEquals(expected, compileMacro(env, source).partialEvaluate(activation).value());
    assertEquals(expected, compileCanonical(env, source).partialEvaluate(activation).value());
    assertEquals(
        Set.of("rows[0].secret", "rows[1].secret"),
        compileCanonical(env, source).partialEvaluate(activation).unknownAttributes());
  }

  /** A three-argument list map with an unknown predicate merges across iterations on both paths. */
  @Test
  public void mapWithMixedPredicateMergesUnknownsAcrossIterations() {
    var env = env();
    var activation = activation();
    var source = "rows.map(r, r.name == 'a' || r.secret == 1, r.secret)";
    var expected = new Unknown(Set.of("rows[0].secret", "rows[1].secret"));
    assertEquals(expected, compileMacro(env, source).partialEvaluate(activation).value());
    assertEquals(expected, compileCanonical(env, source).partialEvaluate(activation).value());
    assertEquals(
        Set.of("rows[0].secret", "rows[1].secret"),
        compileCanonical(env, source).partialEvaluate(activation).unknownAttributes());
  }

  /** Control: a trivially-true filter yields element-level unknowns on both frontends. */
  @Test
  public void filterTrueYieldsElementLevelUnknownsOnBothFrontends() {
    var env = env();
    var activation = activation();
    var source = "rows.filter(r, true)";
    var expected = new Unknown(Set.of("rows[0]", "rows[1]"));
    assertEquals(expected, compileMacro(env, source).partialEvaluate(activation).value());
    assertEquals(expected, compileCanonical(env, source).partialEvaluate(activation).value());
  }

  /** Control: a filter matching only the first row yields a single element-level unknown. */
  @Test
  public void filterMatchingFirstRowYieldsSingleUnknownOnBothFrontends() {
    var env = env();
    var activation = activation();
    var source = "rows.filter(r, r.name == 'a')";
    var expected = Unknown.of("rows[0]");
    assertEquals(expected, compileMacro(env, source).partialEvaluate(activation).value());
    assertEquals(expected, compileCanonical(env, source).partialEvaluate(activation).value());
  }

  /**
   * A deep unknown pattern inside a canonical comprehension must merge across iterations, matching
   * the macro path (the canonical counterpart of {@code DeepPatternReproTest}).
   */
  @Test
  public void deepPatternInCanonicalComprehensionMergesAcrossIterations() {
    var env = env();
    var activation =
        PartialActivation.of(
            Map.of("rows", List.of(Map.of("known", 1L), Map.of("known", 2L))),
            AttributePattern.of("rows").wildcard().qualify("leaf").qualify("deep"));
    var source = "rows.map(r, r.leaf.deep)";
    var expected = new Unknown(Set.of("rows[0].leaf.deep", "rows[1].leaf.deep"));
    assertEquals(expected, compileMacro(env, source).partialEvaluate(activation).value());
    assertEquals(expected, compileCanonical(env, source).partialEvaluate(activation).value());
    assertEquals(
        Set.of("rows[0].leaf.deep", "rows[1].leaf.deep"),
        compileCanonical(env, source).partialEvaluate(activation).unknownAttributes());
    assertFalse(compileCanonical(env, source).partialEvaluate(activation).isComplete());
  }

  /**
   * Resolving the merged unknown attributes completes the canonical comprehension and produces the
   * same final value as the macro path.
   */
  @Test
  public void advancingCanonicalComprehensionResolvesAllIterations() {
    var env = env();
    var activation =
        PartialActivation.of(
            Map.of("rows", List.of(Map.of("known", 1L), Map.of("known", 2L))),
            AttributePattern.of("rows").wildcard().qualify("leaf").qualify("deep"));
    var source = "rows.map(r, r.leaf.deep)";
    var macro = compileMacro(env, source).partialEvaluate(activation);
    var canonical = compileCanonical(env, source).partialEvaluate(activation);
    var resolved =
        Map.of(
            Attribute.of("rows").qualify(0).qualify("leaf").qualify("deep"), 11L,
            Attribute.of("rows").qualify(1).qualify("leaf").qualify("deep"), 22L);
    assertEquals(List.of(11L, 22L), macro.advanceEvaluation(resolved).value());
    assertTrue(canonical.advanceEvaluation(resolved).isComplete());
    assertEquals(List.of(11L, 22L), canonical.advanceEvaluation(resolved).value());
  }

  /**
   * Canonical {@code all} short-circuits to {@code false} when a later iteration's predicate is
   * definitively false, even though an earlier iteration produced an unknown predicate; the carried
   * unknown must not mask the short-circuit result. Mirrors the macro path.
   */
  @Test
  public void canonicalAllShortCircuitsOverEarlierUnknown() {
    var env = env();
    var activation = activation();
    var source = "rows.all(r, r.secret == 1 && r.name == 'a')";
    assertEquals(false, compileMacro(env, source).partialEvaluate(activation).value());
    assertEquals(false, compileCanonical(env, source).partialEvaluate(activation).value());
  }

  /**
   * Canonical {@code exists} short-circuits to {@code true} when a later iteration's predicate is
   * definitively true, matching the macro path; an earlier unknown predicate is not surfaced.
   */
  @Test
  public void canonicalExistsShortCircuitsOverEarlierUnknown() {
    var env = env();
    var activation =
        PartialActivation.of(
            Map.of("rows", List.of(Map.of("name", "b"), Map.of("name", "a"))),
            AttributePattern.of("rows").wildcard().qualify("secret"));
    var source = "rows.exists(r, r.name == 'a')";
    assertEquals(true, compileMacro(env, source).partialEvaluate(activation).value());
    assertEquals(true, compileCanonical(env, source).partialEvaluate(activation).value());
  }

  /**
   * Canonical {@code exists} with an unknown predicate on every iteration surfaces the merged
   * unknown rather than short-circuiting, matching the macro path.
   */
  @Test
  public void canonicalExistsWithOnlyUnknownsMergesAndIsIncomplete() {
    var env = env();
    var activation = activation();
    var source = "rows.exists(r, r.secret == 1)";
    var macro = compileMacro(env, source).partialEvaluate(activation);
    var canonical = compileCanonical(env, source).partialEvaluate(activation);
    assertNull(macro.error());
    assertNull(canonical.error());
    assertEquals(macro.value(), canonical.value());
    assertTrue(canonical.value() instanceof Unknown);
    assertEquals(Set.of("rows[0].secret", "rows[1].secret"), canonical.unknownAttributes());
    assertFalse(canonical.isComplete());
  }

  /**
   * Builds a non-macro comprehension ({@code acc = false; for r in rows: if cond: acc = acc; return
   * acc}) whose loop condition is {@code cond}. The standard macros never produce an unknown loop
   * condition ({@code all}/{@code exists} wrap theirs in {@code @not_strictly_false}, which returns
   * a boolean for unknown input; {@code filter}/{@code map} use {@code literal(true)}), so this
   * directly exercises {@link ComprehensionNode}'s handling of a loop condition that itself
   * evaluates to {@link Unknown}, as produced by an arbitrary non-macro comprehension.
   */
  private static Program customComprehensionLoop(Function<String, Ast.Node> condition) {
    Macro loop =
        Macro.global(
            "partialLoop",
            1,
            (ctx, target, args) -> {
              String acc = ctx.freshName();
              String iter = ctx.freshName();
              return Ast.Node.comprehension(
                  acc,
                  iter,
                  "",
                  args.get(0),
                  Ast.Node.literal(false),
                  condition.apply(iter),
                  Ast.Node.identifier(acc),
                  Ast.Node.identifier(acc));
            });
    Environment env = Cel.newBuilder().variable("rows", CelType.DYN).macro(loop).build();
    return env.compile("partialLoop(rows)");
  }

  private static Ast.Node secretEqOne(String iter) {
    return Ast.Node.call(
        "==", Ast.Node.select(Ast.Node.identifier(iter), "secret", false), Ast.Node.literal(1));
  }

  private static Ast.Node secretEqOneAndNameIsA(String iter) {
    return Ast.Node.call(
        "&&",
        secretEqOne(iter),
        Ast.Node.call(
            "==",
            Ast.Node.select(Ast.Node.identifier(iter), "name", false),
            Ast.Node.literal("a")));
  }

  /**
   * A non-macro comprehension whose loop condition is unknown on every iteration merges the
   * per-iteration unknowns across iterations (the {@code unknown.merge} arm of the condition path),
   * returning the carried merged unknown rather than short-circuiting the whole comprehension.
   */
  @Test
  public void customComprehensionMergesUnknownLoopConditionsAcrossIterations() {
    var activation = activation();
    var result =
        customComprehensionLoop(PartialComprehensionCanonicalTest::secretEqOne)
            .partialEvaluate(activation);
    assertEquals(new Unknown(Set.of("rows[0].secret", "rows[1].secret")), result.value());
    assertEquals(Set.of("rows[0].secret", "rows[1].secret"), result.unknownAttributes());
    assertFalse(result.isComplete());
  }

  /**
   * When a non-macro comprehension carries an unknown from an earlier iteration and a later
   * iteration's loop condition is definitively {@code false} (short-circuit break), the decisive
   * short-circuit must win: the carried unknown is discarded and the accumulator is returned. This
   * covers the {@code unknown != null && shortCircuited} arm of the final carried-unknown return.
   */
  @Test
  public void customComprehensionShortCircuitDiscardsCarriedUnknown() {
    var activation = activation();
    var result =
        customComprehensionLoop(PartialComprehensionCanonicalTest::secretEqOneAndNameIsA)
            .partialEvaluate(activation);
    assertEquals(false, result.value());
    assertTrue(result.unknownAttributes().isEmpty());
    assertTrue(result.isComplete());
  }
}
