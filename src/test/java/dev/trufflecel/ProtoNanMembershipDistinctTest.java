package dev.trufflecel;

import static org.junit.Assert.*;
import com.google.protobuf.*;
import com.google.protobuf.DescriptorProtos.*;
import com.google.protobuf.Descriptors.*;
import java.util.*;
import org.junit.Test;

/**
 * Regression test for CEL list membership, {@code distinct}, and list equality over protobuf
 * messages containing IEEE NaN. {@code ProtobufType.equal} corrects protobuf-java's NaN-permissive
 * {@code Message.equals} so that {@code NaN != NaN} holds inside messages, but the {@code in}
 * operator (list membership), the {@code distinct} extension function, and list-typed {@code ==}
 * previously bypassed {@code ObjectType.equal} and fell through to {@code Values.equal} → {@code
 * ProtobufType.Value.equals} (NaN-permissive), producing results that contradicted the scalar
 * {@code ==} operator.
 *
 * <p>The fix centralizes adapter-corrected equality into {@code Functions.celEqual}, shared by
 * {@code ==}, {@code in}, and {@code distinct}, and recurses element-wise for lists/maps so that
 * messages nested inside collections also use the registered adapter's equality.
 */
@SuppressWarnings("RequireExplicitNullMarking")
public class ProtoNanMembershipDistinctTest {
  @Test
  public void membershipAgreesWithEqualityForNanMessages() throws Exception {
    Descriptor base = baseDescriptor();
    ProtobufType type = new ProtobufType(base);
    Environment env =
        type.register(Cel.newBuilder())
            .variable("a", CelType.of(type.name()))
            .variable("b", CelType.of(type.name()))
            .variable("x", CelType.of(type.name()))
            .build();
    ProtobufType.Value a =
        type.snapshot(
            DynamicMessage.newBuilder(base)
                .setField(base.findFieldByName("d"), Double.NaN)
                .build());
    ProtobufType.Value b =
        type.snapshot(
            DynamicMessage.newBuilder(base)
                .setField(base.findFieldByName("d"), Double.NaN)
                .build());
    ProtobufType.Value x =
        type.snapshot(
            DynamicMessage.newBuilder(base).setField(base.findFieldByName("d"), 1.0).build());
    // a and b are byte-identical (both carry d: NaN) but distinct snapshots.
    assertArrayEquals(a.toBytes().toByteArray(), b.toBytes().toByteArray());
    var bindings = Map.<String, Object>of("a", a, "b", b, "x", x);

    // == / != are already CEL-correct (ProtobufType.equal applies the reflexive NaN check).
    assertFalse(env.compile("a == a").test(bindings));
    assertFalse(env.compile("a == b").test(bindings));
    assertFalse(env.compile("b == a").test(bindings));
    assertTrue(env.compile("a != b").test(bindings));
    // in over lists must agree with ==.
    assertFalse(env.compile("a in [a]").test(bindings));
    assertFalse(env.compile("a in [b]").test(bindings));
    assertFalse(env.compile("b in [a]").test(bindings));
    assertFalse(env.compile("a in [a, x]").test(bindings));
    assertFalse(env.compile("b in [a, x]").test(bindings));
    // Non-NaN control: x is in [x] and x == x.
    assertTrue(env.compile("x == x").test(bindings));
    assertTrue(env.compile("x in [x]").test(bindings));
    // A NaN message is not in a list of non-NaN messages and vice versa.
    assertFalse(env.compile("a in [x]").test(bindings));
    assertFalse(env.compile("x in [a]").test(bindings));
    // in over maps (key lookup) is unaffected: map keys are scalars, never NaN messages.
    assertTrue(env.compile("'k' in {'k': a}").test(bindings));
    assertFalse(env.compile("'missing' in {'k': a}").test(bindings));
    // Host-level Value.equals stays NaN-reflexive (NaN is a CEL rule, not a host one).
    assertTrue(a.equals(b));
    assertEquals(a.hashCode(), b.hashCode());
  }

