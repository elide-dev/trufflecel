package dev.trufflecel;

import static org.junit.Assert.*;
import java.util.*;
import org.junit.Test;

/**
 * Regression test for the empty-attribute {@link Unknown} livelock.
 *
 * <p>{@link Unknown} is the public sentinel host code places in bindings, environment constants,
 * and host-function return values to signal "this attribute's value is not available yet" to
 * partial evaluation. {@link PartialResult#isComplete()} is {@code false} for any {@link Unknown}
 * while {@link PartialResult#unknownAttributes()} echoes back its attribute set, so an {@link
 * Unknown} built with an empty set dead-ended the documented resolve-and-retry loop: {@code
 * isComplete()} was {@code false} while {@code unknownAttributes()} was empty, and {@code
 * advanceEvaluation(unknownAttributes())} could never make progress, silently hanging the caller's
 * loop. The compact constructor now rejects an empty set so the dead-end is an immediate,
 * actionable embedder error instead of an unresolvable livelock, matching the package's
 * embedder-facing validation convention ({@link AttributePattern}, {@link Attribute}) and the
 * engine's own invariant for internally-produced unknowns.
 */
// jspecify is not yet a dependency (dev.trufflecel is not @NullMarked package-by-package;
// see docs/TRUFFLECHECK_BASELINE.md), so this top-level test class is not @NullMarked.
@SuppressWarnings("RequireExplicitNullMarking")
public class EmptyUnknownReproTest {

  /** The fix: an empty attribute set is rejected at construction. */
  @Test
  public void emptyAttributeSetIsRejected() {
    assertThrows(IllegalArgumentException.class, () -> new Unknown(Set.of()));
  }

  /**
   * The host binding path that previously livelocked now fails fast: constructing an empty {@link
   * Unknown} throws before the partial-evaluation loop can observe an unattributable result.
   */
  // The throwing expression is the binding-construction call itself: the Unknown constructor fires
  // while building the map value, before PartialActivation.of can run, so nothing inside this
  // assertThrows lambda can be hoisted out without throwing before the assertion. The rule's
  // premise (incidental logic that can move outside the throwing statement) does not hold here.
  @SuppressWarnings("AssertThrowsMinimizer")
  @Test
  public void emptyUnknownInBindingFailsFastAtConstruction() {
    assertThrows(
        IllegalArgumentException.class,
        () -> PartialActivation.of(Map.of("x", new Unknown(Set.of()))));
  }

  /**
   * The host-function return path cited in the bug report no longer livelocks: a host function
   * whose implementation returns an {@link Unknown} built from a dynamically-computed attribute set
   * that happens to be empty surfaces an immediate, actionable {@link CelException} ({@code
   * INVALID_ARGUMENT}) on the {@link PartialResult}, rather than an incomplete, unattributable
   * result that hangs the retry loop.
   *
   * <p>{@link FunctionOverloads#invoke} and {@code Functions.applyHost} catch the {@link
   * IllegalArgumentException} thrown by the {@link Unknown} constructor and wrap it as a CEL
   * evaluation error, so the embedder sees a guest-visible error rather than a raw JDK exception.
   */
  @Test
  public void emptyUnknownFromHostFunctionFailsFastAtEvaluation() {
    var env =
        Cel.newBuilder()
            .function(
                "produceUnknown", List.of(), CelType.DYN, args -> new Unknown(computedEmpty()))
            .build();
    var program = env.compile("produceUnknown()");
    var activation = PartialActivation.of(Map.of(), AttributePattern.of("x"));
    var partial = program.partialEvaluate(activation);
    var error = partial.error();
    assertNotNull("empty-Unknown host function must surface an error", error);
    assertEquals(CelException.Code.INVALID_ARGUMENT, error.code());
    var message = error.getMessage();
    assertNotNull("error message must be present", message);
    assertTrue(
        "error must name the empty-attribute invariant",
        message.contains("unknown requires at least one attribute"));
    assertFalse("result is not complete", partial.isComplete());
    assertEquals(Set.of(), partial.unknownAttributes());
  }

  /** Models a host integration whose unknown-attribute set is computed dynamically and is empty. */
  private static Set<String> computedEmpty() {
    var set = new TreeSet<String>();
    // Emptiness arises from runtime conditions, not a constant.
    return set;
  }
}
