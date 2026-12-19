package dev.trufflecel;

import static org.junit.Assert.*;
import java.util.*;
import org.junit.Test;

/**
 * Regression test for {@link ObjectType#equal} when a custom adapter does not override it. The
 * default previously delegated to Java {@link Object#equals}, so any adapter relying on the default
 * made CEL {@code ==}/{@code !=}, list {@code in}, {@code distinct} and {@code sets.*} silently use
 * Java equality semantics: {@code NaN == NaN} (reflexive), {@code -0.0 != 0.0} (signed-zero
 * distinct), {@code 1L != 1.0} and {@code UInt(3) != 3} (cross-numeric false), and {@link
 * Map#equals}. It also threw {@link NullPointerException} when the first operand was {@code null},
 * because the guard ({@code a.equals(b)}) dereferenced {@code a} unconditionally.
 *
 * <p>The fix routes the default through {@link Values#equal} (mirroring {@link PojoType#equal}),
 * guarded by {@link ObjectType#accepts}, so an adapter that does not special-case equality inherits
 * the engine's CEL contract for the plain values {@code Values#equal} understands (numbers, lists
 * and maps). Adapters wrapping opaque objects (e.g. {@link ProtobufType.Value}) still need to
 * override {@code equal}; this test pins the default-contract values the fix makes correct.
 */
// jspecify is not yet a dependency (dev.trufflecel is not @NullMarked package-by-package;
// see docs/TRUFFLECHECK_BASELINE.md), so this top-level test class is not @NullMarked.
@SuppressWarnings("RequireExplicitNullMarking")
public class DefaultEqualReproTest {

  /**
   * A custom adapter that accepts every {@link Map} (so it intercepts all map equality in its
   * environment, including map literals) and deliberately does <em>not</em> override {@code equal},
   * exercising the default implementation on {@link ObjectType}.
   */
  private static ObjectType mapAdapter() {
    return new ObjectType() {
      @Override
      public String name() {
        return "MapBox";
      }

      @Override
      public Map<String, CelType> fields() {
        return Map.of();
      }

      @Override
      public Object construct(Map<String, Object> fields) {
        return Map.copyOf(fields);
      }

      @Override
      // NullAway: Map.get is nullable for absent keys; field access is not exercised by these
      // tests.
      @SuppressWarnings("NullAway")
      public Object get(Object value, String field) {
        return ((Map<?, ?>) value).get(field);
      }

      @Override
      public boolean has(Object value, String field) {
        return ((Map<?, ?>) value).containsKey(field);
      }

      @Override
      public boolean accepts(Object value) {
        return value instanceof Map<?, ?>;
      }
    };
  }

  @Test
  public void nanMapIsNotEqualThroughDefaultAdapter() {
    ObjectType adapter = mapAdapter();
    // Plain host maps (the values Values.equal has explicit branches for). NaN vs NaN is false
    // under CEL; the Java-equals default returned true (NaN is reflexive under Double.equals).
    Map<Object, Object> nanA = new LinkedHashMap<>();
    nanA.put("a", Double.NaN);
    Map<Object, Object> nanB = new LinkedHashMap<>();
    nanB.put("a", Double.NaN);
    assertFalse(adapter.equal(nanA, nanB));
    assertFalse(adapter.equal(nanA, nanA));
    // The same default must agree on ingested snapshots (the actual runtime operand shape).
    Object ingestedA = Values.in(nanA);
    Object ingestedB = Values.in(nanB);
    assertFalse(adapter.equal(ingestedA, ingestedB));
    assertFalse(adapter.equal(ingestedA, ingestedA));
    // Host Java equality stays NaN-reflexive: NaN is a CEL rule, not a host one.
    assertTrue(nanA.equals(nanB));
  }

  @Test
  public void signedZeroMapIsEqualThroughDefaultAdapter() {
    ObjectType adapter = mapAdapter();
    // -0.0 == 0.0 under CEL (IEEE); the Java-equals default returned false (Double.equals
    // distinguishes signed zero, so Map.equals reported the maps unequal).
    Map<Object, Object> negZero = new LinkedHashMap<>();
    negZero.put("a", -0.0);
    Map<Object, Object> posZero = new LinkedHashMap<>();
    posZero.put("a", 0.0);
    assertTrue(adapter.equal(negZero, posZero));
    assertTrue(adapter.equal(posZero, negZero));
    Object ingestedNeg = Values.in(negZero);
    Object ingestedPos = Values.in(posZero);
    assertTrue(adapter.equal(ingestedNeg, ingestedPos));
    // Host Java equality keeps signed-zero distinct.
    assertFalse(negZero.equals(posZero));
  }

