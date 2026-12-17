package dev.trufflecel;

import static org.junit.Assert.*;

import com.google.protobuf.DescriptorProtos.*;
import com.google.protobuf.Descriptors.Descriptor;
import com.google.protobuf.Descriptors.FieldDescriptor;
import com.google.protobuf.Descriptors.FileDescriptor;
import com.google.protobuf.DynamicMessage;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.Test;

/**
 * Regression test for {@code proto.hasExt(...)} on an unset protobuf2 extension under partial
 * evaluation with a declared unknown pattern overlapping the extension's attribute path.
 *
 * <p>The {@code extensionSelect} branch of {@code ExprNode.selectValue} previously returned a
 * definitive {@code false} for a missing extension without consulting {@link
 * EvalContext#unknownPresence}, unlike the map branch (fixed by #260) and the typed field-read fast
 * path and generic {@link ObjectType} presence branch (fixed by #333). Under resolve-and-retry, a
 * failed presence test is only definitive when the queried path is resolved or no declared unknown
 * pattern overlaps it; {@code proto.hasExt(m, ext.ext_x)} with a pattern overlapping {@code
 * m['.ext.ext_x']} therefore yields an {@link Unknown} so a legal resolution of the extension can
 * still flip the answer from {@code false} to {@code true}.
 */
// jspecify is not yet a dependency (dev.trufflecel is not @NullMarked package-by-package;
// see docs/TRUFFLECHECK_BASELINE.md), so this top-level test class is not @NullMarked.
@SuppressWarnings("RequireExplicitNullMarking")
public class ProtoHasExtPartialReproTest {

  // A deep wildcard pattern that intersects the one-hop extension path m['.ext.ext_x'] (the
  // wildcard matches the extension qualifier at hop 0), mirroring the map/object-field repro.
  private static final AttributePattern EXT_OVERLAP =
      AttributePattern.of("m").wildcard().qualify("count");

  // A sibling pattern disjoint from the extension path: m other count never overlaps
  // m['.ext.ext_x'].
  private static final AttributePattern EXT_DISJOINT =
      AttributePattern.of("m").qualify("other").qualify("count");

