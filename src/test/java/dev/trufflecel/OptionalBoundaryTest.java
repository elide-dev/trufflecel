package dev.trufflecel;

import static org.junit.Assert.*;

import java.util.*;
import org.junit.Test;

/**
 * Boundary conversion of {@link OptionalValue} payloads at every host-facing exit: {@link
 * Program#evaluate}, {@link EvaluationResult#value()}, trace-event values, and the symmetric
 * re-ingestion of a converted optional via {@code Values.in}. Internal sentinels ({@link CelNull},
 * {@link Bytes}, owned containers) must not survive inside an optional payload when the result
 * crosses the host boundary, mirroring the conversion already applied at the top level and inside
 * plain lists and maps.
 */
public class OptionalBoundaryTest {

  // ---- Outbound: CelNull payload ----

  @Test
  public void presentOptionalOfNullExposesJavaNullNotCelNull() {
    Object result = Cel.compile("optional.of(null)").evaluate();
    assertNotNull(result);
    assertTrue(result instanceof OptionalValue);
    var optional = (OptionalValue) result;
    assertTrue(optional.present());
    assertNull("CelNull must convert to Java null inside an optional", optional.value());
    assertNotEquals(CelNull.INSTANCE, optional.value());
  }

  @Test
  public void evaluationResultValueConvertsOptionalPayload() {
    var result =
        Cel.compile("optional.of(null)")
            .evaluateWithDetails(Map.of(), EvaluationOptions.newBuilder().build());
    assertNull(result.error());
    Object value = result.value();
    assertNotNull(value);
    assertTrue(value instanceof OptionalValue);
    assertNull(((OptionalValue) value).value());
  }

  // ---- Outbound: bytes payload ----

  @Test
  public void presentOptionalOfBytesExposesByteArrayNotBytesObject() {
    Object result = Cel.compile("optional.of(b'abc')").evaluate();
    assertNotNull(result);
    var optional = (OptionalValue) result;
    assertTrue(optional.present());
    Object payload = optional.value();
    assertTrue("expected byte[], got " + payload.getClass(), payload instanceof byte[]);
    assertArrayEquals(new byte[] {97, 98, 99}, (byte[]) payload);
    assertFalse(payload instanceof Bytes);
  }

  // ---- Outbound: list payload containing null ----

  @Test
  public void presentOptionalOfListOfNullExposesPlainListWithJavaNull() {
    Object result = Cel.compile("optional.of([null])").evaluate();
    assertNotNull(result);
    var optional = (OptionalValue) result;
    assertTrue(optional.present());
    Object payload = optional.value();
    assertTrue(payload instanceof List);
    assertFalse("owned package-private list must not leak", payload instanceof Values.Owned);
    List<?> list = (List<?>) payload;
    assertEquals(1, list.size());
    assertNull("CelNull element must convert to Java null", list.get(0));
    assertNotEquals(CelNull.INSTANCE, list.get(0));
  }

  @Test
  public void optionalPayloadListIsUnmodifiable() {
    Object result = Cel.compile("optional.of([1, 2])").evaluate();
    assertNotNull(result);
    @SuppressWarnings("unchecked")
    var payload = (List<Object>) ((OptionalValue) result).value();
    assertThrows(UnsupportedOperationException.class, () -> payload.add(3L));
  }

  // ---- Outbound: map payload containing null ----

  @Test
  public void presentOptionalOfMapWithNullExposesPlainMapWithJavaNull() {
    Object result = Cel.compile("optional.of({'k': null})").evaluate();
    assertNotNull(result);
    var optional = (OptionalValue) result;
    assertTrue(optional.present());
    Object payload = optional.value();
    assertTrue(payload instanceof Map);
    Map<?, ?> map = (Map<?, ?>) payload;
    assertNull("CelNull value must convert to Java null", map.get("k"));
    assertNotEquals(CelNull.INSTANCE, map.get("k"));
  }

  @Test
  public void optionalPayloadMapIsUnmodifiable() {
    Object result = Cel.compile("optional.of({'k': 1})").evaluate();
    assertNotNull(result);
    @SuppressWarnings("unchecked")
    var payload = (Map<Object, Object>) ((OptionalValue) result).value();
    assertThrows(UnsupportedOperationException.class, () -> payload.put("x", 2L));
  }

  // ---- Outbound: scalar and absent optionals ----

  @Test
  public void presentOptionalOfScalarPassesThroughPayload() {
    Object result = Cel.compile("optional.of(42)").evaluate();
    assertNotNull(result);
    var optional = (OptionalValue) result;
    assertTrue(optional.present());
    assertEquals(42L, optional.value());
  }

  @Test
  public void absentOptionalNoneIsPresentFalse() {
    Object result = Cel.compile("optional.none()").evaluate();
    assertNotNull(result);
    var optional = (OptionalValue) result;
    assertFalse(optional.present());
  }

  @Test
  public void presentOptionalOfStringPassesThroughPayload() {
    Object result = Cel.compile("optional.of('hello')").evaluate();
    assertNotNull(result);
    var optional = (OptionalValue) result;
    assertEquals("hello", optional.value());
  }

