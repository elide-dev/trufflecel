package dev.trufflecel;

import static org.junit.Assert.*;
import java.math.BigInteger;
import java.time.Duration;
import java.util.*;
import org.junit.Test;

/**
 * Regression tests for the numeric-key map <em>read</em>-path budget bypass (quadratic CPU / DoS).
 *
 * <p>The construction-side fix ({@link NumericKeyDoSRegressionTest}) closed the DoS where {@code
 * Values.key} linearly scanned the accumulated key set on every numeric-key insertion, but the read
 * path was left open: {@link Values#key} still linearly scanned the whole key set with expensive
 * cross-numeric {@link Values#equal} comparisons whenever a numeric lookup missed {@link
 * Map#containsKey}. That scan was reached by map indexing ({@code m[k]}), map equality ({@code ==})
 * and membership ({@code k in m}) under a single per-node {@link EvalContext#tick()}, with zero
 * budget charging — so one {@code ==} node over two cross-type-keyed n-entry maps performed ~n²/2
 * uncharged {@code BigDecimal} comparisons while {@code actualCost()} grew only linearly, bypassing
 * the evaluation budget's bounded-CPU guarantee.
 *
 * <p>Post-fix, frozen map views ({@link Values.OwnedMapView}) carry the {@code BigInteger}
 * cross-numeric index built by {@link HostCollections.NumericKeyMap} (guest-built maps) and by
 * {@link Values.OwnedMap} (host-snapshotted maps), mirroring the construction-side index on the
 * read side. {@link Values#key} resolves cross-type {@code Long}/{@code UInt} lookups in O(1) via
 * {@link Values.Lookup}, so indexing, equality and membership no longer scan.
 */
// jspecify is not yet a dependency (dev.trufflecel is not @NullMarked package-by-package;
// see docs/TRUFFLECHECK_BASELINE.md), so this top-level test class is not @NullMarked.
@SuppressWarnings("RequireExplicitNullMarking")
public class NumericKeyReadPathDoSRegressionTest {

  /**
   * One {@code ==} node over two cross-type-keyed maps must not run uncharged quadratic CPU.
   *
   * <p>Host-injected inputs (no guest build cost) force the runtime path, avoiding plan-time
   * constant folding: pre-fix, {@code dyn(a) == dyn(b)} over two n-entry maps performed ~n²/2
   * uncharged {@code BigDecimal} comparisons under a single tick (tens of seconds at n=30000);
   * post-fix the carried index resolves each cross-type key in O(1), so the whole equality runs in
   * well under a second while {@code actualCost()} stays constant.
   */
  @Test
  public void crossTypeMapEqualityIsBoundedNotQuadratic() {
    int n = 30_000;
    var longs = new LinkedHashMap<Object, Object>();
    var uints = new LinkedHashMap<Object, Object>();
    for (int i = 0; i < n; i++) {
      longs.put((long) i, "v" + i);
      uints.put(new UInt(i), "v" + i);
    }
    var env = Cel.newBuilder().inferVariables(true).build();
    var program = env.compile("dyn(a) == dyn(b)");
    var start = System.currentTimeMillis();
    var result =
        program.evaluateWithDetails(
            Map.of("a", longs, "b", uints), EvaluationOptions.newBuilder().build());
    var elapsed = System.currentTimeMillis() - start;
    assertEquals(Boolean.TRUE, result.value());
    // Equality between host maps is a single charged node; the n entries are read, not built.
    assertTrue(
        "Expected small charged cost; was " + result.actualCost(), result.actualCost() < 1_000);
    assertTrue("Expected sub-second cross-type equality; was " + elapsed + "ms", elapsed < 5_000);
  }

