package dev.trufflecel;

import static org.junit.Assert.*;

import java.util.*;
import org.junit.Test;

/**
 * The checked {@link Environment#compile(String)} path and the runtime dispatch ({@link
 * FunctionOverloads#select}) must pick the same host overload when an {@link ObjectType} adapter
 * refines a concrete argument value. Before the fix the checker matched overloads purely on static
 * {@link CelType} while the runtime refined every constant argument through {@code
 * env.runtimeObjectTypes}, so a program could compile with result type {@code string} and return a
 * {@link Long} at evaluation, or fail to compile for a call the runtime evaluates successfully via
 * an adapter.
 *
 * <p>These tests pin the checked side of the contract already pinned on the unchecked side by
 * {@link HostOverloadAdapterTest}: a constant argument whose runtime value is accepted by a
 * registered adapter is refined to that adapter's type at check time, exactly as {@code
 * Optimizer.hostOverload} does for constant folding.
 */
public class AdapterCheckerReproTest {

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
   * Probe A environment: {@code f(string) -> string} returns {@code "str:" + value} and {@code
   * f(wrapped) -> int} returns the length. The {@code wrapped} adapter accepts every {@link
   * String}, so the runtime dispatches {@code f('abc')} to the {@code wrapped} overload.
   */
  private static Environment.Builder probeABuilder(Environment.Validation validation) {
    return Cel.newBuilder()
        .objectType(wrappedAdapter())
        .validation(validation)
        .function(
            "f",
            "f_string",
            false,
            List.of(CelType.STRING),
            CelType.STRING,
            args -> "str:" + args.get(0))
        .function(
            "f",
            "f_wrapped",
            false,
            List.of(CelType.of("wrapped")),
            CelType.INT,
            args -> (long) ((String) args.get(0)).length());
  }

  /** Probe B environment: only {@code f(wrapped) -> int} is registered. */
  private static Environment.Builder probeBBuilder(Environment.Validation validation) {
    return Cel.newBuilder()
        .objectType(wrappedAdapter())
        .validation(validation)
        .function(
            "f",
            "f_wrapped",
            false,
            List.of(CelType.of("wrapped")),
            CelType.INT,
            args -> (long) ((String) args.get(0)).length());
  }

  @Test
  public void probeAConstantStringBindsAdapterOverloadAtCheckTimeAndRuntime() {
    var env = probeABuilder(Environment.Validation.DEFERRED).build();
    Program program = env.compile("f('abc')");
    // The runtime refines 'abc' to wrapped and dispatches f_wrapped; the checker must agree, so the
    // static result type is int (not string) and evaluation returns a Long, not "str:abc".
    assertEquals(CelType.INT, program.resultType());
    Object result = program.evaluate();
    assertEquals(3L, result);
    assertTrue("runtime result must be a Long", result instanceof Long);
  }

  @Test
  public void probeAExpectedResultTypeStringIsRejectedRatherThanSilentlyViolated() {
    // resultType is int, so an expectedResultType of string must be rejected at compile time,
    // rather than compiling and returning a Long at evaluation.
    var env =
        probeABuilder(Environment.Validation.DEFERRED).expectedResultType(CelType.STRING).build();
    CelException error = assertThrows(CelException.class, () -> env.compile("f('abc')"));
    assertEquals(CelException.Code.TYPE, error.code());
  }

  @Test
  public void probeAExpectedResultTypeIntIsAccepted() {
    var env =
        probeABuilder(Environment.Validation.DEFERRED).expectedResultType(CelType.INT).build();
    Program program = env.compile("f('abc')");
    assertEquals(3L, program.evaluate());
  }

  @Test
  public void probeAIntegerArgumentIsNotRefinedAndMatchesNoOverloadOnBothPaths() {
    // A constant int argument is not accepted by the wrapped adapter, so it stays int and matches
    // neither f_string nor f_wrapped; both check time and runtime reject it consistently.
    var env = probeABuilder(Environment.Validation.DEFERRED).build();
    CelException checked = assertThrows(CelException.class, () -> env.compile("f(1)"));
    assertEquals(CelException.Code.TYPE, checked.code());
    Program parsedF1 = env.parse("f(1)");
    CelException runtime = assertThrows(CelException.class, parsedF1::evaluate);
    assertEquals(CelException.Code.NO_OVERLOAD, runtime.code());
  }

  @Test
  public void probeASizeOfFWrappedResultIsRejectedAtCheckTime() {
    // f('abc') now statically returns int, so size(f('abc')) must be rejected at compile time (size
    // requires string, bytes, list, or map) rather than compiling and failing at evaluation.
    var env = probeABuilder(Environment.Validation.DEFERRED).build();
    CelException checked = assertThrows(CelException.class, () -> env.compile("size(f('abc'))"));
    assertEquals(CelException.Code.TYPE, checked.code());
  }

