package dev.trufflecel;

import static org.junit.Assert.*;

import com.google.protobuf.Message;
import java.util.List;
import java.util.Map;
import org.junit.Test;

/**
 * Regression coverage for the divergence where the {@link Checker} skipped constant-argument
 * adapter refinement for standard builtin names ({@link Optimizer#STANDARD}, {@code get*},
 * extension names), so a custom overload declared on a standard name whose signature matched a
 * constant argument via adapter refinement was invisible at check time while the runtime dispatched
 * it through {@link FunctionOverloads#select} (which refines every argument regardless of name).
 *
 * <p>The matched direction was untested before the fix: every standard-name test paired the name
 * with {@code int}-parameter overloads the registered adapter could never match, exercising only
 * the fallback direction the name gate was written for. These tests pin both directions for a
 * standard name: a custom overload that adapter-matches a constant binds at check time (the fix),
 * and an unmatched custom overload still falls back to the builtin (the gate's original rationale).
 * A non-standard name with identical declarations is the control that proves the asymmetry was the
 * gate's fault.
 */
public class StandardNameMatchReproTest {

  /** Adapter that treats any {@link String} as the {@code wrapped} runtime type. */
  private static ObjectType wrappedAdapter() {
    return new ObjectType() {
      @Override
      public String name() {
        return "wrapped";
      }

      @Override
      public Map<String, CelType> fields() {
        return Map.of();
      }

      @Override
      public Object construct(Map<String, Object> fields) {
        throw new UnsupportedOperationException("wrapped is not constructible");
      }

      @Override
      public Object get(Object value, String field) {
        throw new UnsupportedOperationException("wrapped has no fields");
      }

      @Override
      public boolean has(Object value, String field) {
        return false;
      }

      @Override
      public boolean accepts(Object value) {
        return value instanceof String;
      }
    };
  }

  /**
   * Two explicit-overload-id signatures on the standard name {@code size}: {@code size(int) -> int}
   * and {@code size(wrapped) -> string}. The explicit-overload-id form boxes {@code receiver} to a
   * non-null {@link Boolean}, so {@code customOverloads} is true and the runtime dispatches through
   * {@link FunctionOverloads#select}, which refines each argument through the {@code wrapped}
   * adapter before matching.
   */
  private static Environment.Builder standardSizeBuilder(Environment.Validation validation) {
    return Cel.newBuilder()
        .objectType(wrappedAdapter())
        .validation(validation)
        .function(
            "size",
            "size_int",
            false,
            List.of(CelType.INT),
            CelType.INT,
            args -> (Long) args.get(0) + 1)
        .function(
            "size",
            "size_wrapped",
            false,
            List.of(CelType.of("wrapped")),
            CelType.STRING,
            args -> "W:" + args.get(0));
  }

  @Test
  public void standardNameSizeConstantStringBindsAdapterOverloadAtCheckTimeAndRuntime() {
    var env = standardSizeBuilder(Environment.Validation.DEFERRED).build();
    Program program = env.compile("size('abc')");
    // Before the fix the checker refines 'abc' to `wrapped` for no name (size is standard), so the
    // custom size_wrapped signature never matched at check time and resultType fell through to the
    // builtin size(string) -> int. The runtime refined 'abc' to wrapped and dispatched
    // size_wrapped.
    assertEquals(CelType.STRING, program.resultType());
    Object result = program.evaluate();
    assertEquals("W:abc", result);
    assertTrue("runtime result must be a String, not a Long length", result instanceof String);
  }

  @Test
  public void standardNameSizeConstantResultPlusOneRejectedAtCheckAndRuntime() {
    // Before the fix size('abc') compiled as int, so size('abc') + 1 compiled as int and then
    // threw NO_OVERLOAD at runtime — the silent wrong static typing the bug reports. After the fix
    // size('abc') is statically string, so the addition is rejected at check time, and the
    // unchecked path fails at runtime with the same NO_OVERLOAD the static result now warrants.
    var env = standardSizeBuilder(Environment.Validation.DEFERRED).build();
    CelException checked = assertThrows(CelException.class, () -> env.compile("size('abc') + 1"));
    assertEquals(CelException.Code.TYPE, checked.code());
    Program parsed = env.parse("size('abc') + 1");
    CelException runtime = assertThrows(CelException.class, parsed::evaluate);
    assertEquals(CelException.Code.NO_OVERLOAD, runtime.code());
  }

