package dev.trufflecel;

import static org.junit.Assert.*;
import java.util.*;
import org.junit.Test;

/**
 * Regression tests for host-bound maps that store finite {@code Double} keys: the {@code
 * Long}/{@code UInt} numeric index carried by {@link Values.OwnedMapView} does not cover them, so
 * an integer-keyed lookup ({@code m[3]}, {@code 3 in m}, {@code ==}) must fall back to the keySet
 * scan and resolve the stored {@code Double} via mixed-numeric equality (e.g. {@code
 * Values.equal(3.0, 3L)} is true).
 *
 * <p>Guest-built maps validate keys via {@link Values#validKey} (which rejects {@code Double}) and
 * report {@link Values.Lookup#mayHoldDoubleKeys()} {@code == false}, preserving O(1)
 * authoritative-miss DoS protection; only the {@link Values#in} host-ingestion path stores finite
 * {@code Double}s verbatim (and normalizes {@code Float} to {@code Double}), so it reports {@code
 * mayHoldDoubleKeys() == true} and a stored {@code Double} key becomes reachable from an integer
 * lookup again — the pre-{@code 7acd48e} semantics restored by this change.
 */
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

  /**
   * A host map keyed only by finite {@code Double}s (no {@code Long}/{@code UInt}) carries no
   * numeric index but reports {@code mayHoldDoubleKeys() == true}; lookups still resolve via scan.
   */
  @Test
  public void hostMapWithOnlyDoubleKeysResolvesViaScan() {
    var m = new LinkedHashMap<Object, Object>();
    m.put(3.0d, "b");
    m.put(1.5d, "c");
    Map<?, ?> view = (Map<?, ?>) Values.in(m);
    assertFalse(((Values.Lookup) view).hasNumericIndex());
    assertTrue(((Values.Lookup) view).mayHoldDoubleKeys());
    assertEquals(3.0d, Values.key(view, 3L));
    // 1.5 is not cross-equal to any integer, so the scan finds no match (and stays null).
    assertNull(Values.key(view, new UInt(1)));
    assertEquals("c", Values.index(view, 1.5d));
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
}
