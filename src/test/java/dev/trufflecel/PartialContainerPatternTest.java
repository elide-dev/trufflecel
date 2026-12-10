package dev.trufflecel;

import static org.junit.Assert.*;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.Test;

/**
 * Regression test for unknown-attribute patterns that ignore the container in partial evaluation.
 *
 * <p>A root identifier in a container is addressable under several names: checked programs ({@link
 * Environment#compile}) rewrite identifiers to the container-qualified declaration name, while
 * parse-only programs ({@link Environment#parse}) keep the raw source name and container-walk the
 * activation at value-lookup time. Unknown-pattern matching compared the pattern's variable against
 * exactly one attribute variable name, so a pattern spelled in the "other" name form silently never
 * matched: a missing binding that a matched pattern should turn into an {@link Unknown} instead
 * dead-ended with a hard {@code UNDECLARED} and an empty {@link PartialResult#unknownAttributes()}
 * while {@link PartialResult#isComplete()} was {@code false}.
 *
 * <p>Matching now tries every container-resolution candidate name (mirroring the runtime value
 * lookup), so patterns in either the bare or the container-qualified form match the same read.
 */
// jspecify is not a direct test dependency (Gazelle drops it), so this class is not @NullMarked;
// see docs/TRUFFLECHECK_BASELINE.md and DeepPatternReproTest.
@SuppressWarnings("RequireExplicitNullMarking")
public final class PartialContainerPatternTest {

  // --- Parse-only programs: the documented container-qualified pattern spelling ------------

  /**
   * A parse-only program in a container surfaces an {@link Unknown} for a container-qualified
   * pattern.
   */
  @Test
  public void parsedContainerQualifiedPatternSurfacesUnknown() {
    Environment env = Cel.newBuilder().container("x").inferVariables(true).build();
    Program program = env.parse("y");
    var activation = PartialActivation.of(Map.of(), AttributePattern.of("x.y"));
    var partial = program.partialEvaluate(activation);
    assertNull("container-qualified pattern should not dead-end with an error", partial.error());
    assertTrue(
        "container-qualified pattern should surface an Unknown",
        partial.value() instanceof Unknown);
    assertFalse(partial.isComplete());
    // The unknown is rooted at the read path variable (the raw source name), as in the working
    // bare-pattern case, so the caller resolves the name partial evaluation actually reported.
    assertEquals(Set.of("y"), partial.unknownAttributes());
  }

  /** Resolve-and-retry completes when the reported unknown is resolved by the caller. */
  @Test
  public void parsedContainerQualifiedPatternResolvesAndCompletes() {
    Environment env = Cel.newBuilder().container("x").inferVariables(true).build();
    Program program = env.parse("y");
    var activation = PartialActivation.of(Map.of(), AttributePattern.of("x.y"));
    var partial = program.partialEvaluate(activation);
    assertEquals(Unknown.of("y"), partial.value());
    var advanced = partial.advanceEvaluation(Map.of(Attribute.of("y"), 7L));
    assertTrue(
        "after resolving the reported unknown, evaluation should complete", advanced.isComplete());
    assertEquals(7L, advanced.value());
    assertEquals(Set.of(), advanced.unknownAttributes());
  }

  // --- No regression: the bare pattern spelling still matches a parse-only program -----------

  /** A bare-named pattern on a parse-only program in a container keeps working. */
  @Test
  public void parsedBarePatternStillSurfacesUnknown() {
    Environment env = Cel.newBuilder().container("x").inferVariables(true).build();
    Program program = env.parse("y");
    var activation = PartialActivation.of(Map.of(), AttributePattern.of("y"));
    var partial = program.partialEvaluate(activation);
    assertNull(partial.error());
    assertEquals(Unknown.of("y"), partial.value());
    assertFalse(partial.isComplete());
    assertEquals(Set.of("y"), partial.unknownAttributes());
    assertEquals(9L, partial.advanceEvaluation(Map.of(Attribute.of("y"), 9L)).value());
  }

  // --- Deeper reads: a qualified pattern matches a qualified read path ------------------------

  /**
   * A deeper qualified pattern surfaces an {@link Unknown} at the read path for a missing field.
   */
  @Test
  public void parsedContainerQualifiedDeepPatternSurfacesUnknownAtReadPath() {
    Environment env = Cel.newBuilder().container("x").inferVariables(true).build();
    Program program = env.parse("y.k");
    var activation = PartialActivation.of(Map.of(), AttributePattern.of("x.y").qualify("k"));
    var partial = program.partialEvaluate(activation);
    assertNull(partial.error());
    assertEquals(Unknown.of("y.k"), partial.value());
    assertEquals(Set.of("y.k"), partial.unknownAttributes());
    var advanced = partial.advanceEvaluation(Map.of(Attribute.of("y").qualify("k"), 4L));
    assertTrue(advanced.isComplete());
    assertEquals(4L, advanced.value());
  }

