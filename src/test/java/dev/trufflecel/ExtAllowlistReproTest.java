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
 * Regression test for the {@code allowedFunctions} bypass on {@code proto.getExt} via imported
 * ASTs. A {@code SELECT} node carrying the {@code extensionSelect} flag (the desugared form of
 * {@code proto.getExt(msg, ext, name)}) is rechecked on the Checker-only path ({@link
 * Ast#prepare}/{@link Ast#compile} of an existing tree), where the parser's parse-time allowlist
 * gate never runs.
 *
 * <p>The {@code extensionSelect} flag is also set on the {@code SELECT} child of a {@code has}
 * macro produced by {@code proto.hasExt}; that child is a presence-test operand, not a value read,
 * so the Checker rechecks it with {@code hasExtTarget} set and must not gate it as {@code
 * proto.getExt}. The {@code proto.hasExt} gate stays on the MACRO arm. This test uses the proto2
 * {@code ext.Base} descriptor with a single {@code int32} extension {@code ext_x}, mirroring {@code
 * ProtoHasExtPartialReproTest}.
 */
// jspecify is not yet a dependency (dev.trufflecel is not @NullMarked package-by-package;
// see docs/TRUFFLECHECK_BASELINE.md), so this top-level test class is not @NullMarked.
@SuppressWarnings("RequireExplicitNullMarking")
public class ExtAllowlistReproTest {

  /** proto2 {@code ext.Base} with an extension range and a single int32 extension {@code ext_x}. */
  private static Descriptor baseDescriptor() throws Exception {
    var file =
        FileDescriptorProto.newBuilder()
            .setName("ext_allowlist.proto")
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

  /** Restricted: only {@code proto.hasExt} is allowed; {@code protos} is enabled. */
  private static Environment hasExtOnly(ProtobufType type) {
    // libraries(Map.of("protos", 0)) keeps the library-version gate satisfied (required version
    // is 0), so the library() call on the extensionSelect branch passes; the allowlist gate is the
    // only thing that can reject proto.getExt.
    return type.register(Cel.newBuilder().container("ext").libraries(Map.of("protos", 0)))
        .variable("m", CelType.of(type.name()))
        .evaluationBudget(1000)
        .allowedFunctions(Set.of("proto.hasExt"))
        .build();
  }

  /** Permits only {@code proto.getExt}: the positive control for the getExt gate. */
  private static Environment getExtOnly(ProtobufType type) {
    return type.register(Cel.newBuilder().container("ext").libraries(Map.of("protos", 0)))
        .variable("m", CelType.of(type.name()))
        .evaluationBudget(1000)
        .allowedFunctions(Set.of("proto.getExt"))
        .build();
  }

  private static ProtobufType.Value snapshot(ProtobufType type, Descriptor base, int extValue) {
    FieldDescriptor extX = base.getFile().findExtensionByName("ext_x");
    var builder = DynamicMessage.newBuilder(base);
    if (extValue != 0) builder.setField(extX, extValue);
    return type.snapshot(builder.build());
  }

  /**
   * An {@code Ast} parsed in a permissive environment then rechecked (compiled) in a restricted one
   * must be blocked. Before the fix this compiled and evaluated, reading the disallowed extension
   * field — the {@code allowedFunctions} bypass on the Checker-only recheck path.
   */
  @Test
  public void importedGetExtIsBlockedWhenProtoGetExtDisallowed() throws Exception {
    Descriptor base = baseDescriptor();
    var type = new ProtobufType(base, List.of(base.getFile().findExtensionByName("ext_x")));
    var permissive =
        type.register(Cel.newBuilder().container("ext").libraries(Map.of("protos", 0)))
            .variable("m", CelType.of(type.name()))
            .evaluationBudget(1000)
            .build();
    var ast = Ast.parse(permissive, "proto.getExt(m, ext.ext_x)");
    var restricted = hasExtOnly(type);
    var error = assertThrows(CelException.class, () -> ast.compile(restricted));
    assertEquals(CelException.Code.UNDECLARED, error.code());
    assertTrue(error.offset() >= 0);
  }

  /**
   * {@code Ast.Node} is a public record carrying the {@code extensionSelect} flag, and {@link
   * Ast#of}/{@link Ast#compile} are public, so a hand-built {@code SELECT} tree compiles directly
   * in the restricted environment — no permissive environment is needed. The allowlist gate must
   * fire before any type resolution.
   */
  @Test
  public void handBuiltExtensionSelectIsBlockedWhenProtoGetExtDisallowed() throws Exception {
    Descriptor base = baseDescriptor();
    var type = new ProtobufType(base, List.of(base.getFile().findExtensionByName("ext_x")));
    var select =
        new Ast.Node(
            0,
            Ast.Kind.SELECT,
            "ext.ext_x",
            Boolean.FALSE,
            List.of(Ast.Node.identifier("m")),
            false,
            -1,
            true,
            null);
    var restricted = hasExtOnly(type);
    var ast = Ast.of(select);
    var error = assertThrows(CelException.class, () -> ast.compile(restricted));
    assertEquals(CelException.Code.UNDECLARED, error.code());
  }

  /**
   * The {@code has} macro's extensionSelect child is a presence-test operand, not a value read, so
   * it must not be gated as {@code proto.getExt}. An environment that permits {@code proto.hasExt}
   * but not {@code proto.getExt} still accepts and evaluates an imported {@code proto.hasExt} AST.
   * This is the regression guard for the {@code hasExtTarget} flag: a naive {@code name()} gate
   * without it would break {@code proto.hasExt}.
   */
  @Test
  public void importedHasExtCompilesAndEvaluatesWhenProtoGetExtDisallowed() throws Exception {
    Descriptor base = baseDescriptor();
    var type = new ProtobufType(base, List.of(base.getFile().findExtensionByName("ext_x")));
    var permissive =
        type.register(Cel.newBuilder().container("ext").libraries(Map.of("protos", 0)))
            .variable("m", CelType.of(type.name()))
            .evaluationBudget(1000)
            .build();
    var ast = Ast.parse(permissive, "proto.hasExt(m, ext.ext_x)");
    var value = snapshot(type, base, 5);
    assertEquals(true, ast.compile(hasExtOnly(type)).evaluate(Map.of("m", value)));
  }

  /**
   * When {@code proto.getExt} is permitted, an imported AST rechecks and evaluates, returning the
   * extension value (5 when set). Confirms the fix does not spuriously reject allowed reads.
   */
  @Test
  public void importedGetExtCompilesAndEvaluatesWhenAllowed() throws Exception {
    Descriptor base = baseDescriptor();
    var type = new ProtobufType(base, List.of(base.getFile().findExtensionByName("ext_x")));
    var permissive =
        type.register(Cel.newBuilder().container("ext").libraries(Map.of("protos", 0)))
            .variable("m", CelType.of(type.name()))
            .evaluationBudget(1000)
            .build();
    var ast = Ast.parse(permissive, "proto.getExt(m, ext.ext_x)");
    var value = snapshot(type, base, 5);
    assertEquals(5L, ast.compile(getExtOnly(type)).evaluate(Map.of("m", value)));
  }
}
