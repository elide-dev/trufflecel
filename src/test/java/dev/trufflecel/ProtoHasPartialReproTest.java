package dev.trufflecel;

import static org.junit.Assert.*;

import com.google.protobuf.DescriptorProtos.*;
import com.google.protobuf.Descriptors.Descriptor;
import com.google.protobuf.Descriptors.FileDescriptor;
import java.util.Map;
import java.util.Set;
import org.junit.Test;

/**
 * Regression test for {@code has()} on protobuf/object message fields under partial evaluation with
 * a declared unknown pattern strictly deeper than the queried path.
 *
 * <p>The typed field-read fast path in {@code ExprNode.select} and the in-schema case of the
 * generic {@link ObjectType} presence branch in {@code selectValue} previously returned a
 * definitive {@code false} without consulting {@link EvalContext#unknownPresence}, breaking parity
 * with both the plain read (which yields {@link Unknown} for overlapping deep patterns) and the map
 * presence branch (fixed by #260). Under resolve-and-retry, a failed presence test is only
 * definitive when the queried path is resolved or no declared unknown pattern overlaps it; {@code
 * has(msg.child)} with pattern {@code msg.child.count} therefore yields {@link Unknown} so a legal
 * resolution of {@code msg.child} can still flip the answer from {@code false} to {@code true}.
 */
// jspecify is not yet a dependency (dev.trufflecel is not @NullMarked package-by-package;
// see docs/TRUFFLECHECK_BASELINE.md), so this top-level test class is not @NullMarked.
@SuppressWarnings("RequireExplicitNullMarking")
public class ProtoHasPartialReproTest {

  private static final AttributePattern CHILD_COUNT =
      AttributePattern.of("p").qualify("child").qualify("count");

  /** Self-referential {@code Msg { int64 count; Msg child; }} compiled as a proto3 descriptor. */
  private static Descriptor descriptor() throws Exception {
    var msg =
        DescriptorProto.newBuilder()
            .setName("Msg")
            .addField(
                FieldDescriptorProto.newBuilder()
                    .setName("count")
                    .setNumber(1)
                    .setType(FieldDescriptorProto.Type.TYPE_INT64)
                    .setLabel(FieldDescriptorProto.Label.LABEL_OPTIONAL))
            .addField(
                FieldDescriptorProto.newBuilder()
                    .setName("child")
                    .setNumber(2)
                    .setType(FieldDescriptorProto.Type.TYPE_MESSAGE)
                    .setTypeName(".protohas.Msg")
                    .setLabel(FieldDescriptorProto.Label.LABEL_OPTIONAL));
    return FileDescriptor.buildFrom(
            FileDescriptorProto.newBuilder()
                .setName("protohas.proto")
                .setPackage("protohas")
                .setSyntax("proto3")
                .addMessageType(msg)
                .build(),
            new FileDescriptor[0])
        .findMessageTypeByName("Msg");
  }

  private static Environment environment(ProtobufType type) {
    return type.register(Cel.newBuilder())
        .variable("p", CelType.of(type.name()))
        .evaluationBudget(1000)
        .build();
  }

  /**
   * {@code has(p.child)} on a typed protobuf message with {@code child} unset under the deep
   * pattern {@code p.child.count} yields an {@link Unknown} (not a terminal {@code false}),
   * matching the plain read and the map presence branch. The typed field-read fast path is
   * exercised here.
   */
  @Test
  public void hasOnProtobufMessageFieldWithDeepPatternYieldsUnknownInsteadOfFalse()
      throws Exception {
    var type = new ProtobufType(descriptor());
    var env = environment(type);
    var value = type.construct(Map.of("count", 0L));
    var activation = PartialActivation.of(Map.of("p", value), CHILD_COUNT);

    var direct = env.compile("has(p.child)").partialEvaluate(activation);
    assertNull(direct.error());
    assertEquals(Unknown.of("p.child"), direct.value());
    assertFalse(direct.isComplete());
    assertEquals(Set.of("p.child"), direct.unknownAttributes());

    // Parity with the non-presence read on the same activation.
    assertEquals(Unknown.of("p.child"), env.compile("p.child").partialEvaluate(activation).value());
  }