  @Test
  public void distinctKeepsNanMessagesThatInequalityRejects() throws Exception {
    Descriptor base = baseDescriptor();
    ProtobufType type = new ProtobufType(base);
    Environment env =
        type.register(Cel.newBuilder())
            .variable("a", CelType.of(type.name()))
            .variable("b", CelType.of(type.name()))
            .variable("x", CelType.of(type.name()))
            .build();
    ProtobufType.Value a =
        type.snapshot(
            DynamicMessage.newBuilder(base)
                .setField(base.findFieldByName("d"), Double.NaN)
                .build());
    ProtobufType.Value b =
        type.snapshot(
            DynamicMessage.newBuilder(base)
                .setField(base.findFieldByName("d"), Double.NaN)
                .build());
    ProtobufType.Value x =
        type.snapshot(
            DynamicMessage.newBuilder(base).setField(base.findFieldByName("d"), 1.0).build());
    var bindings = Map.<String, Object>of("a", a, "b", b, "x", x);

    // distinct must not collapse NaN-bearing messages (a != b under CEL).
    assertEquals(2L, env.compile("[a, b].distinct().size()").evaluate(bindings));
    assertEquals(2L, env.compile("[b, a].distinct().size()").evaluate(bindings));
    assertEquals(3L, env.compile("[a, b, x].distinct().size()").evaluate(bindings));
    // distinct removes genuine duplicates (non-NaN equal messages).
    assertEquals(1L, env.compile("[x, x].distinct().size()").evaluate(bindings));
    // NaN message is not equal to itself under CEL, so even [a, a] keeps both.
    assertEquals(2L, env.compile("[a, a].distinct().size()").evaluate(bindings));
    // map + distinct round-trip still dedupes non-NaN, keeps NaN.
    assertEquals(2L, env.compile("[a, b].map(m, m).distinct().size()").evaluate(bindings));
    assertEquals(1L, env.compile("[x, x].map(m, m).distinct().size()").evaluate(bindings));
  }

  @Test
  public void listEqualityAgreesWithElementEqualityForNanMessages() throws Exception {
    Descriptor base = baseDescriptor();
    ProtobufType type = new ProtobufType(base);
    Environment env =
        type.register(Cel.newBuilder())
            .variable("a", CelType.of(type.name()))
            .variable("b", CelType.of(type.name()))
            .variable("x", CelType.of(type.name()))
            .build();
    ProtobufType.Value a =
        type.snapshot(
            DynamicMessage.newBuilder(base)
                .setField(base.findFieldByName("d"), Double.NaN)
                .build());
    ProtobufType.Value b =
        type.snapshot(
            DynamicMessage.newBuilder(base)
                .setField(base.findFieldByName("d"), Double.NaN)
                .build());
    ProtobufType.Value x =
        type.snapshot(
            DynamicMessage.newBuilder(base).setField(base.findFieldByName("d"), 1.0).build());
    var bindings = Map.<String, Object>of("a", a, "b", b, "x", x);

    // [a] == [a] must be false because a == a is false (NaN element).
    assertFalse(env.compile("[a] == [a]").test(bindings));
    assertFalse(env.compile("[a] == [b]").test(bindings));
    assertTrue(env.compile("[a] != [a]").test(bindings));
    // Non-NaN element lists compare equal when elements agree.
    assertTrue(env.compile("[x] == [x]").test(bindings));
    assertFalse(env.compile("[x] != [x]").test(bindings));
    // Mixed lists disagree when any element pair disagrees.
    assertFalse(env.compile("[a, x] == [a, x]").test(bindings));
    assertTrue(env.compile("[x, x] == [x, x]").test(bindings));
    // Size mismatch is still unequal.
    assertFalse(env.compile("[a] == []").test(bindings));
    assertFalse(env.compile("[a] == [a, a]").test(bindings));
    // Map equality over NaN-valued message entries also uses adapter equality.
    assertFalse(env.compile("{'k': a} == {'k': a}").test(bindings));
    assertTrue(env.compile("{'k': x} == {'k': x}").test(bindings));
  }

