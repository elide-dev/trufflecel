package dev.trufflecel;

import static org.junit.Assert.*;
import com.google.protobuf.*;
import com.google.protobuf.DescriptorProtos.*;
import com.google.protobuf.Descriptors.*;
import java.util.*;
import org.junit.Test;

/**
 * Regression test for cross-adapter protobuf message equality. Two {@link ProtobufType} adapters
 * over the same {@link Descriptor} but with different extension registration sets produce values
 * whose bytes are byte-identical for the same logical message yet, before the fix, re-parsed
 * through each side's own {@link ExtensionRegistry} during {@code equal()} / {@code Value.equals}:
 * a registered extension parsed as a real field on one side and as an {@link UnknownFieldSet} entry
 * on the other, so {@link DynamicMessage#equals} reported them unequal.
 *
 * <p>The fix re-parses both sides under one operand-order-independent registry: the union of both
 * producing adapters' extensions, so the result cannot depend on which operand is on the left.
 */
// jspecify is not yet a dependency (dev.trufflecel is not @NullMarked package-by-package;
// see docs/TRUFFLECHECK_BASELINE.md), so this top-level test class is not @NullMarked.
@SuppressWarnings("RequireExplicitNullMarking")
public class ForeignEqualBugTest {
  @Test
  public void foreignSiblingValuesWithDifferentExtensionSetsCompareEqual() throws Exception {
    Descriptor base = baseDescriptor();
    FieldDescriptor extX = base.getFile().findExtensionByName("ext_x");
    // Adapter A registers ext_x; adapter B registers no extensions.
    ProtobufType adapterA = new ProtobufType(base, List.of(extX));
    ProtobufType adapterB = new ProtobufType(base, List.of());
    // The same logical message: ext_x=7. Adapter A snapshots it as a registered extension;
    // adapter B snapshots it as a preserved unknown field.
    Message source = DynamicMessage.newBuilder(base).setField(extX, 7).build();
    ProtobufType.Value valueA = adapterA.snapshot(source);
    ProtobufType.Value valueB = adapterB.snapshot(source);
    // Byte content is identical: the snapshot stores wire field numbers, not field descriptors.
    assertArrayEquals(valueA.toBytes().toByteArray(), valueB.toBytes().toByteArray());

    // Both directions of equal() must succeed; equality is symmetric.
    assertTrue(adapterA.equal(valueA, valueB));
    assertTrue(adapterB.equal(valueB, valueA));
    // Value.equals (the `in` path via Values.equal) must agree with ==.
    assertTrue(valueA.equals(valueB));
    assertTrue(valueB.equals(valueA));
    // The hash contract holds: byte-identical wires hash identically regardless of registry.
    assertEquals(valueA.hashCode(), valueB.hashCode());
  }

  @Test
  public void foreignSiblingValuesCompareUnequalWhenContentDiffers() throws Exception {
    Descriptor base = baseDescriptor();
    FieldDescriptor extX = base.getFile().findExtensionByName("ext_x");
    ProtobufType adapterA = new ProtobufType(base, List.of(extX));
    ProtobufType adapterB = new ProtobufType(base, List.of());
    ProtobufType.Value valueA =
        adapterA.snapshot(DynamicMessage.newBuilder(base).setField(extX, 7).build());
    ProtobufType.Value valueB =
        adapterB.snapshot(DynamicMessage.newBuilder(base).setField(extX, 8).build());

    assertFalse(adapterA.equal(valueA, valueB));
    assertFalse(adapterB.equal(valueB, valueA));
    assertFalse(valueA.equals(valueB));
    assertFalse(valueB.equals(valueA));
  }