  // ---- Outbound: nested optional ----

  @Test
  public void nestedOptionalOfNullConvertsBothLevels() {
    Object result = Cel.compile("optional.of(optional.of(null))").evaluate();
    assertNotNull(result);
    var outer = (OptionalValue) result;
    assertTrue(outer.present());
    assertTrue(outer.value() instanceof OptionalValue);
    var inner = (OptionalValue) outer.value();
    assertTrue(inner.present());
    assertNull(inner.value());
    assertNotEquals(CelNull.INSTANCE, inner.value());
  }

  @Test
  public void nestedOptionalOfBytesConvertsInnerPayload() {
    Object result = Cel.compile("optional.of(optional.of(b'xy'))").evaluate();
    assertNotNull(result);
    var outer = (OptionalValue) result;
    var inner = (OptionalValue) outer.value();
    assertTrue(inner.value() instanceof byte[]);
    assertArrayEquals(new byte[] {120, 121}, (byte[]) inner.value());
  }

  // ---- Outbound: optionals nested in lists and maps ----

  @Test
  public void listOfOptionalsConvertsEachElementPayload() {
    Object result = Cel.compile("[optional.of(null), optional.of(1)]").evaluate();
    assertNotNull(result);
    assertTrue(result instanceof List);
    var list = (List<?>) result;
    var first = (OptionalValue) list.get(0);
    assertNull(first.value());
    var second = (OptionalValue) list.get(1);
    assertEquals(1L, second.value());
  }

  @Test
  public void mapOfOptionalConvertsValuePayload() {
    Object result = Cel.compile("{'k': optional.of(null)}").evaluate();
    assertNotNull(result);
    assertTrue(result instanceof Map);
    var map = (Map<?, ?>) result;
    var value = (OptionalValue) map.get("k");
    assertNotNull(value);
    assertNull(value.value());
  }

  // ---- Round-trip: rebound converted optionals re-canonicalize ----

  @Test
  public void roundTripOptionOfNullComparesEqualAfterRebind() {
    Object result = Cel.compile("optional.of(null)").evaluate();
    assertEquals(true, Cel.compile("x == optional.of(null)").evaluate(Map.of("x", result)));
  }

  @Test
  public void roundTripOptionOfBytesComparesEqualAfterRebind() {
    Object result = Cel.compile("optional.of(b'abc')").evaluate();
    assertEquals(true, Cel.compile("x == optional.of(b'abc')").evaluate(Map.of("x", result)));
  }

  @Test
  public void roundTripOptionOfListWithNullComparesEqualAfterRebind() {
    Object result = Cel.compile("optional.of([null])").evaluate();
    assertEquals(true, Cel.compile("x == optional.of([null])").evaluate(Map.of("x", result)));
  }

  @Test
  public void roundTripOptionOfMapWithNullComparesEqualAfterRebind() {
    Object result = Cel.compile("optional.of({'k': null})").evaluate();
    assertEquals(true, Cel.compile("x == optional.of({'k': null})").evaluate(Map.of("x", result)));
  }

  @Test
  public void roundTripNestedOptionalComparesEqualAfterRebind() {
    Object result = Cel.compile("optional.of(optional.of(null))").evaluate();
    assertEquals(
        true, Cel.compile("x == optional.of(optional.of(null))").evaluate(Map.of("x", result)));
  }

  @Test
  public void roundTripBorrowedBindingsDoesNotNpeOnComparison() {
    // The bug report warns that a bare Java null payload would NPE in Values.equal when rebound.
    // Values.in must re-canonicalize null -> CelNull so equality never dereferences null.
    Object result = Cel.compile("optional.of(null)").evaluate();
    // Borrowed bindings path (lazy Values.in per binding).
    assertEquals(true, Cel.compile("x == optional.of(null)").evaluate(Map.of("x", result)));
    assertEquals(true, Cel.compile("x.hasValue()").evaluate(Map.of("x", result)));
  }

  @Test
  public void roundTripActivationSnapshotReCanonicalizesPayload() {
    Object result = Cel.compile("optional.of(null)").evaluate();
    assertNotNull(result);
    assertNull(((OptionalValue) result).value());
    var activation = Activation.snapshot(Map.of("x", result));
    assertEquals(true, Cel.compile("x == optional.of(null)").evaluate(activation));
    assertEquals(true, Cel.compile("x.hasValue()").evaluate(activation));
  }

  @Test
  public void roundTripValueAccessorOnReboundOptionalProducesNull() {
    Object result = Cel.compile("optional.of(null)").evaluate();
    // After rebind, .value() in CEL should yield CEL null, which out converts to Java null.
    assertNull(Cel.compile("x.value()").evaluate(Map.of("x", result)));
  }

  // ---- Inbound: Values.in re-canonicalizes host-facing optionals ----

