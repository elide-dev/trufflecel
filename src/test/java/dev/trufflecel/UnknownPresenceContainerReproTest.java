package dev.trufflecel;

import static org.junit.Assert.*;
import java.util.Map;
import java.util.Set;
import org.junit.Test;

/**
 * Regression test for {@code has()} on a present container with a missing member under a
 * container-qualified unknown-attribute pattern that is deeper than the presence-tested path.
 *
 * <p>The presence fast path for {@code has()} on a present container with a missing member is
 * served by {@link PartialState#unknownPresence}, which must mirror {@link PartialState#missing}
 * and yield an {@link Unknown} whenever a declared pattern intersects the unresolved read path so a
 * later {@link PartialActivation#resolve} could still supply the key. After commit {@code 4b6e116}
 * made pattern matching candidate-aware across every sibling call site, {@code unknownPresence}
 * alone still called the single-argument {@link AttributePattern#intersects(Attribute)}, which
 * compares the pattern's variable to exactly one read-path root variable name. A parse-only bare
 * read like {@code y.k} is spelled {@code x.y.k} in a container-qualified pattern, so the exact
 * compare {@code "x.y".equals("y")} rejected the match and {@code has(y.k)} returned a definitive
 * {@code false} (complete, no unknowns) while the same activation's non-presence read {@code y.k}
 * correctly yielded {@link Unknown}.
 *
 * <p>This combination — a present container root, an absent leaf member, {@code has()} over the
 * leaf, and a container-qualified pattern deeper than the read path — is the corner that {@link
 * PartialContainerPatternTest} does not cover (its only {@code has()} case uses a fully missing
 * root that routes through {@code missing}, and its present-root cases are plain reads).
 */
// jspecify is not a direct test dependency (Gazelle drops it), so this class is not @NullMarked;
// see docs/TRUFFLECHECK_BASELINE.md and DeepPatternReproTest.
@SuppressWarnings("RequireExplicitNullMarking")
public final class UnknownPresenceContainerReproTest {

  /**
   * A parse-only {@code has(y.k)} over a present map {@code x.y} lacking {@code k} under the
   * container-qualified deeper pattern {@code x.y.k.deep} yields an {@link Unknown} (not a terminal
   * {@code false}), because a later {@link PartialActivation#resolve} of {@code y.k} could still
   * place {@code k} in the map and flip the answer to {@code true}.
   */
  @Test
  public void hasUnderContainerQualifiedDeeperPatternYieldsUnknown() {
    Environment env = Cel.newBuilder().container("x").inferVariables(true).build();
    Program program = env.parse("has(y.k)");
    var activation =
        PartialActivation.of(
            Map.of("x.y", Map.of()), AttributePattern.of("x.y").qualify("k").qualify("deep"));
    var partial = program.partialEvaluate(activation);
    assertNull("presence fast path should not dead-end with an error", partial.error());
    assertEquals(Unknown.of("y.k"), partial.value());
    assertFalse(
        "presence test is not yet definitive under an overlapping pattern", partial.isComplete());
    assertEquals(Set.of("y.k"), partial.unknownAttributes());
  }

  /**
   * Parity with the non-presence read: {@code y.k} on the same activation yields the same {@link
   * Unknown} (via the candidate-aware {@code missing}/{@code consume} path), so {@code has()} and
   * the plain read agree on a present container with a missing member under a qualified deeper
   * pattern. Guards against {@code unknownPresence} drifting from {@code missing} again — the exact
   * inconsistency that caused this bug.
   */
  @Test
  public void hasParityWithPlainReadOnSameActivation() {
    Environment env = Cel.newBuilder().container("x").inferVariables(true).build();
    var activation =
        PartialActivation.of(
            Map.of("x.y", Map.of()), AttributePattern.of("x.y").qualify("k").qualify("deep"));
    var hasResult = env.parse("has(y.k)").partialEvaluate(activation);
    var readResult = env.parse("y.k").partialEvaluate(activation);
    assertNull(hasResult.error());
    assertNull(readResult.error());
    assertEquals(readResult.value(), hasResult.value());
    assertEquals(readResult.isComplete(), hasResult.isComplete());
    assertEquals(readResult.unknownAttributes(), hasResult.unknownAttributes());
  }

  /**
   * End-to-end resolve-and-retry: the first partial eval yields an {@link Unknown} for {@code
   * has(y.k)} under the deeper qualified pattern; supplying {@code y.k} via {@link
   * PartialResult#advanceEvaluation} re-evaluates and flips the answer to {@code true}, so retry
   * logic no longer stops early at a wrong {@code false}.
   */
  @Test
  public void resolveAndRetryFlipsUnknownToTrue() {
    Environment env = Cel.newBuilder().container("x").inferVariables(true).build();
    Program program = env.parse("has(y.k)");
    var activation =
        PartialActivation.of(
            Map.of("x.y", Map.of()), AttributePattern.of("x.y").qualify("k").qualify("deep"));
    var first = program.partialEvaluate(activation);
    assertNull(first.error());
    assertEquals(Unknown.of("y.k"), first.value());
    assertFalse(first.isComplete());

    var resolved = first.advanceEvaluation(Map.of(Attribute.of("y").qualify("k"), 7L));
    assertNull(resolved.error());
    assertEquals(true, resolved.value());
    assertTrue(resolved.isComplete());
    assertEquals(Set.of(), resolved.unknownAttributes());
  }

  /**
   * A failed presence test whose path does not overlap the declared pattern stays a definitive
   * {@code false}: the candidate-aware fix does not surface spurious unknowns for disjoint paths.
   */
  @Test
  public void hasUnderDisjointContainerQualifiedPatternKeepsDefinitiveFalse() {
    Environment env = Cel.newBuilder().container("x").inferVariables(true).build();
    Program program = env.parse("has(y.k)");
    var activation =
        PartialActivation.of(
            Map.of("x.y", Map.of()), AttributePattern.of("x.y").qualify("other").qualify("deep"));
    var partial = program.partialEvaluate(activation);
    assertNull(partial.error());
    assertEquals(false, partial.value());
    assertTrue(partial.isComplete());
    assertEquals(Set.of(), partial.unknownAttributes());
  }

  /**
   * A present member returns a definitive {@code true}: {@code unknownPresence} is consulted only
   * on a failed presence test, so a satisfied {@code has()} is unaffected by an overlapping
   * pattern.
   */
  @Test
  public void hasOnPresentMemberStaysDefinitiveTrueUnderPartialEvaluation() {
    Environment env = Cel.newBuilder().container("x").inferVariables(true).build();
    Program program = env.parse("has(y.k)");
    var activation =
        PartialActivation.of(
            Map.of("x.y", Map.of("k", 7L)),
            AttributePattern.of("x.y").qualify("k").qualify("deep"));
    var partial = program.partialEvaluate(activation);
    assertNull(partial.error());
    assertEquals(true, partial.value());
    assertTrue(partial.isComplete());
    assertEquals(Set.of(), partial.unknownAttributes());
  }

  /**
   * Plain (non-partial) evaluation is unchanged: {@code unknownPresence} declines outside partial
   * evaluation, so {@code has(y.k)} returns a definitive {@code false} on an empty map and {@code
   * true} when {@code k} is present.
   */
  @Test
  public void plainEvaluationIsUnchangedByPartialEvalGuard() {
    Environment env = Cel.newBuilder().container("x").inferVariables(true).build();
    Program program = env.parse("has(y.k)");
    assertFalse(program.test(Map.of("x.y", Map.of())));
    assertTrue(program.test(Map.of("x.y", Map.of("k", 7L))));
  }
}