  @Test
  public void nestedMessagesWithNanAgreeAcrossEqualityAndMembership() throws Exception {
    Descriptor inner = innerDescriptor();
    Descriptor wrapper = wrapperDescriptor(inner);
    ProtobufType type = new ProtobufType(wrapper);
    Environment env =
        type.register(Cel.newBuilder())
            .variable("a", CelType.of(type.name()))
            .variable("b", CelType.of(type.name()))
            .variable("x", CelType.of(type.name()))
            .build();
    ProtobufType.Value a =
        type.snapshot(
            DynamicMessage.newBuilder(wrapper)
                .setField(
                    wrapper.findFieldByName("inner"),
                    DynamicMessage.newBuilder(inner)
                        .setField(inner.findFieldByName("d"), Double.NaN)
                        .build())
                .build());
    ProtobufType.Value b =
        type.snapshot(
            DynamicMessage.newBuilder(wrapper)
                .setField(
                    wrapper.findFieldByName("inner"),
                    DynamicMessage.newBuilder(inner)
                        .setField(inner.findFieldByName("d"), Double.NaN)
                        .build())
                .build());
    ProtobufType.Value x =
        type.snapshot(
            DynamicMessage.newBuilder(wrapper)
                .setField(
                    wrapper.findFieldByName("inner"),
                    DynamicMessage.newBuilder(inner)
                        .setField(inner.findFieldByName("d"), 1.0)
                        .build())
                .build());
    assertArrayEquals(a.toBytes().toByteArray(), b.toBytes().toByteArray());
    var bindings = Map.<String, Object>of("a", a, "b", b, "x", x);

    // Nested NaN: == is false (reflexive walks into the nested message).
    assertFalse(env.compile("a == b").test(bindings));
    assertFalse(env.compile("a == a").test(bindings));
    assertTrue(env.compile("a != b").test(bindings));
    // in over lists must agree with ==.
    assertFalse(env.compile("a in [b]").test(bindings));
    assertFalse(env.compile("a in [a]").test(bindings));
    assertFalse(env.compile("b in [a]").test(bindings));
    // Non-NaN nested control.
    assertTrue(env.compile("x == x").test(bindings));
    assertTrue(env.compile("x in [x]").test(bindings));
    // distinct keeps NaN-bearing nested messages.
    assertEquals(2L, env.compile("[a, b].distinct().size()").evaluate(bindings));
    assertEquals(1L, env.compile("[x, x].distinct().size()").evaluate(bindings));
    // List equality over nested-NaN messages.
    assertFalse(env.compile("[a] == [a]").test(bindings));
    assertTrue(env.compile("[x] == [x]").test(bindings));
  }

  @Test
  public void floatNanBehavesIdenticallyToDoubleNan() throws Exception {
    Descriptor base = floatDescriptor();
    ProtobufType type = new ProtobufType(base);
    Environment env =
        type.register(Cel.newBuilder())
            .variable("a", CelType.of(type.name()))
            .variable("b", CelType.of(type.name()))
            .build();
    ProtobufType.Value a =
        type.snapshot(
            DynamicMessage.newBuilder(base).setField(base.findFieldByName("f"), Float.NaN).build());
    ProtobufType.Value b =
        type.snapshot(
            DynamicMessage.newBuilder(base).setField(base.findFieldByName("f"), Float.NaN).build());
    var bindings = Map.<String, Object>of("a", a, "b", b);

    assertFalse(env.compile("a == b").test(bindings));
    assertFalse(env.compile("a in [b]").test(bindings));
    assertFalse(env.compile("a in [a]").test(bindings));
    assertEquals(2L, env.compile("[a, b].distinct().size()").evaluate(bindings));
  }

