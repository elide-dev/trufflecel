package dev.trufflecel;

import static org.junit.Assert.*;

import java.util.*;
import org.junit.Test;

/**
 * Regression coverage for unchecked (parse-only) programs evaluated with a non-empty container
 * whose input map uses container-qualified keys backed by one-shot iterables. Before the fix the
 * checker recorded only the bare root name in the binding layout, while evaluation resolved the
 * root by reading the container-prefixed spelling first, so {@link BorrowedBindings} never found a
 * cache slot for the spelling eval actually read and re-converted the raw binding on every
 * reference (draining one-shot iterables). The checked path was already correct because its
 * resolved layout key equals the eval spelling.
 */
public class ContainerBindingCacheBugTest {
  private static Iterable<Long> oneShot(long... values) {
    List<Long> list = new ArrayList<>();
    for (long v : values) list.add(v);
    Iterator<Long> it = list.iterator();
    return () -> it;
  }

  /** Original report: a one-shot iterable must survive multiple references under a container. */
  @Test
  public void containerQualifiedOneShotIterableSurvivesMultipleReferences() {
    var program = Cel.newBuilder().container("example").build().parse("values[0] + values[1]");
    assertEquals(3L, program.evaluate(Map.of("example.values", oneShot(1L, 2L))));
  }

  /** The conversion (iterator() acquisition) runs once per evaluation, not once per reference. */
  @Test
  public void conversionRunsOnceForContainerQualifiedKey() {
    var program = Cel.newBuilder().container("example").build().parse("values[0] + values[1]");
    int[] traversals = {0};
    Iterable<Long> counting =
        () -> {
          traversals[0]++;
          return List.of(1L, 2L).iterator();
        };
    assertEquals(3L, program.evaluate(Map.of("example.values", counting)));
    assertEquals(1, traversals[0]);
  }

  /** Inferred-variable unchecked root also resolves and caches the container-qualified spelling. */
  @Test
  public void inferredVariableContainerQualifiedOneShotIterableSurvivesMultipleReferences() {
    var program =
        Cel.newBuilder().container("example").inferVariables(true).build().parse("v[0] + v[1]");
    assertEquals(3L, program.evaluate(Map.of("example.v", oneShot(1L, 2L))));
  }

  /**
   * Checked (compiled) roots read the exact resolved declaration and must not resolve a
   * container-qualified shadow key. The fix touches only the unchecked path; the checked invariant
   * is unchanged.
   */
  @Test
  public void checkedInferredVariableRejectsContainerQualifiedShadowKey() {
    var program =
        Cel.newBuilder().container("example").inferVariables(true).build().compile("v[0] + v[1]");
    assertEquals(
        CelException.Code.UNDECLARED,
        assertThrows(
                CelException.class, () -> program.evaluate(Map.of("example.v", oneShot(1L, 2L))))
            .code());
    assertEquals(3L, program.evaluate(Map.of("v", oneShot(1L, 2L))));
  }

  /** The bare-key fast path under a container is unchanged: cached, one conversion. */
  @Test
  public void bareKeyOneShotIterableStillCached() {
    var program = Cel.newBuilder().container("example").build().parse("values[0] + values[1]");
    int[] traversals = {0};
    Iterable<Long> counting =
        () -> {
          traversals[0]++;
          return List.of(1L, 2L).iterator();
        };
    assertEquals(3L, program.evaluate(Map.of("values", counting)));
    assertEquals(1, traversals[0]);
  }

  /** A nested container walks the innermost prefix first; candidates at every level get a slot. */
  @Test
  public void twoLevelContainerQualifiedOneShotIterableSurvivesMultipleReferences() {
    var program = Cel.newBuilder().container("a.b").build().parse("values[0] + values[1]");
    assertEquals(3L, program.evaluate(Map.of("a.b.values", oneShot(1L, 2L))));
  }

  /** Each prefix level can be the resolved spelling when a shorter key is absent. */
  @Test
  public void twoLevelContainerOuterPrefixResolvesAndCachesOnce() {
    var program = Cel.newBuilder().container("a.b").build().parse("values[0] + values[1]");
    int[] traversals = {0};
    Iterable<Long> counting =
        () -> {
          traversals[0]++;
          return List.of(1L, 2L).iterator();
        };
    assertEquals(3L, program.evaluate(Map.of("a.values", counting)));
    assertEquals(1, traversals[0]);
  }

  /** Eval reads the container-qualified spelling first; only that binding is converted. */
  @Test
  public void containerQualifiedSpellingWinsOverBare() {
    var program = Cel.newBuilder().container("example").build().parse("values[0] + values[1]");
    // Bare would yield 3 (1+2); qualified yields 30 (10+20). Eval must read the qualified one.
    assertEquals(
        30L,
        program.evaluate(Map.of("example.values", List.of(10L, 20L), "values", List.of(1L, 2L))));
  }

  /** Absolute references skip the container walk and cache the bare spelling, unchanged. */
  @Test
  public void absoluteReferenceSkipsContainerWalkAndCachesOnce() {
    var program = Cel.newBuilder().container("example").build().parse(".values[0] + .values[1]");
    int[] traversals = {0};
    Iterable<Long> counting =
        () -> {
          traversals[0]++;
          return List.of(1L, 2L).iterator();
        };
    assertEquals(3L, program.evaluate(Map.of("values", counting)));
    assertEquals(1, traversals[0]);
    // The container-qualified key must not be read for an absolute reference.
    assertEquals(
        3L,
        program.evaluate(Map.of("example.values", List.of(99L, 99L), "values", List.of(1L, 2L))));
  }

  /** An empty container records only the bare name (the single-slot fast path is preserved). */
  @Test
  public void emptyContainerRecordsOnlyBareName() {
    var program = Cel.newBuilder().build().parse("values[0] + values[1]");
    int[] traversals = {0};
    Iterable<Long> counting =
        () -> {
          traversals[0]++;
          return List.of(1L, 2L).iterator();
        };
    assertEquals(3L, program.evaluate(Map.of("values", counting)));
    assertEquals(1, traversals[0]);
  }
}
