package dev.trufflecel;

import static org.junit.Assert.*;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.Test;

/**
 * Regression test for the partial-evaluation soundness bug where a {@code Kind.CONDITIONAL}
 * comprehension loop step evaluating to an {@link Unknown} kept the prior accumulator instead of
 * becoming the new one.
 *
 * <p>The canonical CEL accumulator loop {@code acc = []; for r in rows: if r.flag: acc = r.flag ?
 * acc + [r.secret] : acc; return acc} is reached through a custom {@link Macro.Expander}. When the
 * ternary condition is decided {@code true} but the selected branch value {@code acc + [r.secret]}
 * evaluates to a declared-unknown {@link Unknown} (e.g. {@code rows[1].secret}), that {@link
 * Unknown} <em>is</em> the new accumulator. {@link ComprehensionNode#executeComprehension}
 * special-cased {@code Kind.CONDITIONAL} steps and assumed any {@link Unknown} came from an
 * undecided ternary condition, so it kept the prior accumulator and only merged the {@link Unknown}
 * into the per-iteration carry.
 *
 * <p>If a later iteration then short-circuited on a decided-false loop condition, the carried
 * unknown was discarded ({@code unknown != null && !shortCircuited}) and the comprehension returned
 * a definite value computed from the stale accumulator, marked complete with no unknown attributes
 * — even though the true value depended on the unresolved attribute. The fix assigns the step as
 * the accumulator in the {@code Kind.CONDITIONAL} branch too, so a branch-derived {@link Unknown}
 * propagates through the result expression.
 */
// jspecify is not yet a dependency (dev.trufflecel is not @NullMarked package-by-package;
// see docs/TRUFFLECHECK_BASELINE.md), so this top-level test class is not @NullMarked.
@SuppressWarnings("RequireExplicitNullMarking")
public class ConditionalStepUnknownReproTest {

  private static final Map<String, Object> ROWS =
      Map.of(
          "rows",
          List.of(
              Map.of("flag", true, "secret", 1L),
              Map.of("flag", true, "secret", 2L),
              Map.of("flag", false)));

  /** Declares only {@code rows[1].secret} unresolved. */
  private static PartialActivation rows1SecretUnknown() {
    return PartialActivation.of(ROWS, AttributePattern.of("rows").qualify(1).qualify("secret"));
  }

  /** No declared unknowns: every read is definitive. */
  private static PartialActivation completeActivation() {
    return PartialActivation.of(ROWS);
  }

  private static Ast.Node flagEqTrue(String iter) {
    return Ast.Node.call(
        "==", Ast.Node.select(Ast.Node.identifier(iter), "flag", false), Ast.Node.literal(true));
  }

  private static Ast.Node secret(String iter) {
    return Ast.Node.select(Ast.Node.identifier(iter), "secret", false);
  }

  /**
   * Builds {@code collectUpToTrue(rows)} → {@code acc = []; for r in rows: if r.flag == true: acc =
   * r.flag == true ? acc + [r.secret] : acc; return acc}. The loop condition is {@code r.flag ==
   * true} (so a {@code flag:false} row short-circuits the loop) and the step is a bare ternary
   * whose decided-true branch reads a declared-unknown field.
   */
  private static Program conditionalStepProgram() {
    Macro loop =
        Macro.global(
            "collectUpToTrue",
            1,
            (ctx, target, args) -> {
              String acc = ctx.freshName();
              String iter = ctx.freshName();
              Ast.Node condition = flagEqTrue(iter);
              Ast.Node step =
                  Ast.Node.conditional(
                      condition,
                      Ast.Node.call("+", Ast.Node.identifier(acc), Ast.Node.list(secret(iter))),
                      Ast.Node.identifier(acc));
              return Ast.Node.comprehension(
                  acc,
                  iter,
                  "",
                  args.get(0),
                  Ast.Node.list(),
                  condition,
                  step,
                  Ast.Node.identifier(acc));
            });
    Environment env = Cel.newBuilder().variable("rows", CelType.DYN).macro(loop).build();
    return env.compile("collectUpToTrue(rows)");
  }

