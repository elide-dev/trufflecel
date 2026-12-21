package dev.trufflecel;

import static org.junit.Assert.*;
import java.util.*;
import org.junit.Test;

/** Regression coverage for indexed integer lookups in snapshots with host Double keys. */
// jspecify is not yet a dependency (dev.trufflecel is not @NullMarked package-by-package;
// see docs/TRUFFLECHECK_BASELINE.md), so this top-level test class is not @NullMarked.
@SuppressWarnings("RequireExplicitNullMarking")
public class HostDoubleKeyIndexMissReproTest {

  /** {@code Values.equal(3.0, 3L)} is true via mixed-numeric equality (the premise of the bug). */
  @Test
  public void mixedNumericEqualityTreatsFiniteDoubleAsInteger() {
    assertTrue(Values.equal(3.0d, 3L));
    assertTrue(Values.equal(3.0d, new UInt(3)));
    // At large magnitudes (spacing > 1 beyond 2^53) several Longs collapse onto the same double.
    assertTrue(Values.equal(1e16d, 10_000_000_000_000_000L));
    assertFalse(Values.equal(3.5d, 3L));
  }

  /**
   * The core reproduction: {@code m[3]} resolves a stored {@code Double 3.0} via {@code Long 3}.
   */
  @Test
  public void indexByIntegerResolvesStoredDoubleKey() {
    var m = new LinkedHashMap<Object, Object>();
    m.put(2L, "a");
    m.put(3.0d, "b");
    Object view = Values.in(m);
    assertEquals("b", Values.index(view, 3L));
    assertEquals("b", Values.index(view, new UInt(3)));
  }

  /** {@code Values.key} returns the stored {@code Double} for an integer lookup key. */
  @Test
  public void keyReturnsStoredDoubleForIntegerLookup() {
    var m = new LinkedHashMap<Object, Object>();
    m.put(2L, "a");
    m.put(3.0d, "b");
    Map<?, ?> view = (Map<?, ?>) Values.in(m);
    assertEquals(3.0d, Values.key(view, 3L));
    assertEquals(3.0d, Values.key(view, new UInt(3)));
    assertNull(Values.key(view, 4L));
    // A stored Long key still resolves through the index in O(1).
    assertEquals(2L, Values.key(view, 2L));
  }

  /** A {@code Double} lookup key bypasses the index path and scans (unaffected control case). */
  @Test
  public void doubleLookupKeyStillResolvesViaScan() {
    var m = new LinkedHashMap<Object, Object>();
    m.put(2L, "a");
    m.put(3.0d, "b");
    Map<?, ?> view = (Map<?, ?>) Values.in(m);
    assertEquals(3.0d, Values.key(view, 3.0d));
    assertEquals("b", Values.index(view, 3.0d));
  }

  /** {@code equalDeep} compares a host Double-keyed map to an integer-keyed map as equal. */
  @Test
  public void equalDeepComparesHostDoubleKeyedMapToIntegerKeyedMap() {
    var m = new LinkedHashMap<Object, Object>();
    m.put(2L, "a");
    m.put(3.0d, "b");
    Object view = Values.in(m);
    Object ints = Values.in(Map.of(2L, "a", 3L, "b"));
    // Integer-keyed map first: iteration is over Long keys, lookups hit the host Double map (the
    // buggy direction pre-fix: Values.key(hostDouble, 3L) returned null authoritatively).
    assertEquals(Boolean.TRUE, Values.equalDeep(ints, view));
    // Reverse direction: iteration over the host Double map, lookups hit the integer map.
    assertEquals(Boolean.TRUE, Values.equalDeep(view, ints));
    // Values.equal (non-deep) shares the same Values.key path and must agree.
    assertTrue(Values.equal(view, ints));
  }

  @Test
  public void hostMapWithOnlyDoubleKeysUsesIndex() {
    var m = new LinkedHashMap<Object, Object>();
    m.put(3.0d, "b");
    m.put(1.5d, "c");
    Map<?, ?> view = (Map<?, ?>) Values.in(m);
    assertTrue(((Values.Lookup) view).hasNumericIndex());
    assertTrue(((Values.Lookup) view).mayHoldDoubleKeys());
    assertEquals(3.0d, Values.key(view, 3L));
    assertNull(Values.key(view, new UInt(1)));
    assertEquals("c", Values.index(view, 1.5d));
  }

