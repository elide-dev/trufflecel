package dev.trufflecel;

import static java.util.Objects.requireNonNull;
import static org.junit.Assert.*;

import java.time.Duration;
import java.time.Instant;
import java.util.*;
import org.junit.Test;

/**
 * Direct record construction must normalize payloads the same way the {@code of}/{@code none}
 * factories do, so that host-built optionals are canonical at every binding entry point.
 */
public class OptionalValueTest {
  @Test
  public void directPresentConstructionNormalizesScalarPayloads() {
    assertEquals(Long.class, new OptionalValue(true, 1).value().getClass());
    assertEquals(1L, new OptionalValue(true, 1).value());
    assertEquals(1L, new OptionalValue(true, (byte) 1).value());
    assertEquals(1L, new OptionalValue(true, (short) 1).value());
    assertEquals(1L, new OptionalValue(true, Integer.valueOf(1)).value());
    assertEquals(Double.class, new OptionalValue(true, 1.0f).value().getClass());
    assertEquals(1.0, new OptionalValue(true, 1.0f).value());
    assertEquals(new Bytes(new byte[] {1}), new OptionalValue(true, new byte[] {1}).value());
  }

  @Test
  @SuppressWarnings("NullAway") // Exercise normalization of Java null supplied by legacy callers.
  public void directAbsentConstructionNormalizesToCelNull() {
    assertEquals(CelNull.INSTANCE, new OptionalValue(false, null).value());
    assertEquals(CelNull.INSTANCE, new OptionalValue(false, "anything").value());
    assertEquals(OptionalValue.none(), new OptionalValue(false, null));
    assertEquals(OptionalValue.none(), new OptionalValue(false, "anything"));
  }

  @Test
  @SuppressWarnings("NullAway") // Exercise normalization of Java null supplied by legacy callers.
  public void directPresentConstructionWithNullPayloadStoresCelNull() {
    assertEquals(CelNull.INSTANCE, Values.in(null));
    assertEquals(CelNull.INSTANCE, OptionalValue.of(null).value());
    assertEquals(CelNull.INSTANCE, new OptionalValue(true, null).value());
  }

  @Test
  @SuppressWarnings("NullAway") // Exercise normalization of Java null supplied by legacy callers.
  public void recordEqualityAgreesAcrossConstructionPaths() {
    assertEquals(OptionalValue.of(1L), new OptionalValue(true, 1));
    assertEquals(OptionalValue.of(1L), new OptionalValue(true, Integer.valueOf(1)));
    assertEquals(OptionalValue.of(1.0), new OptionalValue(true, 1.0f));
    assertEquals(OptionalValue.none(), new OptionalValue(false, null));
    assertEquals(
        OptionalValue.of(new Bytes(new byte[] {1})), new OptionalValue(true, new byte[] {1}));
  }

  @Test
  public void celEqualityIsConsistentAcrossConstructionPaths() {
    var factory = OptionalValue.of(1L);
    var raw = new OptionalValue(true, 1);
    assertEquals(true, Cel.compile("o == optional.of(1)").evaluate(Map.of("o", factory)));
    assertEquals(true, Cel.compile("o == optional.of(1)").evaluate(Map.of("o", raw)));
    assertEquals(
        true, Cel.compile("o == optional.of(1)").test(Activation.snapshot(Map.of("o", raw))));
    // Values.equal's boolean OptionalValue branch: present/absent and value-wise recursion.
    assertTrue(Values.equal(OptionalValue.of(1L), OptionalValue.of(1L)));
    assertFalse(Values.equal(OptionalValue.of(1L), OptionalValue.of(2L)));
    assertFalse(Values.equal(OptionalValue.of(1L), OptionalValue.none()));
    assertFalse(Values.equal(OptionalValue.none(), OptionalValue.of(1L)));
    assertTrue(Values.equal(OptionalValue.none(), OptionalValue.none()));
  }

  @Test
  public void celArithmeticOnInnerValueWorksForBothConstructionPaths() {
    var raw = new OptionalValue(true, 1);
    assertEquals(2L, Cel.compile("o.value() + 1").evaluate(Map.of("o", OptionalValue.of(1))));
    assertEquals(2L, Cel.compile("o.value() + 1").evaluate(Map.of("o", raw)));
    assertEquals(2L, Cel.compile("o.value() + 1").evaluate(Activation.snapshot(Map.of("o", raw))));
  }

  @Test
  public void activationSnapshotSnapshotsMutableMapInsideRawOptional() {
    var mutable = new HashMap<String, Object>();
    mutable.put("secret", 1);
    var raw = new OptionalValue(true, mutable);
    var activation = Activation.snapshot(Map.of("data", raw));
    mutable.put("secret", 999);
    OptionalValue data = (OptionalValue) requireNonNull(Cel.compile("data").evaluate(activation));
    assertTrue(data.value() instanceof Map);
    assertEquals(1L, ((Map<?, ?>) data.value()).get("secret"));
  }

  @Test
  public void activationSnapshotRejectsOversizedDataInsideRawOptional() {
    var oversized = Collections.nCopies(1_000_001, 1L);
    assertEquals(
        CelException.Code.RESOURCE_EXHAUSTED,
        assertThrows(
                CelException.class,
                () -> Activation.snapshot(Map.of("data", new OptionalValue(true, oversized))))
            .code());
  }

  @Test
  public void partialActivationResolveNormalizesRawOptionalPayload() {
    var pattern = AttributePattern.of("data").qualify("secret");
    var base = PartialActivation.of(Map.of("data", Map.of("known", 3L)), pattern);
    var mutable = new HashMap<String, Object>();
    mutable.put("deep", 1);
    var raw = new OptionalValue(true, mutable);
    var resolved = base.resolve(Map.of(Attribute.of("data").qualify("secret"), raw));
    mutable.put("deep", 999);
    OptionalValue data =
        (OptionalValue)
            requireNonNull(Cel.compile("data.secret").partialEvaluate(resolved).value());
    assertEquals(1L, ((Map<?, ?>) data.value()).get("deep"));
  }