  @Test
  public void standardNameSizeIntArgumentStillBindsIntOverload() {
    // A non-string constant the adapter rejects is not refined and matches the size_int overload,
    // exactly as before the fix and as the runtime does.
    var env = standardSizeBuilder(Environment.Validation.DEFERRED).build();
    Program sizeInt = env.compile("size(4)");
    assertEquals(CelType.INT, sizeInt.resultType());
    assertEquals(5L, sizeInt.evaluate());
  }

  @Test
  public void standardNameFallsBackToBuiltinWhenAdapterMatchesButNoCustomMatches() {
    // The gate's original rationale (the fallback direction): a standard builtin with an unmatched
    // custom overload must fall back to the builtin, whose switch checks accept the raw static
    // scalar types. Only size(int) is registered, so 'abc' (accepted by the wrapped adapter) is
    // refined at runtime and matches no custom overload, and the builtin handles it. The checker
    // must accept the same program rather than feeding the refined `wrapped` type to size's builtin
    // check (which accepts only string, bytes, list, or map).
    var env =
        Cel.newBuilder()
            .objectType(wrappedAdapter())
            .validation(Environment.Validation.DEFERRED)
            .function(
                "size",
                "size_int",
                false,
                List.of(CelType.INT),
                CelType.INT,
                args -> (Long) args.get(0) + 1)
            .build();
    Program sizeString = env.compile("size('abc')");
    assertEquals(CelType.INT, sizeString.resultType());
    assertEquals(3L, sizeString.evaluate());
  }

  @Test
  public void nonStandardNameControlBindsAdapterOverloadConsistently() {
    // Control: identical declarations under a non-standard name were already consistent (the name
    // gate did not suppress their refinement), and must remain so. The result type and runtime
    // value match the matched-direction assertions for the standard name above, proving the prior
    // asymmetry was caused solely by the standard-name gate.
    var env =
        Cel.newBuilder()
            .objectType(wrappedAdapter())
            .validation(Environment.Validation.DEFERRED)
            .function(
                "f",
                "f_int",
                false,
                List.of(CelType.INT),
                CelType.INT,
                args -> (Long) args.get(0) + 1)
            .function(
                "f",
                "f_wrapped",
                false,
                List.of(CelType.of("wrapped")),
                CelType.STRING,
                args -> "W:" + args.get(0))
            .build();
    Program program = env.compile("f('abc')");
    assertEquals(CelType.STRING, program.resultType());
    assertEquals("W:abc", program.evaluate());
  }

  @Test
  public void standardNameStrictConstantBindsAdapterOverload() {
    // Under STRICT the checker sees the CONSTANT directly in both the initial check and the
    // post-fold re-check, so size_wrapped binds and the result type is string in both passes.
    var env = standardSizeBuilder(Environment.Validation.STRICT).build();
    Program program = env.compile("size('abc')");
    assertEquals(CelType.STRING, program.resultType());
    assertEquals("W:abc", program.evaluate());
  }

  @Test
  public void standardNameStrictFoldedConstantStringDispatchesAdapterOverload() {
    // A folded string argument is refined through the adapter by the post-fold re-check, mirroring
    // Optimizer.hostOverload, so STRICT no longer rejects the call. The program's resultType is
    // fixed by the initial (pre-fold) check, which sees the static string type and — with no
    // size(string) custom overload registered — falls through to the builtin size(string) -> int,
    // exactly as AdapterCheckerReproTest.probeAStrictFoldedStringArgumentRefinesThroughAdapter
    // fixes
    // its result type from the matching f_string overload; evaluation dispatches size_wrapped.
    var env = standardSizeBuilder(Environment.Validation.STRICT).build();
    Program program = env.compile("size('a' + 'bc')");
    assertEquals("W:abc", program.evaluate());
  }

  @Test
  public void canonicalCheckedAstRecordsMatchedOverloadAndRoundTrips() {
    // The exported checked AST's reference_map must record the dispatched overload id (empty before
    // the fix), and a program built from the checked AST must dispatch the same custom overload.
    var env = standardSizeBuilder(Environment.Validation.DEFERRED).build();
    Message checked = CanonicalAst.check(env, CanonicalAst.parse(env, "size('abc')"));
    String text = checked.toString();
    assertTrue(
        "checked AST must record the size_wrapped overload id: " + text,
        text.contains("size_wrapped"));
    assertEquals("W:abc", CanonicalAst.program(env, checked).evaluate());
  }
}