  @Test
  public void doubleIndexUsesCelRoundingAndSignedZero() {
    var input = new LinkedHashMap<Object, Object>();
    input.put(-0.0, "negative zero");
    input.put(0.0, "positive zero");
    input.put(0x1p53, "rounded");
    input.put(0x1p64, "unsigned");
    var view = (Map<?, ?>) Values.in(input);
    assertEquals("negative zero", Values.index(view, 0L));
    assertEquals("positive zero", Values.index(view, 0.0));
    assertEquals("rounded", Values.index(view, (1L << 53) + 1));
    assertEquals("unsigned", Values.index(view, new UInt(-1L)));
    assertNull(Values.key(view, 5L));
  }

  /** Host {@code Float} keys are normalized to {@code Double} at ingestion and resolve the same. */
  @Test
  public void floatKeyNormalizedToDoubleResolvedByIntegerLookup() {
    var m = new LinkedHashMap<Object, Object>();
    m.put(2L, "a");
    m.put(3.0f, "b");
    Object view = Values.in(m);
    assertEquals("b", Values.index(view, 3L));
    assertEquals(3.0d, Values.key((Map<?, ?>) view, 3L));
  }

  /** A large-magnitude stored {@code Double} cross-equals several distinct {@code Long} keys. */
  @Test
  public void largeMagnitudeDoubleKeyResolvesForCollapsingLongs() {
    var m = new LinkedHashMap<Object, Object>();
    m.put(1e16d, "big");
    Object view = Values.in(m);
    // 1e16 and 1e16+1 collapse to the same double, so the Long key resolves the stored Double.
    assertEquals("big", Values.index(view, 10_000_000_000_000_000L));
    assertEquals("big", Values.index(view, 10_000_000_000_000_001L));
  }

  /** CEL indexing {@code dyn(m)[3]} resolves a stored host {@code Double} key. */
  @Test
  public void celIndexResolvesIntegerAgainstHostDoubleKey() {
    var m = new LinkedHashMap<Object, Object>();
    m.put(2L, "a");
    m.put(3.0d, "b");
    var env = Cel.newBuilder().inferVariables(true).build();
    var program = env.compile("dyn(m)[3]");
    assertEquals("b", program.evaluate(Map.of("m", m)));
  }

  /** CEL membership {@code 3 in dyn(m)} is true for a stored host {@code Double} key. */
  @Test
  public void celMembershipTrueForIntegerAgainstHostDoubleKey() {
    var m = new LinkedHashMap<Object, Object>();
    m.put(2L, "a");
    m.put(3.0d, "b");
    var env = Cel.newBuilder().inferVariables(true).build();
    var present = env.compile("3 in dyn(m)");
    assertEquals(true, present.evaluate(Map.of("m", m)));
    var absent = env.compile("4 in dyn(m)");
    assertEquals(false, absent.evaluate(Map.of("m", m)));
  }

  /** CEL {@code ==} between a host Double-keyed map and an integer-keyed literal is true. */
  @Test
  public void celEqualityTrueBetweenHostDoubleKeyedAndIntegerKeyedMaps() {
    var m = new LinkedHashMap<Object, Object>();
    m.put(2L, "a");
    m.put(3.0d, "b");
    var env = Cel.newBuilder().inferVariables(true).build();
    var args = Map.of("m", m);
    // Integer-keyed literal first: iteration over Long keys, lookups hit the host Double map.
    assertEquals(true, env.compile("dyn({2: 'a', 3: 'b'}) == dyn(m)").evaluate(args));
    // Reverse direction: iteration over the host Double map, lookups hit the integer literal.
    assertEquals(true, env.compile("dyn(m) == dyn({2: 'a', 3: 'b'})").evaluate(args));
  }

  /**
   * Guest-built map literals reject a {@code Double} key at check time (the checker limits map keys
   * to {@code INT}/{@code UINT}/{@code BOOL}/{@code STRING}), so a guest map can never hold one.
   */
  @Test
  public void guestMapLiteralRejectsDoubleKeyAtCheck() {
    var env = Cel.newBuilder().build();
    var rejected = assertThrows(CelException.class, () -> env.compile("{1.5: 'a'}"));
    assertEquals(CelException.Code.TYPE, rejected.code());
    String message = rejected.getMessage();
    assertNotNull(message);
    assertTrue(message.contains("invalid map key type"));
  }

