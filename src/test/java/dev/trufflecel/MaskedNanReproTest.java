package dev.trufflecel;

import static org.junit.Assert.*;
import com.google.protobuf.*;
import com.google.protobuf.DescriptorProtos.*;
import com.google.protobuf.Descriptors.*;
import java.util.*;
import org.junit.Test;

/**
 * Regression test for CEL equality under typed field-mask projections when a mask selects a whole
 * message-typed field carrying IEEE NaN. {@code Masked.equal} previously compared such field values
 * with two-arg {@code Values.equal}, which has no {@code ProtobufType.Value} branch and fell
 * through to host {@code Value.equals} (protobuf {@code Message.equals}, which treats {@code NaN ==
 * NaN}), bypassing the reflexive NaN correction that the unmasked {@code ProtobufType.equal} path
 * applies. The result was that {@code ==}, {@code in}, {@code distinct} and set membership over a
 * masked projection silently disagreed with the same operators over the unmasked message.
 *
 * <p>The fix routes message-typed field leaves and the elements of repeated message-typed fields
 * through the source adapter's corrected equality, so {@code NaN != NaN} holds under every mask
 * shape.
 */
@SuppressWarnings("RequireExplicitNullMarking")
public class MaskedNanReproTest {

  @Test
  public void shallowMessageFieldMaskKeepsNanMessagesDistinct() throws Exception {
    Descriptor inner = innerDescriptor();
    Descriptor wrapper = wrapperDescriptor(inner);
    ProtobufType type = new ProtobufType(wrapper);
    Message aMsg = wrapperWith(wrapper, inner, Double.NaN);
    Message bMsg = wrapperWith(wrapper, inner, Double.NaN);
    Message xMsg = wrapperWith(wrapper, inner, 1.0);
    ProtobufType.Value a = type.snapshot(aMsg);
    ProtobufType.Value b = type.snapshot(bMsg);
    ProtobufType.Value x = type.snapshot(xMsg);
    // a and b are byte-identical (both carry inner.d: NaN) but distinct snapshots.
    assertArrayEquals(a.toBytes().toByteArray(), b.toBytes().toByteArray());

    // Unmasked control: NaN != NaN even for byte-identical messages.
    var unmaskedEnv = typeEnv(type);
    var unmaskedBindings = Map.<String, Object>of("a", a, "b", b, "x", x);
    assertFalse(unmaskedEnv.compile("a == b").test(unmaskedBindings));
    assertFalse(unmaskedEnv.compile("a == a").test(unmaskedBindings));
    assertFalse(unmaskedEnv.compile("a in [b]").test(unmaskedBindings));
    assertTrue(unmaskedEnv.compile("x == x").test(unmaskedBindings));

    // Mask ['inner']: selects the whole nested message as a leaf (no child projection).
    var view = type.mask("Visible", FieldMask.newBuilder().addPaths("inner").build());
    var env =
        view.register(Cel.newBuilder())
            .variable("a", CelType.of(view.name()))
            .variable("b", CelType.of(view.name()))
            .variable("x", CelType.of(view.name()))
            .build();
    Object pa = view.snapshot(aMsg);
    Object pb = view.snapshot(bMsg);
    Object px = view.snapshot(xMsg);
    var bindings = Map.<String, Object>of("a", pa, "b", pb, "x", px);

    // Equality must agree with the unmasked result: NaN-bearing messages are distinct.
    assertFalse(env.compile("a == b").test(bindings));
    assertFalse(env.compile("a == a").test(bindings));
    assertFalse(env.compile("b == a").test(bindings));
    assertTrue(env.compile("a != b").test(bindings));
    assertFalse(env.compile("a in [b]").test(bindings));
    assertFalse(env.compile("a in [a]").test(bindings));
    assertFalse(env.compile("b in [a]").test(bindings));
    // distinct must not collapse NaN-bearing messages.
    assertEquals(2L, env.compile("[a, b].distinct().size()").evaluate(bindings));
    assertEquals(2L, env.compile("[a, a].distinct().size()").evaluate(bindings));
    assertEquals(3L, env.compile("[a, b, x].distinct().size()").evaluate(bindings));
    // Non-NaN control still compares and contains as expected.
    assertTrue(env.compile("x == x").test(bindings));
    assertTrue(env.compile("x in [x]").test(bindings));
    assertEquals(1L, env.compile("[x, x].distinct().size()").evaluate(bindings));
    // A NaN message is not equal to a finite one, so neither contains the other.
    assertFalse(env.compile("x in [a]").test(bindings));
    assertFalse(env.compile("a in [x]").test(bindings));
    assertFalse(env.compile("a == x").test(bindings));
    // List equality over masked NaN messages is false; over finite messages, true.
    assertFalse(env.compile("[a] == [a]").test(bindings));
    assertFalse(env.compile("[a] == [b]").test(bindings));
    assertTrue(env.compile("[x] == [x]").test(bindings));

    // The registered adapter's equality agrees with the operator, and with the unmasked result.
    assertFalse(view.equal(pa, pb));
    assertFalse(view.equal(pa, pa));
    assertFalse(view.equal(pb, pa));
    assertTrue(view.equal(px, px));
    assertFalse(view.equal(pa, px));
    // Host-level Value.equals stays NaN-reflexive (NaN is a CEL rule, not a host one).
    assertTrue(a.equals(b));
    assertEquals(a.hashCode(), b.hashCode());
    // A masked view rejects operands it does not accept.
    assertFalse(view.equal(pa, a));
    assertFalse(view.equal(a, pa));
    // The field mask leaf exposes only 'inner'; unrelated fields remain hidden.
    assertThrows(CelException.class, () -> env.compile("a.items"));
  }