  /**
   * The generic {@link ObjectType} presence branch (reached via {@code dyn()}) mirrors the typed
   * fast path: {@code has(dyn(p).child)} yields an {@link Unknown} for the deep pattern instead of
   * a definitive {@code false}.
   */
  @Test
  public void hasOnRuntimeObjectFieldWithDeepPatternYieldsUnknownInsteadOfFalse() throws Exception {
    var type = new ProtobufType(descriptor());
    var env = environment(type);
    var value = type.construct(Map.of("count", 0L));
    var activation = PartialActivation.of(Map.of("p", value), CHILD_COUNT);

    var dynHas = env.compile("has(dyn(p).child)").partialEvaluate(activation);
    assertNull(dynHas.error());
    assertEquals(Unknown.of("p.child"), dynHas.value());
    assertFalse(dynHas.isComplete());
    assertEquals(Set.of("p.child"), dynHas.unknownAttributes());
  }

  /**
   * The {@code &&}-guarded read no longer short-circuits to a terminal {@code false}: the right
   * operand runs and the merged unknowns drive the resolve-and-retry loop.
   */
  @Test
  public void guardedConjunctionDoesNotShortCircuitToTerminalFalse() throws Exception {
    var type = new ProtobufType(descriptor());
    var env = environment(type);
    var value = type.construct(Map.of("count", 0L));
    var activation = PartialActivation.of(Map.of("p", value), CHILD_COUNT);

    var guarded = env.compile("has(p.child) && p.child.count > 1").partialEvaluate(activation);
    assertNull(guarded.error());
    assertTrue(guarded.value() instanceof Unknown);
    assertFalse(guarded.isComplete());
    var unknowns = guarded.unknownAttributes();
    assertTrue(unknowns.contains("p.child"));
    assertTrue(unknowns.contains("p.child.count"));
  }

  /**
   * A present message field returns a definitive {@code true} under partial evaluation: the fix
   * only consults {@code unknownPresence} on a failed presence test, so set fields are unaffected.
   */
  @Test
  public void presentMessageFieldStaysDefinitiveTrueUnderPartialEvaluation() throws Exception {
    var type = new ProtobufType(descriptor());
    var env = environment(type);
    var child = type.construct(Map.of("count", 5L));
    var present = type.construct(Map.of("count", 0L, "child", child));
    var activation = PartialActivation.of(Map.of("p", present), CHILD_COUNT);

    var direct = env.compile("has(p.child)").partialEvaluate(activation);
    assertNull(direct.error());
    assertEquals(true, direct.value());
    assertTrue(direct.isComplete());
    assertEquals(Set.of(), direct.unknownAttributes());

    // dyn() presence branch agrees: a set field is definitive true before unknownPresence is
    // consulted.
    var dynHas = env.compile("has(dyn(p).child)").partialEvaluate(activation);
    assertEquals(true, dynHas.value());
    assertTrue(dynHas.isComplete());
  }

  /**
   * A failed presence test whose path does not overlap the declared pattern stays a definitive
   * {@code false}: the fix does not surface spurious unknowns for disjoint paths.
   */
  @Test
  public void disjointSiblingPatternKeepsDefinitiveFalse() throws Exception {
    var type = new ProtobufType(descriptor());
    var env = environment(type);
    var value = type.construct(Map.of("count", 0L));
    var activation =
        PartialActivation.of(
            Map.of("p", value), AttributePattern.of("p").qualify("other").qualify("count"));

    var direct = env.compile("has(p.child)").partialEvaluate(activation);
    assertNull(direct.error());
    assertEquals(false, direct.value());
    assertTrue(direct.isComplete());
    assertEquals(Set.of(), direct.unknownAttributes());

    // dyn() presence branch agrees.
    assertEquals(false, env.compile("has(dyn(p).child)").partialEvaluate(activation).value());
  }
}