  @Test
  public void partialActivationResolveRejectsOversizedDataInRawOptional() {
    var pattern = AttributePattern.of("data").qualify("secret");
    var base = PartialActivation.of(Map.of("data", Map.of("known", 3L)), pattern);
    var oversized = Collections.nCopies(1_000_001, 1L);
    assertEquals(
        CelException.Code.RESOURCE_EXHAUSTED,
        assertThrows(
                CelException.class,
                () ->
                    base.resolve(
                        Map.of(
                            Attribute.of("data").qualify("secret"),
                            new OptionalValue(true, oversized))))
            .code());
  }

  @Test
  public void alreadyCanonicalPayloadsPassThroughWithoutReWrapping() {
    assertSame(1L, new OptionalValue(true, 1L).value());
    assertSame("hello", new OptionalValue(true, "hello").value());
    assertSame(true, new OptionalValue(true, true).value());
    assertEquals(1.0, new OptionalValue(true, 1.0).value());
    var bytes = new Bytes(new byte[] {1});
    assertSame(bytes, new OptionalValue(true, bytes).value());
    var uint = new UInt(7);
    assertSame(uint, new OptionalValue(true, uint).value());
    assertSame(CelType.INT, new OptionalValue(true, CelType.INT).value());
    assertSame(Instant.EPOCH, new OptionalValue(true, Instant.EPOCH).value());
    assertSame(Duration.ZERO, new OptionalValue(true, Duration.ZERO).value());
    var inner = OptionalValue.of(1L);
    assertSame(inner, new OptionalValue(true, inner).value());
    var canonical = OptionalValue.of(Map.of("key", 1L));
    assertSame(canonical, OptionalValue.of(canonical).value());
  }

  @Test
  public void ownedListPassesThroughOptionalBoundaryByIdentity() {
    Object list = HostCollections.range(List.of(1L, 2L, 3L));
    assertTrue(list instanceof Values.Owned);
    assertSame(list, OptionalValue.of(list).value());
    assertSame(list, new OptionalValue(true, list).value());
  }

  @Test
  public void ownedMapPassesThroughOptionalBoundaryByIdentity() {
    var guest = HostCollections.numericKeyMap();
    guest.putLiteral("k", 1L);
    var guestMap = guest.freeze();
    assertTrue(guestMap instanceof Values.Owned);
    assertSame(guestMap, OptionalValue.of(guestMap).value());

    var proto = new LinkedHashMap<Object, Object>();
    proto.put("k", 1L);
    var ownedProtoMap = Values.ownedMap(proto);
    assertTrue(ownedProtoMap instanceof Values.Owned);
    assertSame(ownedProtoMap, OptionalValue.of(ownedProtoMap).value());

    Object ingested = Values.in(Map.of("k", 1L));
    assertTrue(ingested instanceof Values.Owned);
    assertSame(ingested, OptionalValue.of(ingested).value());
  }

  @Test
  public void ownedMapInOptionalRemainsUnmodifiable() {
    var guest = HostCollections.numericKeyMap();
    guest.putLiteral("k", 1L);
    Object stored = OptionalValue.of(guest.freeze()).value();
    @SuppressWarnings("unchecked")
    Map<Object, Object> asMap = (Map<Object, Object>) stored;
    assertThrows(UnsupportedOperationException.class, () -> asMap.put("x", 2L));
    var entryIterator = asMap.entrySet().iterator();
    entryIterator.next();
    assertThrows(UnsupportedOperationException.class, entryIterator::remove);
  }

  @Test
  public void rawHostMapPayloadIsStillSnapshottedNotPassedThrough() {
    var mutable = new HashMap<String, Object>();
    mutable.put("k", 1L);
    var stored = (Map<?, ?>) OptionalValue.of(mutable).value();
    assertNotSame(mutable, stored);
    assertEquals(1L, stored.get("k"));
    mutable.put("k", 999L);
    assertEquals(1L, stored.get("k"));
  }

  @Test
  public void wrappingLargeGuestListDoesNotReChargeHostBudget() {
    var env = Cel.newBuilder().inferVariables(true).evaluationBudget(20_000_000).build();
    // ~1.2M guest nodes: 400k [i, i] pairs. Pre-fix, optional.of re-entered Values.in and
    // exhausted the 1,000,000-node host-ingestion budget with RESOURCE_EXHAUSTED.
    Object result = env.compile("optional.of(lists.range(400000).map(i, [i, i]))").evaluate();
    assertTrue(result instanceof OptionalValue);
    var optional = (OptionalValue) result;
    assertNotNull(optional);
    assertTrue(optional.present());
    assertTrue(optional.value() instanceof List);
    assertEquals(400000L, (long) ((List<?>) optional.value()).size());
  }

  @Test
  public void ownedMapViewRejectsRemovalOfAbsentKeys() {
    @SuppressWarnings("unchecked")
    var owned = (Map<Object, Object>) Values.in(Map.of("k", 1L));
    assertThrows(UnsupportedOperationException.class, () -> owned.remove("absent"));
    assertEquals(1, owned.size());
  }

  @Test
  public void ownedContainerNestedInHostDataIsNotReSnapshotted() {
    Object owned = HostCollections.range(List.of(1L, 2L));
    var ingested = (Map<?, ?>) Values.in(Map.of("k", owned));
    assertSame(owned, ingested.get("k"));
  }
}