  @Test
  public void repeatedMessageFieldMaskKeepsNanMessagesDistinct() throws Exception {
    Descriptor inner = innerDescriptor();
    Descriptor wrapper = wrapperDescriptor(inner);
    ProtobufType type = new ProtobufType(wrapper);
    Message aMsg = wrapperWithItems(wrapper, inner, Double.NaN, Double.NaN);
    Message bMsg = wrapperWithItems(wrapper, inner, Double.NaN, Double.NaN);
    Message xMsg = wrapperWithItems(wrapper, inner, 1.0, 2.0);
    ProtobufType.Value a = type.snapshot(aMsg);
    ProtobufType.Value b = type.snapshot(bMsg);
    ProtobufType.Value x = type.snapshot(xMsg);
    assertArrayEquals(a.toBytes().toByteArray(), b.toBytes().toByteArray());

    // Unmasked control: a NaN element anywhere makes the whole message unequal to itself.
    var unmaskedEnv = typeEnv(type);
    var unmaskedBindings = Map.<String, Object>of("a", a, "b", b, "x", x);
    assertFalse(unmaskedEnv.compile("a == b").test(unmaskedBindings));
    assertFalse(unmaskedEnv.compile("a == a").test(unmaskedBindings));
    assertFalse(unmaskedEnv.compile("a in [b]").test(unmaskedBindings));
    assertTrue(unmaskedEnv.compile("x == x").test(unmaskedBindings));

    // Mask ['items']: selects the whole repeated message field as a leaf (no child projection).
    var view = type.mask("Visible", FieldMask.newBuilder().addPaths("items").build());
    var env =
        view.register(Cel.newBuilder())
            .variable("a", CelType.of(view.name()))
            .variable("b", CelType.of(view.name()))
            .variable("x", CelType.of(view.name()))
            .build();
    Object pa = view.snapshot(aMsg);
    Object pb = view.snapshot(bMsg);
    Object px = view.snapshot(xMsg);
    var bindings = Map.<String, Object>of("a", pa, "b", pb, "x", px);

    // A NaN element must keep the masked messages distinct across list equality and membership.
    assertFalse(env.compile("a == b").test(bindings));
    assertFalse(env.compile("a == a").test(bindings));
    assertFalse(env.compile("b == a").test(bindings));
    assertFalse(env.compile("a in [b]").test(bindings));
    assertFalse(env.compile("a in [a]").test(bindings));
    assertEquals(2L, env.compile("[a, b].distinct().size()").evaluate(bindings));
    assertEquals(2L, env.compile("[a, a].distinct().size()").evaluate(bindings));
    // Finite-element messages compare and contain as expected.
    assertTrue(env.compile("x == x").test(bindings));
    assertTrue(env.compile("x in [x]").test(bindings));
    assertEquals(1L, env.compile("[x, x].distinct().size()").evaluate(bindings));
    assertFalse(env.compile("x in [a]").test(bindings));
    assertFalse(env.compile("a in [x]").test(bindings));

    // Direct adapter equality agrees with the operators.
    assertFalse(view.equal(pa, pb));
    assertFalse(view.equal(pa, pa));
    assertTrue(view.equal(px, px));
    // Different-length repeated fields are unequal (covers the list size-mismatch guard).
    Object paOne = view.snapshot(wrapperWithOneItem(wrapper, inner, Double.NaN));
    assertFalse(view.equal(pa, paOne));
  }