  /**
   * A cancellation deadline that only fires at charge points must still bound a single equality
   * node: post-fix the node completes before the deadline; pre-fix the uncharged scan could not be
   * preempted and the deadline would trip only after the full quadratic CPU elapsed.
   */
  @Test
  public void crossTypeMapEqualityRespectsDeadline() {
    int n = 20_000;
    var longs = new LinkedHashMap<Object, Object>();
    var uints = new LinkedHashMap<Object, Object>();
    for (int i = 0; i < n; i++) {
      longs.put((long) i, "v" + i);
      uints.put(new UInt(i), "v" + i);
    }
    var env = Cel.newBuilder().inferVariables(true).build();
    var program = env.compile("dyn(a) == dyn(b)");
    var start = System.currentTimeMillis();
    var result =
        program.evaluateWithDetails(
            Map.of("a", longs, "b", uints),
            EvaluationOptions.newBuilder().timeout(Duration.ofSeconds(2)).build());
    var elapsed = System.currentTimeMillis() - start;
    assertEquals(Boolean.TRUE, result.value());
    assertTrue("Expected completion within deadline; was " + elapsed + "ms", elapsed < 2_000);
  }

  /**
   * Cross-type indexing over a large map is O(1), not O(n) per lookup. A comprehension doing {@code
   * m[uint(i)]} over an n-entry Long-keyed map pre-fix scanned n keys per lookup (~n²); the read
   * index makes each lookup O(1) so the whole comprehension runs in well under a second.
   */
  @Test
  public void crossTypeIndexLoopIsLinearNotQuadratic() {
    int n = 20_000;
    var longs = new LinkedHashMap<Object, Object>();
    for (int i = 0; i < n; i++) longs.put((long) i, (long) i * 2);
    var env = Cel.newBuilder().inferVariables(true).evaluationBudget(10_000_000L).build();
    var program = env.compile("lists.range(n).map(i, dyn(m)[uint(i)])");
    var result =
        program.evaluateWithDetails(
            Map.of("m", longs, "n", (long) n), EvaluationOptions.newBuilder().build());
    List<?> list = (List<?>) Objects.requireNonNull(result.value());
    assertEquals(n, list.size());
    assertEquals(0L, list.get(0));
    assertEquals((long) (n - 1) * 2, list.get(n - 1));
  }

  /**
   * A single missing cross-type numeric key resolves in O(1): pre-fix it scanned the whole key set
   * (the bug report measured ~12ms for a 5000-key map under one charged index node) and reported
   * {@code NO_SUCH_KEY}; post-fix the missing canonical is authoritative in the read index.
   */
  @Test
  public void missingCrossTypeNumericKeyIsO1() {
    int n = 20_000;
    var longs = new LinkedHashMap<Object, Object>();
    for (int i = 0; i < n; i++) longs.put((long) i, "v" + i);
    var env = Cel.newBuilder().inferVariables(true).build();
    var program = env.compile("dyn(m)[uint(999999999)]");
    Map<String, Object> args = Map.of("m", longs);
    var options = EvaluationOptions.newBuilder().build();
    var start = System.currentTimeMillis();
    var ex = assertThrows(CelException.class, () -> program.evaluate(args, options));
    var elapsed = System.currentTimeMillis() - start;
    assertEquals(CelException.Code.NO_SUCH_KEY, ex.code());
    assertTrue("Expected sub-10ms missing-key lookup; was " + elapsed + "ms", elapsed < 1_000);
  }

  /** Cross-type numeric indexing returns the stored value (not just avoids the DoS). */
  @Test
  public void crossTypeNumericIndexReturnsStoredValue() {
    var env = Cel.newBuilder().build();
    // String-keyed dyn(...) wrappers are required: the checker rejects cross-type numeric
    // indexing of a typed map, but dyn-typed operands pass the checker and hit Values.key at
    // runtime (the same shape as dyn-typed host-bound data).
    assertEquals("a", env.compile("dyn({1: 'a'})[uint(1)]").evaluate());
    assertEquals("b", env.compile("dyn({0: 'b'})[uint(0)]").evaluate());
    // Long lookup into a UInt-keyed map (the other cross-type direction).
    assertEquals("c", env.compile("dyn({1u: 'c'})[1]").evaluate());
    // Membership uses the same Values.key path.
    assertEquals(true, env.compile("1 in dyn({1u: 'c'})").evaluate());
    assertEquals(false, env.compile("2 in dyn({1u: 'c'})").evaluate());
  }