  /**
   * Guest-built maps carry an index and report {@code mayHoldDoubleKeys() == false}; an integer
   * lookup miss stays authoritative (O(1), no scan — read-path DoS protection preserved).
   */
  @Test
  public void guestMapsKeepAuthoritativeMiss() {
    var env = Cel.newBuilder().build();
    var intLookupMiss = env.compile("{1: 'a'}[2]");
    assertEquals(
        CelException.Code.NO_SUCH_KEY,
        assertThrows(CelException.class, intLookupMiss::evaluate).code());
    // A guest-built map (the NumericKeyMap.freeze path CEL uses for literals) carries an index
    // and never holds Double keys, so an index miss is authoritative.
    var builder = HostCollections.numericKeyMap();
    builder.putLiteral(1L, "a");
    builder.putLiteral(2L, "b");
    Map<?, ?> guest = builder.freeze();
    assertTrue(((Values.Lookup) guest).hasNumericIndex());
    assertFalse(((Values.Lookup) guest).mayHoldDoubleKeys());
  }

  /**
   * A host map with only {@code Long}/{@code UInt} keys reports {@code mayHoldDoubleKeys() ==
   * false}; a missing integer lookup is an authoritative O(1) miss (read-path DoS protection
   * preserved), and a present cross-type lookup still resolves in O(1).
   */
  @Test
  public void hostMapWithoutDoubleKeysKeepsAuthoritativeMiss() {
    int n = 20_000;
    var longs = new LinkedHashMap<Object, Object>();
    for (int i = 0; i < n; i++) longs.put((long) i, "v" + i);
    Map<?, ?> view = (Map<?, ?>) Values.in(longs);
    assertTrue(((Values.Lookup) view).hasNumericIndex());
    assertFalse(((Values.Lookup) view).mayHoldDoubleKeys());
    var start = System.currentTimeMillis();
    assertNull(Values.key(view, 999_999L));
    var elapsed = System.currentTimeMillis() - start;
    assertTrue("Expected sub-second authoritative miss; was " + elapsed + "ms", elapsed < 1_000);
    assertEquals(0L, Values.key(view, new UInt(0)));
  }

  /**
   * Non-finite {@code Double} keys (never cross-equal to an integer) do not arm the scan fallback,
   * so {@code mayHoldDoubleKeys()} stays {@code false} and an integer miss stays authoritative
   * while the stored non-finite key remains reachable by its own value.
   */
  @Test
  public void nonFiniteDoubleKeyDoesNotArmScanFallback() {
    var m = new LinkedHashMap<Object, Object>();
    m.put(Double.POSITIVE_INFINITY, "x");
    m.put(1L, "a");
    Map<?, ?> view = (Map<?, ?>) Values.in(m);
    assertFalse(((Values.Lookup) view).mayHoldDoubleKeys());
    assertNull(Values.key(view, 2L));
    assertEquals("a", Values.index(view, 1L));
    assertEquals(Double.POSITIVE_INFINITY, Values.key(view, Double.POSITIVE_INFINITY));
  }

  /**
   * A non-finite {@code Double.NaN} host map key must NOT resolve for a {@code Double.NaN} probe:
   * host {@code Map.containsKey}/{@code Double.equals} are NaN-reflexive, but CEL equality (and the
   * {@link Values#equal} scan in the same method) treats {@code NaN != NaN}. {@code Values.key}
   * routes NaN probes past the host fast path so they fall through to that scan and return {@code
   * null}. Stored {@code +Inf} keeps resolving because {@code Inf == Inf} under CEL.
   */
  @Test
  public void nanHostMapKeyDoesNotMatchNanProbe() {
    var m = new LinkedHashMap<Object, Object>();
    m.put(Double.NaN, "v");
    m.put(1L, "a");
    Map<?, ?> view = (Map<?, ?>) Values.in(m);
    // Like Infinity, NaN is non-finite so it does not arm the scan fallback.
    assertFalse(((Values.Lookup) view).mayHoldDoubleKeys());
    // Unlike Infinity, NaN must not match the stored NaN key under CEL equality.
    assertNull(Values.key(view, Double.NaN));
    assertNull(Values.key(view, Double.valueOf(Double.NaN)));
    // Scalar NaN control: Values.equal/equalDeep already followed IEEE equality for scalars.
    assertFalse(Values.equal(Double.NaN, Double.NaN));
    assertEquals(Boolean.FALSE, Values.equalDeep(Double.NaN, Double.NaN));
    // The non-NaN control: an integer key still resolves through the index.
    assertEquals(1L, Values.key(view, 1L));
    assertEquals("a", Values.index(view, 1L));
  }