  @Test
  public void wildcardMaskKeepsNanMessageFieldsDistinct() throws Exception {
    Descriptor inner = innerDescriptor();
    Descriptor wrapper = wrapperDescriptor(inner);
    ProtobufType type = new ProtobufType(wrapper);
    Message aMsg = wrapperWith(wrapper, inner, Double.NaN);
    Message xMsg = wrapperWith(wrapper, inner, 1.0);

    // Wildcard mask '*' exposes every field whole (the constructor builds no child projections),
    // so the inner message field is compared via the raw Value leaf path too.
    var view = type.mask(FieldMask.newBuilder().addPaths("*").build());
    assertEquals(type.fields(), view.fields());
    var env =
        view.register(Cel.newBuilder())
            .variable("a", CelType.of(view.name()))
            .variable("x", CelType.of(view.name()))
            .build();
    Object pa = view.snapshot(aMsg);
    Object px = view.snapshot(xMsg);
    var bindings = Map.<String, Object>of("a", pa, "x", px);

    assertFalse(env.compile("a == a").test(bindings));
    assertTrue(env.compile("x == x").test(bindings));
    assertFalse(view.equal(pa, pa));
    assertTrue(view.equal(px, px));
  }

  @Test
  public void deepScalarMaskIsolatesAndEnforcesNan() throws Exception {
    // Control: the deep mask ['inner.d'] bottoms out at the scalar double, which the unmasked
    // path already handled correctly. It must remain false for NaN and true for finite values.
    Descriptor inner = innerDescriptor();
    Descriptor wrapper = wrapperDescriptor(inner);
    ProtobufType type = new ProtobufType(wrapper);
    Message aMsg = wrapperWith(wrapper, inner, Double.NaN);
    Message xMsg = wrapperWith(wrapper, inner, 1.0);
    var view = type.mask("Visible", FieldMask.newBuilder().addPaths("inner.d").build());
    var env =
        view.register(Cel.newBuilder())
            .variable("a", CelType.of(view.name()))
            .variable("x", CelType.of(view.name()))
            .build();
    Object pa = view.snapshot(aMsg);
    Object px = view.snapshot(xMsg);
    var bindings = Map.<String, Object>of("a", pa, "x", px);

    assertFalse(env.compile("a == a").test(bindings));
    assertTrue(env.compile("x == x").test(bindings));
    assertFalse(view.equal(pa, pa));
    assertTrue(view.equal(px, px));
  }

  @Test
  public void mapMessageFieldMaskKeepsNanValuesDistinct() throws Exception {
    // A map-valued field selected as a whole mask leaf returns a Map whose values are protobuf
    // Values; maskedEqual must recurse the map and route those Values through source.equal so a
    // NaN-bearing map value keeps the projection unequal to itself.
    Descriptor inner = innerDescriptor();
    Descriptor wrapper = wrapperDescriptor(inner);
    Descriptor entry = wrapper.findFieldByName("targets").getMessageType();
    ProtobufType type = new ProtobufType(wrapper);
    Message aMsg = wrapperWithTargets(wrapper, entry, inner, "k", Double.NaN);
    Message bMsg = wrapperWithTargets(wrapper, entry, inner, "k", Double.NaN);
    Message xMsg = wrapperWithTargets(wrapper, entry, inner, "k", 1.0);

    // Unmasked control: a NaN-valued map entry makes the whole message unequal to itself.
    ProtobufType.Value a = type.snapshot(aMsg);
    ProtobufType.Value b = type.snapshot(bMsg);
    ProtobufType.Value x = type.snapshot(xMsg);
    assertFalse(type.equal(a, a));
    assertFalse(type.equal(a, b));
    assertTrue(type.equal(x, x));

    // Mask ['targets']: selects the whole map field as a leaf (no child projection).
    var view = type.mask("Visible", FieldMask.newBuilder().addPaths("targets").build());
    var env =
        view.register(Cel.newBuilder())
            .variable("a", CelType.of(view.name()))
            .variable("b", CelType.of(view.name()))
            .variable("x", CelType.of(view.name()))
            .build();
    Object pa = view.snapshot(aMsg);
    Object pb = view.snapshot(bMsg);
    Object px = view.snapshot(xMsg);
    var bindings = Map.<String, Object>of("a", pa, "b", pb, "x", px);

    assertFalse(env.compile("a == a").test(bindings));
    assertFalse(env.compile("a == b").test(bindings));
    assertFalse(view.equal(pa, pa));
    assertFalse(view.equal(pa, pb));
    assertTrue(env.compile("x == x").test(bindings));
    assertTrue(view.equal(px, px));
    assertFalse(view.equal(pa, px));
    // Different keys make the maps unequal (covers the map missing-key guard).
    Object pj = view.snapshot(wrapperWithTargets(wrapper, entry, inner, "j", Double.NaN));
    assertFalse(view.equal(pa, pj));
    assertFalse(view.equal(px, pj));
  }