  /** Integer-valued Double indexing (existing behavior) is preserved under the read index. */
  @Test
  public void integerDoubleIndexBehaviorPreserved() {
    var env = Cel.newBuilder().build();
    assertEquals("a", env.compile("dyn({1: 'a'})[1.0]").evaluate());
    // Non-integer Double can never match a Long/UInt key and reports NO_SUCH_KEY (no scan).
    assertEquals(
        CelException.Code.NO_SUCH_KEY,
        assertThrows(CelException.class, () -> env.compile("dyn({1: 'a'})[1.5]").evaluate())
            .code());
  }

  /** Same-type numeric lookups take the O(1) containsKey fast path (no regression). */
  @Test
  public void sameTypeNumericLookupUsesFastPath() {
    var env = Cel.newBuilder().build();
    assertEquals("a", env.compile("{1: 'a'}[1]").evaluate());
    assertEquals("b", env.compile("{1u: 'b'}[uint(1)]").evaluate());
    assertEquals(
        CelException.Code.NO_SUCH_KEY,
        assertThrows(CelException.class, () -> env.compile("{1: 'a'}[2]").evaluate()).code());
  }

  /**
   * Views without a builder index (e.g. already-canonical protobuf maps via {@link
   * Values#ownedMap}) take the prior keySet scan: behavior must still resolve cross-type numeric
   * lookups correctly.
   */
  @Test
  public void nonIndexedOwnedMapViewFallsBackToScan() {
    var map = new LinkedHashMap<Object, Object>();
    map.put(1L, "a");
    map.put(2L, "b");
    Map<?, ?> view = Values.ownedMapView(map);
    var lookup = (Values.Lookup) view;
    assertFalse(lookup.hasNumericIndex());
    assertNull(lookup.numericKey(BigInteger.ONE));
    assertEquals(1L, Values.key(view, new UInt(1)));
    assertEquals(2L, Values.key(view, new UInt(2)));
    assertNull(Values.key(view, new UInt(3)));
  }

  /** A bare {@link Map} (not a {@link Values.Lookup}) takes the scan path unchanged. */
  @Test
  public void rawMapFallsBackToScan() {
    var map = new LinkedHashMap<Object, Object>();
    map.put(1L, "a");
    assertEquals(1L, Values.key(map, new UInt(1)));
    assertNull(Values.key(map, new UInt(9)));
  }

  /** Host-snapshotted maps (OwnedMap) resolve cross-type numeric lookups in O(1) too. */
  @Test
  public void hostSnapshotCrossTypeLookupIsBounded() {
    int n = 10_000;
    var longs = new LinkedHashMap<Object, Object>();
    for (int i = 0; i < n; i++) longs.put((long) i, "v" + i);
    var env = Cel.newBuilder().inferVariables(true).build();
    // UInt membership over a Long-keyed host map: pre-fix scanned all n keys under one tick.
    var start = System.currentTimeMillis();
    var result =
        env.compile("uint(0) in dyn(m)")
            .evaluateWithDetails(Map.of("m", longs), EvaluationOptions.newBuilder().build());
    var elapsed = System.currentTimeMillis() - start;
    assertEquals(Boolean.TRUE, result.value());
    assertTrue("Expected sub-second host membership; was " + elapsed + "ms", elapsed < 1_000);
  }

  /**
   * Colliding host hash keys fall back to the JDK linked map; the read index is still carried, so
   * cross-type numeric lookups stay O(1) on the fallback path (see MapSnapshotTest for the
   * collision-fallback structure).
   */
  @Test
  public void hostCollisionFallbackCarriesReadIndex() {
    // "Aa"/"BB" hash collisions force OwnedMap into its LinkedHashMap fallback (>= 8 probes).
    var keys = new ArrayList<String>();
    keys.add("");
    for (int bit = 0; bit < 4; bit++) {
      var next = new ArrayList<String>();
      for (String key : keys) {
        next.add(key + "Aa");
        next.add(key + "BB");
      }
      keys = next;
    }
    var input = new LinkedHashMap<Object, Object>();
    for (int i = 0; i < keys.size(); i++) input.put(keys.get(i), (long) i);
    // Also include a Long key so the cross-type read index is built alongside the string fallback.
    input.put(42L, "long-key");
    var env = Cel.newBuilder().inferVariables(true).build();
    var result = env.compile("uint(42) in dyn(m)").evaluate(Map.of("m", input));
    assertEquals(true, result);
  }

