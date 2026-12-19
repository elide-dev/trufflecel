package dev.trufflecel;

import static org.junit.Assert.*;

import com.google.protobuf.*;
import com.google.protobuf.DescriptorProtos.*;
import com.google.protobuf.Descriptors.*;
import java.util.*;
import org.junit.Test;

/**
 * Regression test for host-function dispatch over registered protobuf message snapshot values
 * through the single-global convenience {@code function(name, arguments, result, implementation)}
 * API.
 *
 * <p>The root cause is the same as for POJO snapshots: {@link Values#type} did not classify a
 * {@code ProtobufType.Value}, so it reported {@code dyn} and the single-global dispatch path
 * ({@code Functions.accepting}) remapped it to {@code "@unregistered"}, which no concrete declared
 * message type accepts. A checked {@code describe(msg)} call compiled cleanly but threw {@code
 * NO_OVERLOAD} at evaluation. The fix classifies adapter-owned snapshot values in {@code
 * Values.type} by their carried registered type name, mirroring the multi-overload path's adapter
 * refinement in {@link FunctionOverloads#select}.
 */
public class ProtoHostFunctionOverloadTest {

  /** A {@code describe(test.Msg) -> string} host implementation returning the message type. */
  private static Object describe(List<Object> args) {
    return "proto:" + ((ProtobufType.Value) args.get(0)).typeName();
  }

  private static Descriptor msgDescriptor() throws Exception {
    return FileDescriptor.buildFrom(
            FileDescriptorProto.newBuilder()
                .setName("host_overload_msg.proto")
                .setPackage("test")
                .setSyntax("proto2")
                .addMessageType(
                    DescriptorProto.newBuilder()
                        .setName("Msg")
                        .addField(
                            FieldDescriptorProto.newBuilder()
                                .setName("id")
                                .setNumber(1)
                                .setType(FieldDescriptorProto.Type.TYPE_INT64)
                                .setLabel(FieldDescriptorProto.Label.LABEL_OPTIONAL)))
                .build(),
            new FileDescriptor[] {})
        .findMessageTypeByName("Msg");
  }

  private static ProtobufType.Value snapshot(Descriptor descriptor, long id) {
    return new ProtobufType(descriptor)
        .snapshot(
            DynamicMessage.newBuilder(descriptor)
                .setField(descriptor.findFieldByName("id"), id)
                .build());
  }

  /** Convenience (4-arg) API: single-global binding, so {@code customOverloads} is false. */
  private static Environment convenienceEnv(ProtobufType type) {
    return type.register(Cel.newBuilder())
        .variable("m", CelType.of(type.name()))
        .function(
            "describe",
            List.of(CelType.of(type.name())),
            CelType.STRING,
            ProtoHostFunctionOverloadTest::describe)
        .build();
  }

  /** Explicit-overload-id (6-arg) API: {@code customOverloads} is true; control path. */
  private static Environment explicitOverloadEnv(ProtobufType type) {
    return type.register(Cel.newBuilder())
        .variable("m", CelType.of(type.name()))
        .function(
            "describe",
            "describe_msg",
            false,
            List.of(CelType.of(type.name())),
            CelType.STRING,
            ProtoHostFunctionOverloadTest::describe)
        .build();
  }

  @Test
  public void valuesTypeClassifiesProtobufSnapshotByRegisteredTypeName() throws Exception {
    Descriptor descriptor = msgDescriptor();
    ProtobufType type = new ProtobufType(descriptor);
    assertEquals(CelType.of(type.name()), Values.type(snapshot(descriptor, 7L)));
  }

  @Test
  public void convenienceApiDispatchesProtobufSnapshotChecked() throws Exception {
    // Before the fix this threw NO_OVERLOAD even though the checker accepted the call.
    Descriptor descriptor = msgDescriptor();
    ProtobufType type = new ProtobufType(descriptor);
    Environment env = convenienceEnv(type);
    Program program = env.compile("describe(m)");
    assertEquals("proto:test.Msg", program.evaluate(Map.of("m", snapshot(descriptor, 7L))));
  }

  @Test
  public void convenienceApiDispatchesProtobufSnapshotUnchecked() throws Exception {
    // Unchecked (parse-only) programs also take the single-global dispatch path.
    Descriptor descriptor = msgDescriptor();
    ProtobufType type = new ProtobufType(descriptor);
    Environment env = convenienceEnv(type);
    Program program = env.parse("describe(m)");
    assertEquals("proto:test.Msg", program.evaluate(Map.of("m", snapshot(descriptor, 7L))));
  }

  @Test
  public void explicitOverloadIdDispatchesProtobufSnapshotChecked() throws Exception {
    // Control: the 6-arg overload-id API dispatches through FunctionOverloads.select, which
    // already refined the snapshot; it must keep working after the fix.
    Descriptor descriptor = msgDescriptor();
    ProtobufType type = new ProtobufType(descriptor);
    Environment env = explicitOverloadEnv(type);
    Program program = env.compile("describe(m)");
    assertEquals("proto:test.Msg", program.evaluate(Map.of("m", snapshot(descriptor, 7L))));
  }

  @Test
  public void nonMessageArgumentIsRejectedAtRuntime() throws Exception {
    // A plain string argument is not a ProtobufType.Value; it reports string, which a declared
    // message parameter does not accept, so dispatch fails with NO_OVERLOAD at runtime.
    Descriptor descriptor = msgDescriptor();
    ProtobufType type = new ProtobufType(descriptor);
    Environment env = convenienceEnv(type);
    Program program = env.parse("describe(m)");
    var inputs = Map.of("m", "not a message");
    CelException error = assertThrows(CelException.class, () -> program.evaluate(inputs));
    assertEquals(CelException.Code.NO_OVERLOAD, error.code());
  }
}