  @Test
  public void celEqualityAgreesWithForeignSiblingValuesInRegisteredEnv() throws Exception {
    Descriptor base = baseDescriptor();
    FieldDescriptor extX = base.getFile().findExtensionByName("ext_x");
    ProtobufType adapterA = new ProtobufType(base, List.of(extX));
    ProtobufType adapterB = new ProtobufType(base, List.of());
    Message source = DynamicMessage.newBuilder(base).setField(extX, 7).build();
    ProtobufType.Value valueA = adapterA.snapshot(source);
    ProtobufType.Value valueB = adapterB.snapshot(source);

    // Register adapter A; it accepts valueB by descriptor identity so its equal() runs the
    // cross-adapter path. CEL == must be true and != must be false.
    Environment env =
        adapterA
            .register(Cel.newBuilder().container("ext"))
            .variable("m", CelType.of(adapterA.name()))
            .variable("m2", CelType.of(adapterA.name()))
            .build();
    assertTrue(env.compile("m == m2").test(Map.of("m", valueA, "m2", valueB)));
    assertFalse(env.compile("m != m2").test(Map.of("m", valueA, "m2", valueB)));
    // Cross-check: when only adapter B is registered, it must also accept both values by
    // descriptor and answer symmetrically.
    Environment envB =
        adapterB
            .register(Cel.newBuilder().container("ext"))
            .variable("m", CelType.of(adapterB.name()))
            .variable("m2", CelType.of(adapterB.name()))
            .build();
    assertTrue(envB.compile("m == m2").test(Map.of("m", valueA, "m2", valueB)));
    assertFalse(envB.compile("m != m2").test(Map.of("m", valueA, "m2", valueB)));
  }

  @Test
  public void celInOperatorAgreesWithForeignSiblingValues() throws Exception {
    // The `in` operator dispatches through Values.equal -> Value.equals, which must use the
    // same single-registry comparison as ProtobufType.equal.
    Descriptor base = baseDescriptor();
    FieldDescriptor extX = base.getFile().findExtensionByName("ext_x");
    ProtobufType adapterA = new ProtobufType(base, List.of(extX));
    ProtobufType adapterB = new ProtobufType(base, List.of());
    Message source = DynamicMessage.newBuilder(base).setField(extX, 7).build();
    ProtobufType.Value valueA = adapterA.snapshot(source);
    ProtobufType.Value valueB = adapterB.snapshot(source);

    Environment env =
        adapterA
            .register(Cel.newBuilder().container("ext"))
            .variable("m", CelType.of(adapterA.name()))
            .variable("m2", CelType.of(adapterA.name()))
            .variable("c", CelType.of(adapterA.name()))
            .build();
    // m2 (foreign) must be found in [m] because Value.equals re-parses under one registry.
    assertTrue(env.compile("m2 in [m]").test(Map.of("m", valueA, "m2", valueB)));
    assertTrue(env.compile("m in [m2]").test(Map.of("m", valueA, "m2", valueB)));
    // A list with a wire-distinct message must not contain either equal-pair entry.
    ProtobufType.Value valueC =
        adapterA.snapshot(DynamicMessage.newBuilder(base).setField(extX, 9).build());
    assertFalse(env.compile("m in [c]").test(Map.of("m", valueA, "c", valueC)));
    assertFalse(env.compile("m2 in [c]").test(Map.of("m2", valueB, "c", valueC)));
  }

  @Test
  public void foreignSiblingRawExportsDifferButEqualUsesSingleRegistry() throws Exception {
    // Pins the bug's mechanism: byte-identical wires export to non-equal DynamicMessages under
    // their own adapters' registries (the bug's cause), so the fix must re-parse one side under
    // the other's registry rather than comparing raw exports. A future "optimization" that
    // shortcuts to message().equals(other.message()) would re-introduce the bug.
    Descriptor base = baseDescriptor();
    FieldDescriptor extX = base.getFile().findExtensionByName("ext_x");
    ProtobufType adapterA = new ProtobufType(base, List.of(extX));
    ProtobufType adapterB = new ProtobufType(base, List.of());
    Message source = DynamicMessage.newBuilder(base).setField(extX, 7).build();
    ProtobufType.Value valueA = adapterA.snapshot(source);
    ProtobufType.Value valueB = adapterB.snapshot(source);

    assertArrayEquals(valueA.toBytes().toByteArray(), valueB.toBytes().toByteArray());
    assertNotEquals(valueA.message(), valueB.message());
    assertTrue(adapterA.equal(valueA, valueB));
  }