  /** {@code Values.index} with a {@code NaN} probe against a NaN-keyed map throws NO_SUCH_KEY. */
  @Test
  public void nanProbeIndexThrowsNoSuchKey() {
    var m = new LinkedHashMap<Object, Object>();
    m.put(Double.NaN, "v");
    Object view = Values.in(m);
    var err = assertThrows(CelException.class, () -> Values.index(view, Double.NaN));
    assertEquals(CelException.Code.NO_SUCH_KEY, err.code());
  }

  /**
   * {@code Values.equal} and {@code Values.equalDeep} treat two NaN-keyed host maps as unequal, in
   * both directions and against themselves, matching the IEEE {@code NaN != NaN} pin in the rest of
   * the project (e.g. {@code {"k": NaN} == {"k": NaN}} is {@code false}).
   */
  @Test
  public void nanKeyedHostMapsCompareUnequal() {
    var a = new LinkedHashMap<Object, Object>();
    a.put(Double.NaN, "v");
    var b = new LinkedHashMap<Object, Object>();
    b.put(Double.NaN, "v");
    Object va = Values.in(a);
    Object vb = Values.in(b);
    assertFalse(Values.equal(va, vb));
    assertFalse(Values.equal(vb, va));
    assertEquals(Boolean.FALSE, Values.equalDeep(va, vb));
    assertEquals(Boolean.FALSE, Values.equalDeep(vb, va));
    // A NaN-keyed host map also compares unequal to itself (NaN key never resolves in the other).
    assertFalse(Values.equal(va, va));
    assertEquals(Boolean.FALSE, Values.equalDeep(va, va));
  }

  /**
   * A {@code NaN} lookup against a map whose indexed keys are finite Doubles must return {@code
   * null} regardless of whether the map carries a stored NaN key, because {@code NaN} is never
   * CEL-equal to any finite Double.
   */
  @Test
  public void nanProbeOnIndexedHostDoubleKeyViewReturnsNull() {
    var indexed = new LinkedHashMap<Object, Object>();
    indexed.put(3.0d, "b");
    indexed.put(1.5d, "c");
    Map<?, ?> indexedView = (Map<?, ?>) Values.in(indexed);
    assertTrue(((Values.Lookup) indexedView).hasNumericIndex());
    assertTrue(((Values.Lookup) indexedView).mayHoldDoubleKeys());
    assertNull(Values.key(indexedView, Double.NaN));
    var indexedErr = assertThrows(CelException.class, () -> Values.index(indexedView, Double.NaN));
    assertEquals(CelException.Code.NO_SUCH_KEY, indexedErr.code());
    // A mixed map (finite Doubles plus a stored NaN key): NaN is unindexed and unreachable.
    var mixed = new LinkedHashMap<Object, Object>();
    mixed.put(3.0d, "b");
    mixed.put(Double.NaN, "n");
    Map<?, ?> mixedView = (Map<?, ?>) Values.in(mixed);
    assertTrue(((Values.Lookup) mixedView).mayHoldDoubleKeys());
    assertNull(Values.key(mixedView, Double.NaN));
    var mixedErr = assertThrows(CelException.class, () -> Values.index(mixedView, Double.NaN));
    assertEquals(CelException.Code.NO_SUCH_KEY, mixedErr.code());
    // The finite Double key still resolves (no regression on the cross-numeric index path).
    assertEquals("b", Values.index(mixedView, 3.0d));
    assertEquals("b", Values.index(mixedView, 3L));
  }

  /** Control: {@code +Inf} continues to resolve via the host fast path after the NaN fix. */
  @Test
  public void infinityHostKeyStillMatchesAfterNanFix() {
    var m = new LinkedHashMap<Object, Object>();
    m.put(Double.POSITIVE_INFINITY, "x");
    m.put(Double.NEGATIVE_INFINITY, "y");
    Map<?, ?> view = (Map<?, ?>) Values.in(m);
    assertFalse(((Values.Lookup) view).mayHoldDoubleKeys());
    assertEquals(Double.POSITIVE_INFINITY, Values.key(view, Double.POSITIVE_INFINITY));
    assertEquals(Double.NEGATIVE_INFINITY, Values.key(view, Double.NEGATIVE_INFINITY));
    assertEquals("x", Values.index(view, Double.POSITIVE_INFINITY));
    assertEquals("y", Values.index(view, Double.NEGATIVE_INFINITY));
    assertEquals(Boolean.TRUE, Values.equalDeep(view, Values.in(m)));
  }