  @Test
  public void crossNumericMapIsEqualThroughDefaultAdapter() {
    ObjectType adapter = mapAdapter();
    // 1L == 1.0 and UInt(3) == 3 under CEL (mixed-numeric equality); the Java-equals default
    // returned false (Long.equals/UInt.equals reject the other class, so Map.equals was false).
    Map<Object, Object> intValued = new LinkedHashMap<>();
    intValued.put("a", 1L);
    Map<Object, Object> doubleValued = new LinkedHashMap<>();
    doubleValued.put("a", 1.0);
    assertTrue(adapter.equal(intValued, doubleValued));
    Map<Object, Object> uintValued = new LinkedHashMap<>();
    uintValued.put("a", new UInt(3));
    Map<Object, Object> intThree = new LinkedHashMap<>();
    intThree.put("a", 3L);
    assertTrue(adapter.equal(uintValued, intThree));
    // Finite, exactly-typed maps still compare equal.
    Map<Object, Object> finiteA = new LinkedHashMap<>();
    finiteA.put("a", 1.0);
    Map<Object, Object> finiteB = new LinkedHashMap<>();
    finiteB.put("a", 1.0);
    assertTrue(adapter.equal(finiteA, finiteB));
    // A genuinely different value is still unequal.
    Map<Object, Object> other = new LinkedHashMap<>();
    other.put("a", 2.0);
    assertFalse(adapter.equal(finiteA, other));
  }

  @Test
  // NullAway: deliberately passes null to check that the default does not dereference a null
  // operand.
  @SuppressWarnings("NullAway")
  public void defaultEqualDoesNotNpeOnNullFirstOperand() {
    ObjectType adapter = mapAdapter();
    // Before the fix the default was `a.equals(b)`, which NPE'd on a null first operand even when
    // the adapter's accepts rejects null. The accepts-guard in the fixed default returns false.
    Object value = Values.in(Map.of("a", 1L));
    assertFalse(adapter.equal(null, value));
    assertFalse(adapter.equal(null, null));
  }

  @Test
  public void defaultEqualRejectsOperandsTheAdapterDoesNotAccept() {
    ObjectType adapter = mapAdapter();
    Object mapValue = Values.in(Map.of("a", 1L));
    // accepts("not a map") is false, so the default returns false instead of falling through to
    // Java equals across unrelated runtime types.
    assertFalse(adapter.equal(mapValue, "not a map"));
    assertFalse(adapter.equal("not a map", mapValue));
  }

  private static Environment adapterEnvironment() {
    return Cel.newBuilder()
        .objectType(mapAdapter())
        .variable("n1", CelType.DOUBLE)
        .variable("n2", CelType.DOUBLE)
        .variable("neg", CelType.DOUBLE)
        .variable("pos", CelType.DOUBLE)
        .variable("ints", CelType.map(CelType.STRING, CelType.INT))
        .build();
  }

  @Test
  public void celEqualityUsesCelSemanticsThroughDefaultAdapter() {
    Environment env = adapterEnvironment();
    // NaN != NaN (CEL), where the Java-equals default returned true.
    assertFalse(
        env.compile("{\"a\": n1} == {\"a\": n2}").test(Map.of("n1", Double.NaN, "n2", Double.NaN)));
    assertTrue(
        env.compile("{\"a\": n1} != {\"a\": n2}").test(Map.of("n1", Double.NaN, "n2", Double.NaN)));
    // -0.0 == 0.0 (CEL), where the Java-equals default returned false.
    assertTrue(env.compile("{\"a\": neg} == {\"a\": pos}").test(Map.of("neg", -0.0, "pos", 0.0)));
    // Cross-numeric map equality (1L == 1.0), where the Java-equals default returned false. The
    // double-valued literal is wrapped in dyn() so the checker accepts map<string,int> == dyn.
    assertTrue(env.compile("ints == dyn({\"a\": 1.0})").test(Map.of("ints", Map.of("a", 1L))));
    // Finite, same-typed maps still compare equal.
    assertTrue(env.compile("{\"a\": n1} == {\"a\": n2}").test(Map.of("n1", 1.0, "n2", 1.0)));
  }