  @Test
  public void nanExtensionKnownToOneAdapterIsUnequalInBothOrders() throws Exception {
    // Adapter A decodes ext_d as a double; adapter B sees the same bytes as an unknown field. CEL
    // keeps IEEE equality inside messages (NaN != NaN), so the comparison must reject the NaN
    // regardless of which operand's adapter is on the left or which adapter is registered.
    Descriptor base = baseDescriptor();
    FieldDescriptor extD = base.getFile().findExtensionByName("ext_d");
    ProtobufType adapterA = new ProtobufType(base, List.of(extD));
    ProtobufType adapterB = new ProtobufType(base, List.of());
    Message source = DynamicMessage.newBuilder(base).setField(extD, Double.NaN).build();
    ProtobufType.Value valueA = adapterA.snapshot(source);
    ProtobufType.Value valueB = adapterB.snapshot(source);

    for (ProtobufType adapter : List.of(adapterA, adapterB)) {
      assertFalse(adapter.equal(valueA, valueB));
      assertFalse(adapter.equal(valueB, valueA));
      Environment env =
          adapter
              .register(Cel.newBuilder().container("ext"))
              .variable("a", CelType.of(adapter.name()))
              .variable("b", CelType.of(adapter.name()))
              .build();
      var bindings = Map.<String, Object>of("a", valueA, "b", valueB);
      assertFalse(env.compile("a == b").test(bindings));
      assertFalse(env.compile("b == a").test(bindings));
      assertTrue(env.compile("a != b").test(bindings));
      assertTrue(env.compile("b != a").test(bindings));
    }
    // Java equality stays reflexive and symmetric (NaN is a CEL rule, not a host one).
    assertTrue(valueA.equals(valueB));
    assertTrue(valueB.equals(valueA));
    assertEquals(valueA.hashCode(), valueB.hashCode());
  }

  @Test
  public void knownExtensionNormalizesDistinctUnknownEncodingsInBothOrders() throws Exception {
    // A singular extension repeated on the wire decodes last-wins. Adapter A, which registers
    // ext_x, snapshots the normalized value (ext_x=7); adapter B preserves both occurrences as
    // unknown bytes. Decoded under ext_x the two values are equal, so equality must hold in both
    // operand orders and the Java hash must agree with Java equality.
    Descriptor base = baseDescriptor();
    FieldDescriptor extX = base.getFile().findExtensionByName("ext_x");
    ProtobufType adapterA = new ProtobufType(base, List.of(extX));
    ProtobufType adapterB = new ProtobufType(base, List.of());
    byte[] wire = {
      0x08, 0x03, (byte) 0xA0, 0x06, 0x01, (byte) 0xA0, 0x06, 0x07
    }; // a=3, ext_x=1, ext_x=7
    Message source = DynamicMessage.parseFrom(base, wire);
    ProtobufType.Value valueA = adapterA.snapshot(source);
    ProtobufType.Value valueB = adapterB.snapshot(source);
    assertFalse(Arrays.equals(valueA.toBytes().toByteArray(), valueB.toBytes().toByteArray()));

    assertTrue(adapterA.equal(valueA, valueB));
    assertTrue(adapterA.equal(valueB, valueA));
    assertTrue(adapterB.equal(valueA, valueB));
    assertTrue(adapterB.equal(valueB, valueA));
    assertTrue(valueA.equals(valueB));
    assertTrue(valueB.equals(valueA));
    assertEquals(valueA.hashCode(), valueB.hashCode());
    // A HashSet built from either value finds the other.
    assertTrue(new HashSet<>(List.of(valueA)).contains(valueB));
    assertTrue(new HashSet<>(List.of(valueB)).contains(valueA));

    // The same normalization inside a nested message field (child = {ext_x=1, ext_x=7}).
    byte[] nested = {0x12, 0x06, (byte) 0xA0, 0x06, 0x01, (byte) 0xA0, 0x06, 0x07};
    Message nestedSource = DynamicMessage.parseFrom(base, nested);
    ProtobufType.Value nestedA = adapterA.snapshot(nestedSource);
    ProtobufType.Value nestedB = adapterB.snapshot(nestedSource);
    assertTrue(adapterA.equal(nestedA, nestedB));
    assertTrue(adapterA.equal(nestedB, nestedA));
    assertTrue(nestedA.equals(nestedB));
    assertTrue(nestedB.equals(nestedA));
    assertEquals(nestedA.hashCode(), nestedB.hashCode());
  }

