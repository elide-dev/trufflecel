package dev.trufflecel;

import static org.junit.Assert.*;
import java.util.Map;
import java.util.Set;
import org.junit.Test;

/**
 * Regression test for the resolve-and-retry livelock when resolutions are supplied under a
 * container-qualified attribute spelling.
 *
 * <p>{@link PartialActivation#resolve(Map, String)} accepts a resolution supplied under any
 * container-resolution candidate name (bare or container-qualified) of a pattern's root variable,
 * mirroring {@link AttributePattern#candidateNames}. But the binding side ({@link PartialState})
 * matched a stored resolution key against the evaluation read path with exact root-variable
 * equality via {@link Attribute#prefixOf}. For a parse-only program ({@link Environment#parse}) the
 * read path's root variable is the bare source name ({@code EvalContext.rootBinding} builds {@code
 * Attribute.of(name)}), even when evaluating under a container, while the supplied resolution could
 * be keyed by the container-qualified spelling (e.g. {@code "a.b.y"}). The qualified key could
 * never prefix-match the bare read-path variable, so every {@link PartialResult#advanceEvaluation}
 * was a silent no-op that left the result exactly as incomplete as before, and the documented
 * resolve-and-retry loop livelocked forever with no exception and no diagnostic.
 *
 * <p>Binding is now candidate-aware (mirroring the acceptance side): a resolution key covers a read
 * path when its root variable is any container-resolution candidate name of the read path's
 * variable (or the bare name when the read did not walk the container) and its qualifiers prefix
 * the path. Both name forms the caller might supply for the reported root now bind.
 */
// jspecify is not a direct test dependency (Gazelle drops it), so this class is not @NullMarked;
// see docs/TRUFFLECHECK_BASELINE.md and DeepPatternReproTest.
@SuppressWarnings("RequireExplicitNullMarking")
public final class ContainerQualifiedResolveReproTest {

  // --- Parse-only programs: the container-qualified supply must bind ------------------------

  /**
   * The bug: a container-qualified supply (the spelling the resolve contract blesses) must bind a
   * parse-only read whose root variable stays bare, completing the resolve-and-retry loop.
   */
  @Test
  public void containerQualifiedSupplyCompletesParseOnlyRead() {
    Environment env = Cel.newBuilder().container("a.b").inferVariables(true).build();
    Program program = env.parse("y");
    var activation = PartialActivation.of(Map.of(), AttributePattern.of("a.b.y"));
    var partial = program.partialEvaluate(activation);
    // The read path keeps the bare source name; the unknown is rooted there, not at "a.b.y".
    assertEquals(Unknown.of("y"), partial.value());
    assertEquals(Set.of("y"), partial.unknownAttributes());
    assertFalse("first evaluation is incomplete", partial.isComplete());

    var advanced = partial.advanceEvaluation(Map.of(Attribute.of("a.b.y"), 5L));
    assertTrue("qualified supply must bind and complete", advanced.isComplete());
    assertEquals(5L, advanced.value());
    assertEquals(Set.of(), advanced.unknownAttributes());
  }

  /** Control: the bare spelling the evaluation reported still completes (no regression). */
  @Test
  public void bareSupplyControlStillCompletesParseOnlyRead() {
    Environment env = Cel.newBuilder().container("a.b").inferVariables(true).build();
    Program program = env.parse("y");
    var activation = PartialActivation.of(Map.of(), AttributePattern.of("a.b.y"));
    var partial = program.partialEvaluate(activation);
    var advanced = partial.advanceEvaluation(Map.of(Attribute.of("y"), 5L));
    assertTrue(advanced.isComplete());
    assertEquals(5L, advanced.value());
  }