  @Test
  public void celListMembershipUsesCelSemanticsThroughDefaultAdapter() {
    Environment env = adapterEnvironment();
    // NaN-bearing map is not in a list of itself (NaN != NaN).
    assertFalse(
        env.compile("{\"a\": n1} in [{\"a\": n2}]")
            .test(Map.of("n1", Double.NaN, "n2", Double.NaN)));
    // Cross-numeric map is found via membership (1L map in [1.0 map]).
    assertTrue(env.compile("ints in [dyn({\"a\": 1.0})]").test(Map.of("ints", Map.of("a", 1L))));
    // Finite maps are found via membership.
    assertTrue(env.compile("{\"a\": n1} in [{\"a\": n2}]").test(Map.of("n1", 1.0, "n2", 1.0)));
  }

  @Test
  public void distinctRespectsCelSemanticsThroughDefaultAdapter() {
    Environment env = adapterEnvironment();
    // distinct must not collapse NaN-bearing maps (a != b under CEL).
    assertEquals(
        2L,
        env.compile("[{\"a\": n1}, {\"a\": n2}].distinct().size()")
            .evaluate(Map.of("n1", Double.NaN, "n2", Double.NaN)));
    // distinct removes genuine duplicates (equal finite maps).
    assertEquals(
        1L,
        env.compile("[{\"a\": n1}, {\"a\": n2}].distinct().size()")
            .evaluate(Map.of("n1", 1.0, "n2", 1.0)));
  }

  @Test
  public void setsOperatorsUseCelSemanticsThroughDefaultAdapter() {
    Environment env = adapterEnvironment();
    var nan = Map.<String, Object>of("n1", Double.NaN, "n2", Double.NaN);
    var finite = Map.<String, Object>of("n1", 1.0, "n2", 1.0);
    // NaN maps are not equivalent and do not intersect under CEL.
    assertFalse(env.compile("sets.equivalent([{\"a\": n1}], [{\"a\": n2}])").test(nan));
    assertFalse(env.compile("sets.intersects([{\"a\": n1}], [{\"a\": n2}])").test(nan));
    // Finite maps are equivalent and do intersect.
    assertTrue(env.compile("sets.equivalent([{\"a\": n1}], [{\"a\": n2}])").test(finite));
    assertTrue(env.compile("sets.intersects([{\"a\": n1}], [{\"a\": n2}])").test(finite));
    // sets.contains agrees: a NaN map is not contained in a list of NaN maps.
    assertFalse(env.compile("sets.contains([{\"a\": n1}], [{\"a\": n2}])").test(nan));
    assertTrue(env.compile("sets.contains([{\"a\": n1}], [{\"a\": n2}])").test(finite));
  }

  @Test
  public void adapterEnvironmentAgreesWithControlEnvironmentNoDivergence() {
    // The core regression guarantee: a default-equal adapter no longer diverges from the
    // engine's adapter-free CEL semantics. Before the fix, the adapter env returned Java-equals
    // results (true for NaN, false for signed zero) while the control env stayed CEL-correct.
    Environment adapterEnv = adapterEnvironment();
    Environment controlEnv =
        Cel.newBuilder()
            .variable("n1", CelType.DOUBLE)
            .variable("n2", CelType.DOUBLE)
            .variable("neg", CelType.DOUBLE)
            .variable("pos", CelType.DOUBLE)
            .variable("ints", CelType.map(CelType.STRING, CelType.INT))
            .build();
    var nan = Map.<String, Object>of("n1", Double.NaN, "n2", Double.NaN);
    var signedZero = Map.<String, Object>of("neg", -0.0, "pos", 0.0);
    var crossNumeric = Map.<String, Object>of("ints", Map.of("a", 1L));
    assertEquals(
        controlEnv.compile("{\"a\": n1} == {\"a\": n2}").test(nan),
        adapterEnv.compile("{\"a\": n1} == {\"a\": n2}").test(nan));
    assertFalse(adapterEnv.compile("{\"a\": n1} == {\"a\": n2}").test(nan));
    assertEquals(
        controlEnv.compile("{\"a\": neg} == {\"a\": pos}").test(signedZero),
        adapterEnv.compile("{\"a\": neg} == {\"a\": pos}").test(signedZero));
    assertTrue(adapterEnv.compile("{\"a\": neg} == {\"a\": pos}").test(signedZero));
    assertEquals(
        controlEnv.compile("ints == dyn({\"a\": 1.0})").test(crossNumeric),
        adapterEnv.compile("ints == dyn({\"a\": 1.0})").test(crossNumeric));
    assertTrue(adapterEnv.compile("ints == dyn({\"a\": 1.0})").test(crossNumeric));
  }
}
