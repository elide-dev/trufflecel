package dev.trufflecel;

import static org.junit.Assert.*;

import java.util.*;
import org.junit.Test;

/**
 * Regression test for host-function dispatch over registered POJO snapshot values through the
 * single-global convenience {@code function(name, arguments, result, implementation)} API.
 *
 * <p>{@link Values#type} must classify a {@link PojoType.Value} by its carried registered type name
 * (mirroring {@code PojoType.valueType}), so the single-global dispatch path ({@code
 * Functions.accepting}) matches a binding whose parameter declares that registered object type.
 * Before the fix a registered POJO snapshot reported {@code dyn}, which {@code accepting} remapped
 * to {@code "@unregistered"}; no concrete declared object type accepts that, so a checked call such
 * as {@code describe(user)} compiled cleanly but threw {@code NO_OVERLOAD} at evaluation.
 *
 * <p>The explicit-overload-id (6-arg) API dispatches through {@link FunctionOverloads#select},
 * which already refines arguments through the registered adapters, so it is included here as a
 * control that was never affected.
 */
public class PojoSnapshotHostFunctionReproTest {

  /** A {@code describe(example.User) -> string} host implementation returning the carried type. */
  private static Object describe(List<Object> args) {
    return "user:" + ((PojoType.Value) args.get(0)).typeName();
  }

  private static PojoType.Value userSnapshot() {
    PojoFixtures.User original =
        new PojoFixtures.User(
            42, List.of(), Map.of(), PojoFixtures.State.ACTIVE, new byte[] {1, 2}, null);
    return PojoFixtures_UserCel.INSTANCE.snapshot(original);
  }

  /** Convenience (4-arg) API: single-global binding, so {@code customOverloads} is false. */
  private static Environment convenienceEnv() {
    return PojoFixtures_AddressCel.INSTANCE
        .register(PojoFixtures_UserCel.INSTANCE.register(Cel.newBuilder()))
        .variable("u", CelType.of(PojoFixtures_UserCel.INSTANCE.name()))
        .function(
            "describe",
            List.of(CelType.of(PojoFixtures_UserCel.INSTANCE.name())),
            CelType.STRING,
            PojoSnapshotHostFunctionReproTest::describe)
        .build();
  }

  /** Explicit-overload-id (6-arg) API: {@code customOverloads} is true; control path. */
  private static Environment explicitOverloadEnv() {
    return PojoFixtures_AddressCel.INSTANCE
        .register(PojoFixtures_UserCel.INSTANCE.register(Cel.newBuilder()))
        .variable("u", CelType.of(PojoFixtures_UserCel.INSTANCE.name()))
        .function(
            "describe",
            "describe_user",
            false,
            List.of(CelType.of(PojoFixtures_UserCel.INSTANCE.name())),
            CelType.STRING,
            PojoSnapshotHostFunctionReproTest::describe)
        .build();
  }

  @Test
  public void valuesTypeClassifiesPojoSnapshotByRegisteredTypeName() {
    assertEquals(CelType.of(PojoFixtures_UserCel.INSTANCE.name()), Values.type(userSnapshot()));
  }

  @Test
  public void convenienceApiDispatchesPojoSnapshotChecked() {
    // Before the fix this threw NO_OVERLOAD even though the checker accepted the call.
    Environment env = convenienceEnv();
    Program program = env.compile("describe(u)");
    assertEquals("user:example.User", program.evaluate(Map.of("u", userSnapshot())));
  }

  @Test
  public void convenienceApiDispatchesPojoSnapshotUnchecked() {
    // Unchecked (parse-only) programs also take the single-global dispatch path.
    Environment env = convenienceEnv();
    Program program = env.parse("describe(u)");
    assertEquals("user:example.User", program.evaluate(Map.of("u", userSnapshot())));
  }

  @Test
  public void explicitOverloadIdDispatchesPojoSnapshotChecked() {
    // Control: the 6-arg overload-id API dispatches through FunctionOverloads.select, which
    // already refined the snapshot; it must keep working after the fix.
    Environment env = explicitOverloadEnv();
    Program program = env.compile("describe(u)");
    assertEquals("user:example.User", program.evaluate(Map.of("u", userSnapshot())));
  }

  @Test
  public void typeBuiltinStillReportsRegisteredPojoType() {
    Environment env = convenienceEnv();
    Program program = env.compile("type(u)");
    assertEquals(
        CelType.of(PojoFixtures_UserCel.INSTANCE.name()),
        program.evaluate(Map.of("u", userSnapshot())));
  }

  @Test
  public void mismatchedPojoTypeIsRejectedAtRuntime() {
    // An example.Address snapshot must not match a binding that declares example.User; before
    // and after the fix the snapshot carries example.Address, which example.User does not accept.
    Environment env = convenienceEnv();
    Program program = env.parse("describe(u)");
    PojoType.Value address =
        PojoFixtures_AddressCel.INSTANCE.snapshot(new PojoFixtures.Address(123, "Main"));
    var inputs = Map.of("u", address);
    CelException error = assertThrows(CelException.class, () -> program.evaluate(inputs));
    assertEquals(CelException.Code.NO_OVERLOAD, error.code());
  }

  @Test
  public void opaqueUnregisteredObjectStillReportsNoOverload() {
    // Regression guard: a genuinely unregistered host object still reports dyn and is remapped
    // to @unregistered, so it can never match a binding declaring a concrete registered object
    // type. (Mirrors the contract pinned by HostOverloadAdapterTest for the dyn remap.)
    Object opaque = new Object();
    assertEquals(CelType.DYN, Values.type(opaque));
    Environment env = convenienceEnv();
    Program program = env.parse("describe(u)");
    var inputs = Map.of("u", opaque);
    CelException error = assertThrows(CelException.class, () -> program.evaluate(inputs));
    assertEquals(CelException.Code.NO_OVERLOAD, error.code());
  }
}