  /** A qualified pattern with a present root still hides nothing and surfaces the field unknown. */
  @Test
  public void parsedContainerQualifiedPatternWithPresentRootSurfacesFieldUnknown() {
    Environment env = Cel.newBuilder().container("x").inferVariables(true).build();
    Program program = env.parse("y.k");
    // The value is reachable under the container-qualified binding key "x.y" (runtime container
    // walk),
    // but "k" is absent, so the partial pattern over y.k must still surface an Unknown.
    var activation =
        PartialActivation.of(Map.of("x.y", Map.of()), AttributePattern.of("x.y").qualify("k"));
    var partial = program.partialEvaluate(activation);
    assertNull(partial.error());
    assertEquals(Unknown.of("y.k"), partial.value());
    assertEquals(Set.of("y.k"), partial.unknownAttributes());
  }

  // --- Checked programs: the container-qualified pattern keeps matching the resolved name ------

  /** A checked program with a container-qualified pattern (the resolved name) still matches. */
  @Test
  public void checkedContainerQualifiedPatternStillMatchesResolvedName() {
    Environment env = Cel.newBuilder().container("x").variable("x.y", CelType.INT).build();
    Program program = env.compile("y"); // checker resolves y -> x.y
    var activation = PartialActivation.of(Map.of(), AttributePattern.of("x.y"));
    var partial = program.partialEvaluate(activation);
    assertNull(partial.error());
    assertEquals(Unknown.of("x.y"), partial.value());
    assertEquals(Set.of("x.y"), partial.unknownAttributes());
    assertEquals(7L, partial.advanceEvaluation(Map.of(Attribute.of("x.y"), 7L)).value());
  }

  // --- Sibling isolation: a non-intersecting read keeps its {@code UNDECLARED} error -----------

  /** A genuinely disjoint identifier still hard-errors; the candidate match is not over-broad. */
  @Test
  public void disjointIdentifierStillErrorsAfterContainerWalk() {
    Environment env = Cel.newBuilder().container("x").inferVariables(true).build();
    Program program = env.parse("z");
    var activation = PartialActivation.of(Map.of(), AttributePattern.of("x.y"));
    var partial = program.partialEvaluate(activation);
    assertNotNull("a disjoint read should still raise UNDECLARED", partial.error());
    assertEquals(CelException.Code.UNDECLARED, partial.error().code());
    assertEquals(Set.of(), partial.unknownAttributes());
    assertFalse(partial.isComplete());
  }

  /** A deeper read of a sibling field outside the pattern keeps its missing-field error. */
  @Test
  public void disjointFieldKeepsNoSuchKeyForContainerQualifiedPattern() {
    Environment env = Cel.newBuilder().container("x").inferVariables(true).build();
    Program program = env.parse("y.other");
    var activation =
        PartialActivation.of(Map.of("x.y", Map.of()), AttributePattern.of("x.y").qualify("k"));
    var partial = program.partialEvaluate(activation);
    assertNotNull(partial.error());
    assertEquals(CelException.Code.NO_SUCH_KEY, partial.error().code());
    assertEquals(Set.of(), partial.unknownAttributes());
  }

  // --- Nested containers and presence --------------------------------------------------------

  /** A nested container walks all prefixes: a pattern in any container-qualified form matches. */
  @Test
  public void nestedContainerQualifiedPatternSurfacesUnknown() {
    Environment env = Cel.newBuilder().container("a.b").inferVariables(true).build();
    Program program = env.parse("y");
    var activation = PartialActivation.of(Map.of(), AttributePattern.of("a.b.y"));
    var partial = program.partialEvaluate(activation);
    assertNull(partial.error());
    assertEquals(Unknown.of("y"), partial.value());
    assertEquals(Set.of("y"), partial.unknownAttributes());
    assertEquals(5L, partial.advanceEvaluation(Map.of(Attribute.of("y"), 5L)).value());
  }

  /** A presence test under a qualified pattern yields an {@link Unknown}, not a hard error. */
  @Test
  public void presenceTestUnderContainerQualifiedPatternYieldsUnknown() {
    Environment env = Cel.newBuilder().container("x").inferVariables(true).build();
    Program program = env.parse("has(y.k)");
    var activation = PartialActivation.of(Map.of(), AttributePattern.of("x.y").qualify("k"));
    var partial = program.partialEvaluate(activation);
    assertNull(partial.error());
    assertEquals(Unknown.of("y.k"), partial.value());
  }

  // --- Absolute names: candidate expansion does not apply to reads that don't walk ------------

  /**
   * An absolute name (".x") reads the bare declaration directly and never walks the container, so a
   * container-qualified pattern does not match it: the resolved value is returned, not an Unknown.
   */
  @Test
  public void absoluteNameIgnoresContainerQualifiedPattern() {
    Environment env = Cel.newBuilder().container("a").inferVariables(true).build();
    var activation = PartialActivation.of(Map.of("x", 1L), AttributePattern.of("a.x"));
    assertEquals(1L, env.parse(".x").partialEvaluate(activation).value());
  }