  /**
   * Control: the logically equivalent step written unconditionally as {@code acc + [r.secret]} (a
   * {@code Kind.CALL} step, never reaching the {@code Kind.CONDITIONAL} carve-out), over the same
   * loop condition. This form always assigned the step to the accumulator, so it surfaces the
   * correct incomplete {@link Unknown} even before the fix.
   */
  private static Program unconditionalStepProgram() {
    Macro loop =
        Macro.global(
            "collectUnconditional",
            1,
            (ctx, target, args) -> {
              String acc = ctx.freshName();
              String iter = ctx.freshName();
              Ast.Node condition = flagEqTrue(iter);
              Ast.Node step =
                  Ast.Node.call("+", Ast.Node.identifier(acc), Ast.Node.list(secret(iter)));
              return Ast.Node.comprehension(
                  acc,
                  iter,
                  "",
                  args.get(0),
                  Ast.Node.list(),
                  condition,
                  step,
                  Ast.Node.identifier(acc));
            });
    Environment env = Cel.newBuilder().variable("rows", CelType.DYN).macro(loop).build();
    return env.compile("collectUnconditional(rows)");
  }

  /**
   * The distinguishing scenario: iteration 2's ternary condition is decided true and the selected
   * branch value is the declared-unknown {@code rows[1].secret}; iteration 3 short-circuits on
   * {@code flag:false}. Before the fix the carried unknown was discarded and the stale accumulator
   * {@code [1]} was returned marked complete. After the fix the branch-derived {@link Unknown}
   * becomes the accumulator, so the result is incomplete and carries {@code rows[1].secret}.
   */
  @Test
  public void conditionalStepBranchUnknownIsIncompleteAfterShortCircuit() {
    var result = conditionalStepProgram().partialEvaluate(rows1SecretUnknown());
    assertNull(result.error());
    assertEquals(Unknown.of("rows[1].secret"), result.value());
    assertFalse(result.isComplete());
    assertEquals(Set.of("rows[1].secret"), result.unknownAttributes());
  }

  /**
   * The unconditional (call) form of the same computation must agree with the conditional form: an
   * incomplete {@link Unknown} carrying {@code rows[1].secret}. Before the fix the two forms
   * diverged; this pins the agreement so the divergence cannot return.
   */
  @Test
  public void unconditionalControlStepAgreesWithConditionalForm() {
    var conditional = conditionalStepProgram().partialEvaluate(rows1SecretUnknown());
    var unconditional = unconditionalStepProgram().partialEvaluate(rows1SecretUnknown());
    assertNull(unconditional.error());
    assertEquals(conditional.value(), unconditional.value());
    assertEquals(Unknown.of("rows[1].secret"), unconditional.value());
    assertFalse(unconditional.isComplete());
    assertEquals(conditional.unknownAttributes(), unconditional.unknownAttributes());
    assertEquals(Set.of("rows[1].secret"), unconditional.unknownAttributes());
  }

  /** Sanity: with no declared unknown pattern the conditional-step comprehension is complete. */
  @Test
  public void conditionalStepWithoutDeclaredUnknownsIsComplete() {
    var result = conditionalStepProgram().partialEvaluate(completeActivation());
    assertNull(result.error());
    assertEquals(List.of(1L, 2L), result.value());
    assertTrue(result.isComplete());
    assertTrue(result.unknownAttributes().isEmpty());
  }

  /**
   * When no later iteration short-circuits, the per-iteration carry is returned (the {@code unknown
   * != null && !shortCircuited} gate), and a {@code Kind.CONDITIONAL} step's branch-derived {@link
   * Unknown} must still merge into that carry. This guards the carry-merge path against the fix.
   */
  @Test
  public void conditionalStepBranchUnknownIsCarriedWhenNotShortCircuited() {
    Map<String, Object> allTrue =
        Map.of(
            "rows",
            List.of(
                Map.of("flag", true, "secret", 1L),
                Map.of("flag", true, "secret", 2L),
                Map.of("flag", true, "secret", 3L)));
    var activation =
        PartialActivation.of(allTrue, AttributePattern.of("rows").qualify(1).qualify("secret"));
    var result = conditionalStepProgram().partialEvaluate(activation);
    assertNull(result.error());
    assertEquals(Unknown.of("rows[1].secret"), result.value());
    assertFalse(result.isComplete());
    assertEquals(Set.of("rows[1].secret"), result.unknownAttributes());
  }

  /**
   * End-to-end: resolving the declared unknown attribute completes the comprehension with the value
   * the true (unknown) branch would have produced, matching the unconditional control form.
   */
  @Test
  public void advancingEvaluationResolvesBranchUnknown() {
    var partial = conditionalStepProgram().partialEvaluate(rows1SecretUnknown());
    assertFalse(partial.isComplete());
    var resolved =
        partial.advanceEvaluation(Map.of(Attribute.of("rows").qualify(1).qualify("secret"), 2L));
    assertNull(resolved.error());
    assertEquals(List.of(1L, 2L), resolved.value());
    assertTrue(resolved.isComplete());
    assertTrue(resolved.unknownAttributes().isEmpty());
  }
}