  @Test
  public void conflictingExtensionsAtOneNumberStayOpaqueInBothOrders() throws Exception {
    // Adapter A decodes field 103 as the double ext_d; adapter C decodes the same number as the
    // fixed64 ext_alt from another file. Neither interpretation may win depending on operand
    // order, so the comparison treats the contested number as opaque wire content.
    Descriptor base = baseDescriptor();
    FieldDescriptor extD = base.getFile().findExtensionByName("ext_d");
    FieldDescriptor extAlt =
        FileDescriptor.buildFrom(
                FileDescriptorProto.newBuilder()
                    .setName("foreign_equal_alt.proto")
                    .setPackage("ext")
                    .setSyntax("proto2")
                    .addDependency("foreign_equal.proto")
                    .addExtension(
                        FieldDescriptorProto.newBuilder()
                            .setName("ext_alt")
                            .setNumber(103)
                            .setExtendee(".ext.Base")
                            .setType(FieldDescriptorProto.Type.TYPE_FIXED64)
                            .setLabel(FieldDescriptorProto.Label.LABEL_OPTIONAL))
                    .build(),
                new FileDescriptor[] {base.getFile()})
            .findExtensionByName("ext_alt");
    FieldDescriptor extX = base.getFile().findExtensionByName("ext_x");
    // Both adapters also share ext_x, which stays decoded for the comparison.
    ProtobufType adapterA = new ProtobufType(base, List.of(extD, extX));
    ProtobufType adapterC = new ProtobufType(base, List.of(extAlt, extX));
    Message source =
        DynamicMessage.newBuilder(base).setField(extD, Double.NaN).setField(extX, 5).build();
    ProtobufType.Value valueA = adapterA.snapshot(source);
    ProtobufType.Value valueC =
        adapterC.snapshot(DynamicMessage.parseFrom(base, source.toByteString()));

    assertEquals(adapterA.equal(valueA, valueC), adapterA.equal(valueC, valueA));
    assertTrue(adapterA.equal(valueA, valueC));
    assertTrue(valueA.equals(valueC));
    assertTrue(valueC.equals(valueA));
    assertEquals(valueA.hashCode(), valueC.hashCode());
    // The shared ext_x is still decoded: a different ext_x value is unequal in both orders.
    ProtobufType.Value otherC =
        adapterC.snapshot(
            DynamicMessage.parseFrom(
                base,
                DynamicMessage.newBuilder(base)
                    .setField(extD, Double.NaN)
                    .setField(extX, 6)
                    .build()
                    .toByteString()));
    assertFalse(adapterA.equal(valueA, otherC));
    assertFalse(adapterA.equal(otherC, valueA));
  }

  private static Descriptor baseDescriptor() throws Exception {
    var file =
        FileDescriptorProto.newBuilder()
            .setName("foreign_equal.proto")
            .setPackage("ext")
            .setSyntax("proto2")
            .addMessageType(
                DescriptorProto.newBuilder()
                    .setName("Base")
                    .addField(
                        FieldDescriptorProto.newBuilder()
                            .setName("a")
                            .setNumber(1)
                            .setType(FieldDescriptorProto.Type.TYPE_INT32))
                    .addField(
                        FieldDescriptorProto.newBuilder()
                            .setName("child")
                            .setNumber(2)
                            .setType(FieldDescriptorProto.Type.TYPE_MESSAGE)
                            .setTypeName(".ext.Base"))
                    .addExtensionRange(
                        DescriptorProto.ExtensionRange.newBuilder().setStart(100).setEnd(1000)));
    String[] names = {"ext_x", "ext_y", "ext_z"};
    for (int i = 0; i < names.length; i++)
      file.addExtension(
          FieldDescriptorProto.newBuilder()
              .setName(names[i])
              .setNumber(100 + i)
              .setExtendee(".ext.Base")
              .setType(FieldDescriptorProto.Type.TYPE_INT32)
              .setLabel(FieldDescriptorProto.Label.LABEL_OPTIONAL));
    file.addExtension(
        FieldDescriptorProto.newBuilder()
            .setName("ext_d")
            .setNumber(103)
            .setExtendee(".ext.Base")
            .setType(FieldDescriptorProto.Type.TYPE_DOUBLE)
            .setLabel(FieldDescriptorProto.Label.LABEL_OPTIONAL));
    return FileDescriptor.buildFrom(file.build(), new FileDescriptor[] {})
        .findMessageTypeByName("Base");
  }
}