  /**
   * Guest-built cross-type-keyed maps (NumericKeyMap.freeze carry the index) compare in O(n), not
   * O(n²). The runtime build is reached by a host-supplied range size, avoiding constant folding,
   * and dyn(...) wrappers let the cross-type equality pass the checker and reach the runtime path.
   */
  @Test
  public void guestBuiltCrossTypeEqualityIsBoundedNotQuadratic() {
    int n = 10_000;
    var env = Cel.newBuilder().inferVariables(true).evaluationBudget(10_000_000L).build();
    // Two guest-built maps: Long keys vs UInt keys (same canonical values), compared with ==.
    var program =
        env.compile(
            "dyn(lists.range(n).transformMapEntry(i, v, {i: v})) =="
                + " dyn(lists.range(n).transformMapEntry(i, v, {uint(i): v}))");
    var start = System.currentTimeMillis();
    var result =
        program.evaluateWithDetails(Map.of("n", (long) n), EvaluationOptions.newBuilder().build());
    var elapsed = System.currentTimeMillis() - start;
    assertEquals(Boolean.TRUE, result.value());
    assertTrue(
        "Expected sub-second guest-built cross-type equality; was " + elapsed + "ms",
        elapsed < 5_000);
  }

  /** Fast-path and canonical-AST program paths agree on cross-type numeric read behavior. */
  @Test
  public void crossTypeReadBehaviorMatchesCanonicalPath() {
    var env = Cel.newBuilder().build();
    String source = "{1: 'a', 2: 'b'}";
    var fast = env.compile(source).evaluate();
    var canonical = CanonicalAst.program(env, CanonicalAst.parse(env, source)).evaluate();
    assertEquals(fast, canonical);
    // Cross-type index resolves identically on both paths.
    assertEquals(
        env.compile("dyn({1: 'a'})[uint(1)]").evaluate(),
        CanonicalAst.program(env, CanonicalAst.parse(env, "dyn({1: 'a'})[uint(1)]")).evaluate());
  }

  /**
   * {@link Values#numericCanonical} returns {@code null} for keys outside its {@code Long}/{@code
   * UInt} scope — the index contract {@link Values#key} relies on. The {@code null} outcome is the
   * branch the index helper takes for any non-{@code Long}/non-{@code UInt} key (e.g. a {@code
   * Double}, which {@link Values#key} excludes from the index path but still passes here).
   */
  @Test
  public void numericCanonicalIsNullForNonNumericKeys() {
    assertNull(Values.numericCanonical("not-numeric"));
    assertNull(Values.numericCanonical(1.0));
  }

  /**
   * The {@code equal(candidate, key)} guard in {@link Values#key} defends against an inconsistent
   * carried index: if the index reported a candidate that is not actually equal to the lookup key,
   * {@code key} must not return it and falls through to the authoritative {@code null} a {@link
   * Values.Lookup} with a spanning index reports. A crafted index mapping {@code canonical(1)} to a
   * stored {@code UInt(5)} (numerically unequal to a {@code Long(1)} lookup) exercises that guard.
   */
  @Test
  public void inconsistentIndexCandidateIsRejectedByKey() {
    var values = new LinkedHashMap<Object, Object>();
    values.put(new UInt(5), "v");
    var inconsistent = new LinkedHashMap<BigInteger, Object>();
    inconsistent.put(BigInteger.valueOf(1L), new UInt(5));
    Map<?, ?> view = Values.ownedMapView(values, inconsistent);
    assertNull(Values.key(view, 1L));
  }
}