  @Test
  public void maskedEqualRejectsMapsOfDifferentSizes() throws Exception {
    // Mismatched map sizes hit the size guard before any element comparison, so a single-entry
    // mask leaf is unequal to a two-entry mask leaf even when both values carry IEEE NaN.
    Descriptor inner = innerDescriptor();
    Descriptor wrapper = wrapperDescriptor(inner);
    Descriptor entry = wrapper.findFieldByName("targets").getMessageType();
    ProtobufType type = new ProtobufType(wrapper);
    var view = type.mask("Visible", FieldMask.newBuilder().addPaths("targets").build());
    Object single = view.snapshot(wrapperWithTargets(wrapper, entry, inner, "k", Double.NaN));
    Object pair = view.snapshot(wrapperWithTwoTargets(wrapper, entry, inner, "k", Double.NaN));
    assertFalse(view.equal(single, pair));
    assertFalse(view.equal(pair, single));
  }

  @Test
  public void maskedEqualFallsThroughOnMismatchedLeafTypes() throws Exception {
    // Dispatch assumes both operands come from the same field descriptor, so leaf kinds match.
    // The asymmetric defenses nonetheless route through Values.equal when a caller supplies a
    // mismatched pair: they never silently agree, so a NaN message cannot equal a scalar.
    Descriptor inner = innerDescriptor();
    Descriptor wrapper = wrapperDescriptor(inner);
    ProtobufType type = new ProtobufType(wrapper);
    var view = type.mask(FieldMask.newBuilder().addPaths("*").build());
    ProtobufType.Value value = type.snapshot(wrapperWith(wrapper, inner, 1.0));
    assertFalse(view.maskedEqual(value, ""));
    assertFalse(view.maskedEqual("", value));
    assertFalse(view.maskedEqual(List.of(value), ""));
    assertFalse(view.maskedEqual(Map.of("k", value), ""));
  }

  private static Environment typeEnv(ProtobufType type) {
    return type.register(Cel.newBuilder())
        .variable("a", CelType.of(type.name()))
        .variable("b", CelType.of(type.name()))
        .variable("x", CelType.of(type.name()))
        .build();
  }

  private static Message wrapperWith(Descriptor wrapper, Descriptor inner, double d) {
    return DynamicMessage.newBuilder(wrapper)
        .setField(
            wrapper.findFieldByName("inner"),
            DynamicMessage.newBuilder(inner).setField(inner.findFieldByName("d"), d).build())
        .build();
  }

  private static Message wrapperWithItems(
      Descriptor wrapper, Descriptor inner, double d1, double d2) {
    return DynamicMessage.newBuilder(wrapper)
        .addRepeatedField(
            wrapper.findFieldByName("items"),
            DynamicMessage.newBuilder(inner).setField(inner.findFieldByName("d"), d1).build())
        .addRepeatedField(
            wrapper.findFieldByName("items"),
            DynamicMessage.newBuilder(inner).setField(inner.findFieldByName("d"), d2).build())
        .build();
  }

  private static Message wrapperWithOneItem(Descriptor wrapper, Descriptor inner, double d) {
    return DynamicMessage.newBuilder(wrapper)
        .addRepeatedField(
            wrapper.findFieldByName("items"),
            DynamicMessage.newBuilder(inner).setField(inner.findFieldByName("d"), d).build())
        .build();
  }