  /** proto2 {@code ext.Base} with an extension range and a single int32 extension {@code ext_x}. */
  private static Descriptor baseDescriptor() throws Exception {
    var file =
        FileDescriptorProto.newBuilder()
            .setName("protohas_ext.proto")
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
                    .addExtensionRange(
                        DescriptorProto.ExtensionRange.newBuilder().setStart(100).setEnd(1000)))
            .addExtension(
                FieldDescriptorProto.newBuilder()
                    .setName("ext_x")
                    .setNumber(100)
                    .setExtendee(".ext.Base")
                    .setType(FieldDescriptorProto.Type.TYPE_INT32)
                    .setLabel(FieldDescriptorProto.Label.LABEL_OPTIONAL));
    return FileDescriptor.buildFrom(file.build(), new FileDescriptor[] {})
        .findMessageTypeByName("Base");
  }

  private static Environment environment(ProtobufType type) {
    return type.register(Cel.newBuilder().container("ext"))
        .variable("m", CelType.of(type.name()))
        .evaluationBudget(1000)
        .build();
  }

  private static ProtobufType.Value snapshot(ProtobufType type, Descriptor base, int extValue) {
    FieldDescriptor extX = base.getFile().findExtensionByName("ext_x");
    var builder = DynamicMessage.newBuilder(base);
    if (extValue != 0) builder.setField(extX, extValue);
    return type.snapshot(builder.build());
  }

  /**
   * {@code proto.hasExt(m, ext.ext_x)} on a message with the extension unset under the overlapping
   * pattern {@code m.*.count} yields an {@link Unknown} (not a terminal {@code false}), matching
   * the extension-select presence contract that the map and object-field branches already follow.
   */
  @Test
  public void hasExtOnUnsetExtensionWithOverlappingPatternYieldsUnknownInsteadOfFalse()
      throws Exception {
    Descriptor base = baseDescriptor();
    var type = new ProtobufType(base, List.of(base.getFile().findExtensionByName("ext_x")));
    var env = environment(type);
    var value = snapshot(type, base, 0);
    var activation = PartialActivation.of(Map.of("m", value), EXT_OVERLAP);

    var direct = env.compile("proto.hasExt(m, ext.ext_x)").partialEvaluate(activation);
    assertNull(direct.error());
    assertEquals(Unknown.of("m['.ext.ext_x']"), direct.value());
    assertFalse(direct.isComplete());
    assertEquals(Set.of("m['.ext.ext_x']"), direct.unknownAttributes());
  }

  /**
   * Parity with the non-presence read: {@code proto.getExt(m, ext.ext_x)} on the same activation
   * yields the same {@link Unknown} via the {@code ctx.consume} path, so {@code hasExt} and {@code
   * getExt} agree on the unset extension under an overlapping pattern.
   */
  @Test
  public void hasExtParityWithGetExtOnSameActivation() throws Exception {
    Descriptor base = baseDescriptor();
    var type = new ProtobufType(base, List.of(base.getFile().findExtensionByName("ext_x")));
    var env = environment(type);
    var value = snapshot(type, base, 0);
    var activation = PartialActivation.of(Map.of("m", value), EXT_OVERLAP);

    var getExt = env.compile("proto.getExt(m, ext.ext_x)").partialEvaluate(activation);
    assertNull(getExt.error());
    assertEquals(Unknown.of("m['.ext.ext_x']"), getExt.value());
    assertFalse(getExt.isComplete());

    // hasExt and getExt must agree on the unset extension under the overlapping pattern: both
    // yield an Unknown for m['.ext.ext_x'] so a resolution can re-evaluate either.
    var hasExt = env.compile("proto.hasExt(m, ext.ext_x)").partialEvaluate(activation);
    assertEquals(getExt.value(), hasExt.value());
    assertEquals(getExt.isComplete(), hasExt.isComplete());
    assertEquals(getExt.unknownAttributes(), hasExt.unknownAttributes());
  }

  /**
   * A present extension returns a definitive {@code true} under partial evaluation: the fix only
   * consults {@code unknownPresence} on a failed presence test, so set extensions are unaffected.
   */
  @Test
  public void hasExtOnSetExtensionStaysDefinitiveTrueUnderPartialEvaluation() throws Exception {
    Descriptor base = baseDescriptor();
    var type = new ProtobufType(base, List.of(base.getFile().findExtensionByName("ext_x")));
    var env = environment(type);
    var value = snapshot(type, base, 5);
    var activation = PartialActivation.of(Map.of("m", value), EXT_OVERLAP);

    var direct = env.compile("proto.hasExt(m, ext.ext_x)").partialEvaluate(activation);
    assertNull(direct.error());
    assertEquals(true, direct.value());
    assertTrue(direct.isComplete());
    assertEquals(Set.of(), direct.unknownAttributes());

    // The fix consults unknownPresence only on a failed presence test, so a set extension's
    // hasExt stays definitive true. getExt, by contrast, reads the value and ctx.consume converts
    // it to an Unknown under the overlapping pattern (a resolution could still change it).
    var getExt = env.compile("proto.getExt(m, ext.ext_x)").partialEvaluate(activation);
    assertNull(getExt.error());
    assertTrue(getExt.value() instanceof Unknown);
    assertFalse(getExt.isComplete());
  }

  /**
   * A failed presence test whose path does not overlap the declared pattern stays a definitive
   * {@code false}: the fix does not surface spurious unknowns for disjoint paths.
   */
  @Test
  public void hasExtOnUnsetExtensionWithDisjointPatternKeepsDefinitiveFalse() throws Exception {
    Descriptor base = baseDescriptor();
    var type = new ProtobufType(base, List.of(base.getFile().findExtensionByName("ext_x")));
    var env = environment(type);
    var value = snapshot(type, base, 0);
    var activation = PartialActivation.of(Map.of("m", value), EXT_DISJOINT);

    var direct = env.compile("proto.hasExt(m, ext.ext_x)").partialEvaluate(activation);
    assertNull(direct.error());
    assertEquals(false, direct.value());
    assertTrue(direct.isComplete());
    assertEquals(Set.of(), direct.unknownAttributes());

    // getExt on a disjoint, unset extension is a definitive default value (0), not an Unknown.
    var getExt = env.compile("proto.getExt(m, ext.ext_x)").partialEvaluate(activation);
    assertNull(getExt.error());
    assertEquals(0L, getExt.value());
    assertTrue(getExt.isComplete());
  }

  /**
   * The {@code &&}-guarded read no longer short-circuits to a terminal {@code false}: the right
   * operand runs and the merged unknowns drive the resolve-and-retry loop.
   */
  @Test
  public void guardedConjunctionDoesNotShortCircuitToTerminalFalse() throws Exception {
    Descriptor base = baseDescriptor();
    var type = new ProtobufType(base, List.of(base.getFile().findExtensionByName("ext_x")));
    var env = environment(type);
    var value = snapshot(type, base, 0);
    var activation = PartialActivation.of(Map.of("m", value), EXT_OVERLAP);

    var guarded =
        env.compile("proto.hasExt(m, ext.ext_x) && proto.getExt(m, ext.ext_x) > 1")
            .partialEvaluate(activation);
    assertNull(guarded.error());
    assertTrue(guarded.value() instanceof Unknown);
    assertFalse(guarded.isComplete());
    var unknowns = guarded.unknownAttributes();
    assertTrue(
        "expected m['.ext.ext_x'] among unknowns: " + unknowns,
        unknowns.contains("m['.ext.ext_x']"));
  }

  /**
   * Plain (non-partial) evaluation is unchanged: {@code unknownPresence} declines outside partial
   * evaluation, so an unset extension returns a definitive {@code false} and a set extension a
   * definitive {@code true} via {@code .test()}.
   */
  @Test
  public void plainEvaluationIsUnchangedByPartialEvalGuard() throws Exception {
    Descriptor base = baseDescriptor();
    var type = new ProtobufType(base, List.of(base.getFile().findExtensionByName("ext_x")));
    var env = environment(type);
    var unset = snapshot(type, base, 0);
    var set = snapshot(type, base, 5);

    assertFalse(env.compile("proto.hasExt(m, ext.ext_x)").test(Map.of("m", unset)));
    assertTrue(env.compile("proto.hasExt(m, ext.ext_x)").test(Map.of("m", set)));
  }

  /**
   * End-to-end resolve-and-retry: the bug report's core scenario. The first partial eval yields an
   * {@link Unknown} (incomplete) for the unset extension under the overlapping pattern; supplying
   * the extension via {@link PartialResult#advanceEvaluation} re-evaluates and flips the answer to
   * a definitive {@code true}, so retry logic no longer stops early at a wrong {@code false}.
   */
  @Test
  public void resolveAndRetryFlipsUnknownToTrue() throws Exception {
    Descriptor base = baseDescriptor();
    var type = new ProtobufType(base, List.of(base.getFile().findExtensionByName("ext_x")));
    var env = environment(type);
    var value = snapshot(type, base, 0);
    var activation = PartialActivation.of(Map.of("m", value), EXT_OVERLAP);

    var first = env.compile("proto.hasExt(m, ext.ext_x)").partialEvaluate(activation);
    assertNull(first.error());
    assertEquals(Unknown.of("m['.ext.ext_x']"), first.value());
    assertFalse(first.isComplete());

    // Supply the extension value at its attribute path and re-evaluate: presence flips to true.
    var resolved = first.advanceEvaluation(Map.of(Attribute.of("m").qualify(".ext.ext_x"), 5L));
    assertNull(resolved.error());
    assertEquals(true, resolved.value());
    assertTrue(resolved.isComplete());
    assertEquals(Set.of(), resolved.unknownAttributes());
  }
}