  @Test
  public void nonNanMessagesRetainMembershipDistinctAndEquality() throws Exception {
    Descriptor base = baseDescriptor();
    ProtobufType type = new ProtobufType(base);
    Environment env =
        type.register(Cel.newBuilder())
            .variable("p", CelType.of(type.name()))
            .variable("q", CelType.of(type.name()))
            .variable("r", CelType.of(type.name()))
            .build();
    ProtobufType.Value p =
        type.snapshot(
            DynamicMessage.newBuilder(base).setField(base.findFieldByName("d"), 1.0).build());
    ProtobufType.Value q =
        type.snapshot(
            DynamicMessage.newBuilder(base).setField(base.findFieldByName("d"), 1.0).build());
    ProtobufType.Value r =
        type.snapshot(
            DynamicMessage.newBuilder(base).setField(base.findFieldByName("d"), 2.0).build());
    var bindings = Map.<String, Object>of("p", p, "q", q, "r", r);

    // Equal non-NaN messages compare and contain as expected.
    assertTrue(env.compile("p == q").test(bindings));
    assertTrue(env.compile("p in [q]").test(bindings));
    assertTrue(env.compile("q in [p]").test(bindings));
    assertEquals(1L, env.compile("[p, q].distinct().size()").evaluate(bindings));
    assertTrue(env.compile("[p] == [q]").test(bindings));
    // Distinct values are kept.
    assertFalse(env.compile("p == r").test(bindings));
    assertFalse(env.compile("p in [r]").test(bindings));
    assertEquals(2L, env.compile("[p, r].distinct().size()").evaluate(bindings));
    assertFalse(env.compile("[p] == [r]").test(bindings));
    // in over a list with a matching element at a non-leading position.
    assertTrue(env.compile("r in [p, r]").test(bindings));
    assertFalse(env.compile("r in [p, q]").test(bindings));
  }

  @Test
  public void hostValuesEqualListAndMapBranchesRemainCovered() {
    // == over lists/maps now routes through Functions.celEqual, so Values.equal's list/map
    // recursion is only reached by host equality callers; pin the unequal-element, unequal-value
    // and missing-key branches so coverage stays above the floor after that rerouting.
    assertFalse(Values.equal(List.of(1L, 2L, 3L), List.of(1L, 4L, 3L)));
    assertTrue(Values.equal(List.of(1L, 2L), List.of(1L, 2L)));
    assertFalse(Values.equal(Map.of("k", 1L), Map.of("k", 2L)));
    assertFalse(Values.equal(Map.of("k", 1L), Map.of("other", 1L)));
    assertTrue(Values.equal(Map.of("k", 1L), Map.of("k", 1L)));
  }

  private static Descriptor baseDescriptor() throws Exception {
    return FileDescriptor.buildFrom(
            FileDescriptorProto.newBuilder()
                .setName("nan_membership.proto")
                .setPackage("test")
                .setSyntax("proto2")
                .addMessageType(
                    DescriptorProto.newBuilder()
                        .setName("NanMsg")
                        .addField(
                            FieldDescriptorProto.newBuilder()
                                .setName("d")
                                .setNumber(1)
                                .setType(FieldDescriptorProto.Type.TYPE_DOUBLE)
                                .setLabel(FieldDescriptorProto.Label.LABEL_OPTIONAL)))
                .build(),
            new FileDescriptor[] {})
        .findMessageTypeByName("NanMsg");
  }

  private static Descriptor floatDescriptor() throws Exception {
    return FileDescriptor.buildFrom(
            FileDescriptorProto.newBuilder()
                .setName("nan_float.proto")
                .setPackage("test")
                .setSyntax("proto2")
                .addMessageType(
                    DescriptorProto.newBuilder()
                        .setName("NanFloat")
                        .addField(
                            FieldDescriptorProto.newBuilder()
                                .setName("f")
                                .setNumber(1)
                                .setType(FieldDescriptorProto.Type.TYPE_FLOAT)
                                .setLabel(FieldDescriptorProto.Label.LABEL_OPTIONAL)))
                .build(),
            new FileDescriptor[] {})
        .findMessageTypeByName("NanFloat");
  }

  private static Descriptor innerDescriptor() throws Exception {
    return FileDescriptor.buildFrom(
            FileDescriptorProto.newBuilder()
                .setName("nan_inner.proto")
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
                .setName("nan_wrapper.proto")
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
                                .setLabel(FieldDescriptorProto.Label.LABEL_OPTIONAL)))
                .build(),
            new FileDescriptor[] {inner.getFile()})
        .findMessageTypeByName("Wrapper");
  }
}