  /** CEL {@code 0.0/0.0 in dyn(m)} and {@code double('NaN') in dyn(m)} are false for a NaN key. */
  @Test
  public void celMembershipFalseForNanProbeAgainstHostNanKey() {
    var m = new LinkedHashMap<Object, Object>();
    m.put(Double.NaN, "v");
    var env = Cel.newBuilder().inferVariables(true).build();
    var args = Map.<String, Object>of("m", m);
    assertEquals(false, env.compile("0.0/0.0 in dyn(m)").evaluate(args));
    assertEquals(false, env.compile("double('NaN') in dyn(m)").evaluate(args));
    // Negative-zero and finite probes still resolve correctly next to a stored NaN key.
    var finite = new LinkedHashMap<Object, Object>();
    finite.put(Double.NaN, "v");
    finite.put(0.0d, "z");
    var finiteArgs = Map.<String, Object>of("m", finite);
    assertEquals(false, env.compile("0.0/0.0 in dyn(m)").evaluate(finiteArgs));
    assertEquals(true, env.compile("0.0 in dyn(m)").evaluate(finiteArgs));
    assertEquals(true, env.compile("-0.0 in dyn(m)").evaluate(finiteArgs));
  }

  /** CEL {@code dyn(m)[0.0/0.0]} on a host map holding a NaN key throws NO_SUCH_KEY. */
  @Test
  public void celIndexThrowsNoSuchKeyForNanProbe() {
    var m = new LinkedHashMap<Object, Object>();
    m.put(Double.NaN, "v");
    var env = Cel.newBuilder().inferVariables(true).build();
    var args = Map.<String, Object>of("m", m);
    var program = env.compile("dyn(m)[0.0/0.0]");
    var err = assertThrows(CelException.class, () -> program.evaluate(args));
    assertEquals(CelException.Code.NO_SUCH_KEY, err.code());
    // double('NaN') probed against the same map also fails to index.
    var doubleNan = env.compile("dyn(m)[double('NaN')]");
    var doubleErr = assertThrows(CelException.class, () -> doubleNan.evaluate(args));
    assertEquals(CelException.Code.NO_SUCH_KEY, doubleErr.code());
  }

  /** CEL {@code dyn(m1) == dyn(m2)} (and reversed, and self) is false for NaN-keyed host maps. */
  @Test
  public void celEqualityFalseBetweenNanKeyedHostMaps() {
    var m1 = new LinkedHashMap<Object, Object>();
    m1.put(Double.NaN, "v");
    var m2 = new LinkedHashMap<Object, Object>();
    m2.put(Double.NaN, "v");
    var env = Cel.newBuilder().inferVariables(true).build();
    var args = Map.<String, Object>of("m1", m1, "m2", m2);
    assertEquals(false, env.compile("dyn(m1) == dyn(m2)").evaluate(args));
    assertEquals(false, env.compile("dyn(m2) == dyn(m1)").evaluate(args));
    // Self-comparison: a NaN-keyed host map is unequal to itself, matching scalar NaN behavior.
    assertEquals(false, env.compile("dyn(m1) == dyn(m1)").evaluate(args));
    // Negation is correspondingly true.
    assertEquals(true, env.compile("dyn(m1) != dyn(m2)").evaluate(args));
  }

  /** Control: CEL {@code ==} between two {@code +Inf}-keyed host maps stays true after the fix. */
  @Test
  public void celEqualityTrueBetweenInfinityKeyedHostMaps() {
    var m1 = new LinkedHashMap<Object, Object>();
    m1.put(Double.POSITIVE_INFINITY, "v");
    var m2 = new LinkedHashMap<Object, Object>();
    m2.put(Double.POSITIVE_INFINITY, "v");
    var env = Cel.newBuilder().inferVariables(true).build();
    var args = Map.<String, Object>of("m1", m1, "m2", m2);
    assertEquals(true, env.compile("dyn(m1) == dyn(m2)").evaluate(args));
    assertEquals(true, env.compile("double('Infinity') in dyn(m1)").evaluate(args));
    assertEquals("v", env.compile("dyn(m1)[double('Infinity')]").evaluate(args));
  }
}