  @Test
  public void inCanonicalizesJavaNullPayloadToCelNull() {
    // Simulate a host-facing optional with a Java null payload (as produced by Values.out).
    var hostFacing = new OptionalValue(true, new Values.Surface(null));
    assertNull(hostFacing.value());
    var ingested = (OptionalValue) Values.in(hostFacing);
    assertTrue(ingested.present());
    assertEquals(CelNull.INSTANCE, ingested.value());
  }

  @Test
  public void inCanonicalizesByteArrayPayloadToBytes() {
    var hostFacing = new OptionalValue(true, new Values.Surface(new byte[] {1, 2}));
    Object payload = hostFacing.value();
    assertTrue(payload instanceof byte[]);
    var ingested = (OptionalValue) Values.in(hostFacing);
    assertTrue(ingested.value() instanceof Bytes);
  }

  @Test
  public void inSnapshotsHostListPayloadInOptional() {
    var mutable = new ArrayList<>(List.of(1L));
    var hostFacing = new OptionalValue(true, new Values.Surface(mutable));
    var ingested = (OptionalValue) Values.in(hostFacing);
    assertTrue(ingested.value() instanceof List);
    assertEquals(1L, ((List<?>) ingested.value()).get(0));
    // Mutating the source after ingestion must not affect the snapshot.
    mutable.add(999L);
    assertEquals(1, ((List<?>) ingested.value()).size());
  }

  @Test
  public void inPassesThroughCanonicalOptionalByIdentity() {
    var canonical = OptionalValue.of(1L);
    assertSame(canonical, Values.in(canonical));
  }

  @Test
  public void inPassesThroughAbsentOptional() {
    var absent = OptionalValue.none();
    assertSame(absent, Values.in(absent));
  }

  @Test
  public void inDoesNotRechargeBudgetForCanonicalOptional() {
    // A canonical present optional with a scalar payload must pass through without rebuilding.
    var canonical = OptionalValue.of(CelNull.INSTANCE);
    assertSame(canonical, Values.in(canonical));
    assertEquals(CelNull.INSTANCE, canonical.value());
  }

  // ---- Existing constructor canonicalization is unchanged ----

  @Test
  // NullAway: deliberately passes null to check that the constructor canonicalizes it.
  @SuppressWarnings("NullAway")
  public void constructorStillCanonicalizesNullPayloadToCelNull() {
    assertEquals(CelNull.INSTANCE, OptionalValue.of(null).value());
    assertEquals(CelNull.INSTANCE, new OptionalValue(true, null).value());
  }

  @Test
  public void constructorStillCanonicalizesScalarsAndBytes() {
    assertEquals(1L, new OptionalValue(true, 1).value());
    assertEquals(1.0, new OptionalValue(true, 1.0f).value());
    assertEquals(new Bytes(new byte[] {1}), new OptionalValue(true, new byte[] {1}).value());
  }

  @Test
  public void constructorStillSnapshotsMutableMapPayload() {
    var mutable = new HashMap<String, Object>();
    mutable.put("k", 1L);
    var stored = (Map<?, ?>) OptionalValue.of(mutable).value();
    assertNotSame(mutable, stored);
    assertEquals(1L, stored.get("k"));
    mutable.put("k", 999L);
    assertEquals(1L, stored.get("k"));
  }

  // ---- Trace event values ----

  @Test
  public void traceEventValuesConvertOptionalPayloads() {
    var events = new ArrayList<TraceEvent>();
    Object result = Cel.compile("optional.of(null)").trace(events::add).evaluate();
    assertNotNull(result);
    assertNull(((OptionalValue) result).value());
    boolean foundOptionalEvent = false;
    for (TraceEvent event : events) {
      if (event.value() instanceof OptionalValue o && o.present()) {
        foundOptionalEvent = true;
        assertNotEquals(
            "CelNull must not leak inside a trace-event optional payload",
            CelNull.INSTANCE,
            o.value());
      }
    }
    assertTrue(
        "expected at least one trace event with a present OptionalValue", foundOptionalEvent);
  }

  @Test
  public void traceEventValuesConvertBytesPayloadInOptional() {
    var events = new ArrayList<TraceEvent>();
    Cel.compile("optional.of(b'abc')").trace(events::add).evaluate();
    boolean foundBytesEvent = false;
    for (TraceEvent event : events) {
      if (event.value() instanceof OptionalValue o && o.present()) {
        if (o.value() instanceof byte[]) foundBytesEvent = true;
      }
    }
    assertTrue("expected a trace event with a byte[] optional payload", foundBytesEvent);
  }

  // ---- Top-level null conversion is unaffected (no regression) ----

  @Test
  public void topLevelNullStillConvertsToJavaNull() {
    assertNull(Cel.compile("null").evaluate());
  }

  @Test
  public void topLevelListOfNullStillConvertsElements() {
    Object result = Cel.compile("[null]").evaluate();
    assertNotNull(result);
    var list = (List<?>) result;
    assertNull(list.get(0));
  }

  @Test
  public void topLevelMapWithNullStillConvertsValues() {
    Object result = Cel.compile("{'k': null}").evaluate();
    assertNotNull(result);
    var map = (Map<?, ?>) result;
    assertNull(map.get("k"));
  }
}