  @Test
  public void probeAVariableArgumentRetainsAllCandidatesAndDispatchesByRuntimeType() {
    // Dynamic arguments are not refined at check time; all candidate overloads are retained and
    // dispatch happens by runtime type, as documented in docs/EXTENSIONS.md.
    var env = probeABuilder(Environment.Validation.DEFERRED).variable("s", CelType.DYN).build();
    Program program = env.compile("f(s)");
    // The static result is dyn (both candidate overloads retained). At evaluation the runtime
    // refines the String value to wrapped and dispatches f_wrapped.
    assertEquals(CelType.DYN, program.resultType());
    assertEquals(3L, program.evaluate(Map.of("s", "abc")));
    // A value the adapter does not accept (a Long) keeps its natural type and matches neither
    // overload, so evaluation reports NO_OVERLOAD exactly as check time would for a typed binding.
    Map<String, Object> badArgs = Map.of("s", 7L);
    CelException runtime = assertThrows(CelException.class, () -> program.evaluate(badArgs));
    assertEquals(CelException.Code.NO_OVERLOAD, runtime.code());
  }

  @Test
  public void probeBOnlyAdapterOverloadCompilesAndEvaluatesConsistently() {
    // Before the fix, compile rejected f('abc') even though the runtime dispatches it through the
    // adapter. After the fix, compile succeeds and evaluation returns the length.
    var env = probeBBuilder(Environment.Validation.DEFERRED).build();
    Program program = env.compile("f('abc')");
    assertEquals(CelType.INT, program.resultType());
    assertEquals(3L, program.evaluate());
  }

  @Test
  public void probeBStrictValidationAcceptsAdapterMatchingConstantCall() {
    var env = probeBBuilder(Environment.Validation.STRICT).build();
    Program program = env.compile("f('abc')");
    assertEquals(3L, program.evaluate());
  }

  @Test
  public void probeAStrictFoldedStringArgumentRefinesThroughAdapter() {
    // Under STRICT the checker re-runs after folding, so a folded subtree argument reads its
    // refined value from child.fold.value() exactly as Optimizer.hostOverload does. The program's
    // resultType is fixed by the initial (pre-fold) check, which sees only the static type string
    // and binds f_string; the re-check validates against the adapter-refined f_wrapped without
    // changing it. Evaluation dispatches through the adapter to f_wrapped and returns a Long.
    var env = probeABuilder(Environment.Validation.STRICT).build();
    Program program = env.compile("f('a' + 'b')");
    assertEquals(CelType.STRING, program.resultType());
    assertEquals(2L, program.evaluate());
  }

  @Test
  public void probeBUnmatchedConstantStillReportsNoOverloadOnBothPaths() {
    var env = probeBBuilder(Environment.Validation.DEFERRED).build();
    // A boolean constant is accepted by no overload and no adapter; check time reports TYPE
    // ("no matching overload") and runtime reports NO_OVERLOAD, exactly as for any unmatched call.
    CelException checked = assertThrows(CelException.class, () -> env.compile("f(true)"));
    assertEquals(CelException.Code.TYPE, checked.code());
    Program parsedFTrue = env.parse("f(true)");
    CelException runtime = assertThrows(CelException.class, parsedFTrue::evaluate);
    assertEquals(CelException.Code.NO_OVERLOAD, runtime.code());
  }

  @Test
  public void singleGlobalConvenienceApiDoesNotRefineUnderCompile() {
    // A single-global host binding registered through the convenience (4-arg) API keeps
    // customOverloads false, so runtime dispatch uses Functions.applyHost (Values.type only) with
    // no adapter refinement. The checker must not refine either, so f('hello') is rejected on both
    // the checked and runtime paths.
    var env =
        Cel.newBuilder()
            .objectType(wrappedAdapter())
            .function(
                "f",
                List.of(CelType.of("wrapped")),
                CelType.INT,
                args -> (long) ((String) args.get(0)).length())
            .build();
    CelException checked = assertThrows(CelException.class, () -> env.compile("f('hello')"));
    assertEquals(CelException.Code.TYPE, checked.code());
    Program parsedFHello = env.parse("f('hello')");
    CelException runtime = assertThrows(CelException.class, parsedFHello::evaluate);
    assertEquals(CelException.Code.NO_OVERLOAD, runtime.code());
  }

  @Test
  public void singleGlobalExplicitOverloadIdRefinesUnderCompileLikeRuntime() {
    // A single-global host binding registered through the explicit-overload-id (6-arg) API with
    // receiver=false boxes to Boolean.FALSE, so customOverloads is true and the runtime dispatches
    // through FunctionOverloads.select, which applies adapter refinement. The checker must refine
    // too, so f('hello') compiles and evaluation returns the length.
    var env =
        Cel.newBuilder()
            .objectType(wrappedAdapter())
            .function(
                "f",
                "f_wrapped",
                false,
                List.of(CelType.of("wrapped")),
                CelType.INT,
                args -> (long) ((String) args.get(0)).length())
            .build();
    Program program = env.compile("f('hello')");
    assertEquals(CelType.INT, program.resultType());
    assertEquals(5L, program.evaluate());
  }
}