  /**
   * The resolve-and-retry loop terminates when the caller feeds the container-qualified spelling on
   * every iteration. Before the fix each advance was a silent no-op that reproduced the same
   * incomplete result, so the loop spun forever. Bounded here so the bug is a test failure, not a
   * hang.
   */
  @Test
  public void resolveAndRetryLoopWithQualifiedSupplyTerminates() {
    Environment env = Cel.newBuilder().container("a.b").inferVariables(true).build();
    Program program = env.parse("y");
    var activation = PartialActivation.of(Map.of(), AttributePattern.of("a.b.y"));
    var current = program.partialEvaluate(activation);
    assertFalse("seed result is incomplete", current.isComplete());
    var supply = Map.of(Attribute.of("a.b.y"), 5L);
    int iterations = 0;
    while (!current.isComplete() && iterations < 4) {
      current = current.advanceEvaluation(supply);
      iterations++;
    }
    assertTrue(
        "resolve-and-retry loop must terminate on a qualified supply (no silent no-op livelock)",
        current.isComplete());
    assertEquals(5L, current.value());
    assertEquals(Set.of(), current.unknownAttributes());
  }

  /**
   * An intermediate container prefix spelling (not the fully-qualified form) also binds: with
   * container {@code a.b} the candidate names of {@code y} are {@code [a.b.y, a.y, y]}, so a supply
   * of {@code a.y} or a pattern spelled {@code a.y} must resolve the same parse-only read.
   */
  @Test
  public void intermediateContainerPrefixSupplyCompletesParseOnlyRead() {
    Environment env = Cel.newBuilder().container("a.b").inferVariables(true).build();
    Program program = env.parse("y");
    // Pattern spelled in the intermediate-prefix form; accepted because the bare name is a
    // candidate of itself, and the supplied spelling mirrors the pattern's variable.
    var activation = PartialActivation.of(Map.of(), AttributePattern.of("a.y"));
    var partial = program.partialEvaluate(activation);
    assertEquals(Unknown.of("y"), partial.value());
    assertEquals(Set.of("y"), partial.unknownAttributes());
    assertFalse(partial.isComplete());

    var advanced = partial.advanceEvaluation(Map.of(Attribute.of("a.y"), 11L));
    assertTrue(advanced.isComplete());
    assertEquals(11L, advanced.value());
    assertEquals(Set.of(), advanced.unknownAttributes());
  }

  // --- Deep reads: a container-qualified root supply with a deeper qualifier binds ------------

  /**
   * A container-qualified supply that also qualifies a field binds a deep parse-only read: the
   * qualifying path matches after candidate expansion of the root.
   */
  @Test
  public void containerQualifiedDeepSupplyCompletesParseOnlyRead() {
    Environment env = Cel.newBuilder().container("a.b").inferVariables(true).build();
    Program program = env.parse("y.k");
    var activation = PartialActivation.of(Map.of(), AttributePattern.of("a.b.y").qualify("k"));
    var partial = program.partialEvaluate(activation);
    assertEquals(Unknown.of("y.k"), partial.value());
    assertEquals(Set.of("y.k"), partial.unknownAttributes());
    assertFalse(partial.isComplete());

    var advanced = partial.advanceEvaluation(Map.of(Attribute.of("a.b.y").qualify("k"), 9L));
    assertTrue(advanced.isComplete());
    assertEquals(9L, advanced.value());
    assertEquals(Set.of(), advanced.unknownAttributes());
  }

  // --- Control: a checked program (read path variable is the qualified name) ---------------

  /**
   * Isolates the defect to parse-only programs: a checked program resolves the bare name to the
   * container-qualified declaration, so the read path variable really is {@code a.y} and the
   * qualified supply already bound before the fix. This must keep passing.
   */
  @Test
  public void checkedProgramQualifiedSupplyStillBinds() {
    Environment env = Cel.newBuilder().container("a").variable("a.y", CelType.INT).build();
    Program program = env.compile("y"); // checker resolves y -> a.y
    var activation = PartialActivation.of(Map.of(), AttributePattern.of("a.y"));
    var partial = program.partialEvaluate(activation);
    assertEquals(Unknown.of("a.y"), partial.value());
    assertEquals(Set.of("a.y"), partial.unknownAttributes());
    assertFalse(partial.isComplete());

    var advanced = partial.advanceEvaluation(Map.of(Attribute.of("a.y"), 7L));
    assertTrue(advanced.isComplete());
    assertEquals(7L, advanced.value());
  }
}