  private static Message wrapperWithTargets(
      Descriptor wrapper, Descriptor entry, Descriptor inner, String k, double d) {
    return DynamicMessage.newBuilder(wrapper)
        .addRepeatedField(
            wrapper.findFieldByName("targets"),
            DynamicMessage.newBuilder(entry)
                .setField(entry.findFieldByName("key"), k)
                .setField(
                    entry.findFieldByName("value"),
                    DynamicMessage.newBuilder(inner)
                        .setField(inner.findFieldByName("d"), d)
                        .build())
                .build())
        .build();
  }

  private static Message wrapperWithTwoTargets(
      Descriptor wrapper, Descriptor entry, Descriptor inner, String k, double d) {
    return DynamicMessage.newBuilder(wrapper)
        .addRepeatedField(
            wrapper.findFieldByName("targets"),
            DynamicMessage.newBuilder(entry)
                .setField(entry.findFieldByName("key"), k)
                .setField(
                    entry.findFieldByName("value"),
                    DynamicMessage.newBuilder(inner)
                        .setField(inner.findFieldByName("d"), d)
                        .build())
                .build())
        .addRepeatedField(
            wrapper.findFieldByName("targets"),
            DynamicMessage.newBuilder(entry)
                .setField(entry.findFieldByName("key"), "j")
                .setField(
                    entry.findFieldByName("value"),
                    DynamicMessage.newBuilder(inner)
                        .setField(inner.findFieldByName("d"), d)
                        .build())
                .build())
        .build();
  }

  private static Descriptor innerDescriptor() throws Exception {
    return FileDescriptor.buildFrom(
            FileDescriptorProto.newBuilder()
                .setName("masked_nan_inner.proto")
                .setPackage("test")
                .setSyntax("proto2")
                .addMessageType(
                    DescriptorProto.newBuilder()
                        .setName("Inner")
                        .addField(
                            FieldDescriptorProto.newBuilder()
                                .setName("d")
                                .setNumber(1)
                                .setType(FieldDescriptorProto.Type.TYPE_DOUBLE)
                                .setLabel(FieldDescriptorProto.Label.LABEL_OPTIONAL)))
                .build(),
            new FileDescriptor[] {})
        .findMessageTypeByName("Inner");
  }

  private static Descriptor wrapperDescriptor(Descriptor inner) throws Exception {
    return FileDescriptor.buildFrom(
            FileDescriptorProto.newBuilder()
                .setName("masked_nan_wrapper.proto")
                .setPackage("test")
                .setSyntax("proto2")
                .addMessageType(
                    DescriptorProto.newBuilder()
                        .setName("Wrapper")
                        .addField(
                            FieldDescriptorProto.newBuilder()
                                .setName("inner")
                                .setNumber(1)
                                .setType(FieldDescriptorProto.Type.TYPE_MESSAGE)
                                .setTypeName(".test.Inner")
                                .setLabel(FieldDescriptorProto.Label.LABEL_OPTIONAL))
                        .addField(
                            FieldDescriptorProto.newBuilder()
                                .setName("items")
                                .setNumber(2)
                                .setType(FieldDescriptorProto.Type.TYPE_MESSAGE)
                                .setTypeName(".test.Inner")
                                .setLabel(FieldDescriptorProto.Label.LABEL_REPEATED))
                        .addNestedType(
                            DescriptorProto.newBuilder()
                                .setName("TargetsEntry")
                                .setOptions(MessageOptions.newBuilder().setMapEntry(true))
                                .addField(
                                    FieldDescriptorProto.newBuilder()
                                        .setName("key")
                                        .setNumber(1)
                                        .setType(FieldDescriptorProto.Type.TYPE_STRING))
                                .addField(
                                    FieldDescriptorProto.newBuilder()
                                        .setName("value")
                                        .setNumber(2)
                                        .setType(FieldDescriptorProto.Type.TYPE_MESSAGE)
                                        .setTypeName(".test.Inner")))
                        .addField(
                            FieldDescriptorProto.newBuilder()
                                .setName("targets")
                                .setNumber(3)
                                .setType(FieldDescriptorProto.Type.TYPE_MESSAGE)
                                .setTypeName(".test.Wrapper.TargetsEntry")
                                .setLabel(FieldDescriptorProto.Label.LABEL_REPEATED)))
                .build(),
            new FileDescriptor[] {inner.getFile()})
        .findMessageTypeByName("Wrapper");
  }
}