  /** An absolute field read likewise ignores a container-qualified pattern on the root. */
  @Test
  public void absoluteFieldReadIgnoresContainerQualifiedPattern() {
    Environment env = Cel.newBuilder().container("a").inferVariables(true).build();
    var activation =
        PartialActivation.of(Map.of("x", Map.of("k", 2L)), AttributePattern.of("a.x").qualify("k"));
    assertEquals(2L, env.parse(".x.k").partialEvaluate(activation).value());
  }

  /** A bare pattern still matches an absolute name, since the bare name is always a candidate. */
  @Test
  public void absoluteNameMatchesBarePattern() {
    Environment env = Cel.newBuilder().container("a").inferVariables(true).build();
    var activation = PartialActivation.of(Map.of(), AttributePattern.of("x"));
    var partial = env.parse(".x").partialEvaluate(activation);
    assertNull(partial.error());
    assertEquals(Unknown.of("x"), partial.value());
    assertEquals(Set.of("x"), partial.unknownAttributes());
  }

  // --- Checked programs: a checker-resolved name does not over-expand candidates -------------

  /**
   * A checked program resolves a bare name to the container-qualified declaration, which reads the
   * selected declaration exactly; a container-qualified pattern (the resolved name) still matches.
   */
  @Test
  public void checkedResolvedNameMatchesContainerQualifiedPattern() {
    Environment env = Cel.newBuilder().container("a").variable("a.y", CelType.INT).build();
    Program program = env.compile("y"); // checker resolves y -> a.y
    var activation = PartialActivation.of(Map.of(), AttributePattern.of("a.y"));
    var partial = program.partialEvaluate(activation);
    assertNull(partial.error());
    assertEquals(Unknown.of("a.y"), partial.value());
    assertEquals(Set.of("a.y"), partial.unknownAttributes());
  }

  /**
   * A bare pattern does not match a checker-resolved name, since the resolved name is the only
   * candidate and the bare name never participates.
   */
  @Test
  public void checkedResolvedNameIgnoresBarePattern() {
    Environment env = Cel.newBuilder().container("a").variable("a.y", CelType.INT).build();
    Program program = env.compile("y"); // checker resolves y -> a.y
    var activation = PartialActivation.of(Map.of(), AttributePattern.of("y"));
    var partial = program.partialEvaluate(activation);
    assertNotNull("bare pattern should not match the checker-resolved name", partial.error());
    assertEquals(CelException.Code.UNDECLARED, partial.error().code());
    assertEquals(Set.of(), partial.unknownAttributes());
  }

  // --- Sanity: container-less partial evaluation is unchanged ----------------------------------

  /** Without a container, the single name form is the only candidate, so behavior is unchanged. */
  @Test
  public void containerlessPatternStillMatchesAndResolves() {
    var activation = PartialActivation.of(Map.of(), AttributePattern.of("data").qualify("secret"));
    assertEquals(
        Unknown.of("data.secret"), Cel.compile("data.secret").partialEvaluate(activation).value());
    var advanced =
        Cel.compile("data.secret")
            .partialEvaluate(activation)
            .advanceEvaluation(Map.of(Attribute.of("data").qualify("secret"), 8L));
    assertTrue(advanced.isComplete());
    assertEquals(8L, advanced.value());
  }

  // --- Validation: resolve still rejects truly-unrelated attributes --------------------------

  /** {@link PartialActivation#resolve} still rejects attributes outside every pattern. */
  @Test
  public void resolveRejectsAttributeOutsideAnyPatternContainerCase() {
    Environment env = Cel.newBuilder().container("x").inferVariables(true).build();
    Program program = env.parse("y");
    var activation = PartialActivation.of(Map.of(), AttributePattern.of("x.y"));
    var partial = program.partialEvaluate(activation);
    // Resolving a genuinely unrelated attribute is still rejected, and resolving the reported
    // unknown always succeeds: both name forms the caller might supply for the reported root.
    var unrelated = Map.of(Attribute.of("z"), 1L);
    assertThrows(IllegalArgumentException.class, () -> partial.advanceEvaluation(unrelated));
  }

  /**
   * {@link AttributePattern#candidateNames} enumerates prefixes longest-first, then the bare name.
   */
  @Test
  public void candidateNamesEnumerateContainerPrefixesThenBareName() {
    assertEquals(List.of("y"), AttributePattern.candidateNames("y", ""));
    assertEquals(List.of("x.y", "y"), AttributePattern.candidateNames("y", "x"));
    assertEquals(List.of("a.b.y", "a.y", "y"), AttributePattern.candidateNames("y", "a.b"));
    // The fully-qualified name of a deeper container: each shorter container prefix then bare.
    assertEquals(List.of("a.b.y.z", "a.y.z", "y.z"), AttributePattern.candidateNames("y.z", "a.b"));
  }
}
