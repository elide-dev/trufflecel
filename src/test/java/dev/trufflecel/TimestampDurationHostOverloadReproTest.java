package dev.trufflecel;

import static org.junit.Assert.*;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.Test;

/**
 * Regression coverage for the divergence where STRICT plan-time validation rejected constant {@code
 * timestamp('...')}/{@code duration('...')} literals by calling the pure builtin {@link
 * Functions#apply} converter, ignoring that a registered host overload on the same standard name
 * wins dispatch at runtime (so the builtin is never reached and the literal is not an invalid
 * conversion input on any evaluation path).
 *
 * <p>{@link Optimizer}'s literal-conversion validator now skips the builtin converter exactly when
 * a registered host overload accepts the constant argument (refining it through the same {@link
 * ObjectType} adapters as {@link FunctionOverloads#select}), so a host overload on {@code
 * timestamp}/{@code duration} that wins dispatch is no longer falsely rejected under {@link
 * Environment.Validation#STRICT}. When no host overload matches, the builtin remains the runtime
 * fallback and the validator still rejects literals the builtin cannot parse — preserving STRICT's
 * documented "invalid timestamp and duration literals" guarantee with no plan-time/runtime
 * divergence.
 *
 * <p>Each host overload below is registered through the explicit-overload-id (6-arg) builder API
 * with a non-null boxed {@code receiver}, so {@link Checker} sets {@code customOverloads = true}
 * and the runtime dispatches through {@link FunctionOverloads#select}, giving the host binding
 * precedence over the builtin — exactly the combination the STRICT validator diverged from. The
 * no-overload rejection path is covered by {@link TimestampRfc3339Test}.
 */
public final class TimestampDurationHostOverloadReproTest {

  /**
   * Host implementation marker value returned by every custom {@code timestamp(string)} binding.
   */
  private static final Instant HOST_TIMESTAMP = Instant.EPOCH;

  /** Host implementation marker value returned by every custom {@code duration(string)} binding. */
  private static final Duration HOST_DURATION = Duration.ofSeconds(99);

  /** STRICT builder with a custom {@code timestamp(string) -> timestamp} host overload. */
  private static Environment.Builder strictTimestampHostBuilder() {
    return Cel.newBuilder()
        .validation(Environment.Validation.STRICT)
        .function(
            "timestamp",
            "custom_timestamp_string",
            false,
            List.of(CelType.STRING),
            CelType.TIMESTAMP,
            args -> HOST_TIMESTAMP);
  }

  /** STRICT builder with a custom {@code duration(string) -> duration} host overload. */
  private static Environment.Builder strictDurationHostBuilder() {
    return Cel.newBuilder()
        .validation(Environment.Validation.STRICT)
        .function(
            "duration",
            "custom_duration_string",
            false,
            List.of(CelType.STRING),
            CelType.DURATION,
            args -> HOST_DURATION);
  }

  /** STRICT builder with a custom {@code timestamp(int) -> timestamp} host overload (no string). */
  private static Environment.Builder strictTimestampIntOnlyHostBuilder() {
    return Cel.newBuilder()
        .validation(Environment.Validation.STRICT)
        .function(
            "timestamp",
            "custom_timestamp_int",
            false,
            List.of(CelType.INT),
            CelType.TIMESTAMP,
            args -> HOST_TIMESTAMP);
  }

  // Before the fix STRICT rejected this with INVALID_ARGUMENT even though the registered host
  // (string) -> timestamp overload wins dispatch and returns successfully at runtime.
  @Test
  public void strictAcceptsMalformedTimestampLiteralAcceptedByHostOverload() {
    Environment env = strictTimestampHostBuilder().build();
    Program program = env.compile("timestamp('garbage')");
    assertEquals(HOST_TIMESTAMP, program.evaluate());
  }

  @Test
  public void strictAcceptsMalformedDurationLiteralAcceptedByHostOverload() {
    Environment env = strictDurationHostBuilder().build();
    Program program = env.compile("duration('garbage')");
    assertEquals(HOST_DURATION, program.evaluate());
  }

  // Proof the host binding wins dispatch over the builtin (not just that the validator was
  // silenced): a canonical RFC 3339 string the builtin WOULD parse still returns the host value.
  @Test
  public void hostOverloadWinsDispatchOverBuiltinForCanonicalTimestampLiteral() {
    Environment env = strictTimestampHostBuilder().build();
    Program program = env.compile("timestamp('2023-01-01T00:00:00Z')");
    assertEquals(HOST_TIMESTAMP, program.evaluate());
    assertNotEquals(Instant.parse("2023-01-01T00:00:00Z"), program.evaluate());
  }

  // The same source that STRICT now accepts already compiled and evaluated fine under DEFERRED;
  // the two policies no longer diverge for these programs.
  @Test
  public void deferredAcceptsSameExpressionViaHostOverload() {
    Environment env =
        Cel.newBuilder()
            .validation(Environment.Validation.DEFERRED)
            .function(
                "timestamp",
                "custom_timestamp_string",
                false,
                List.of(CelType.STRING),
                CelType.TIMESTAMP,
                args -> HOST_TIMESTAMP)
            .build();
    Program program = env.compile("timestamp('garbage')");
    assertEquals(HOST_TIMESTAMP, program.evaluate());
  }

  // When the registered host overload does NOT match the constant string argument, the builtin
  // remains the runtime fallback, so STRICT must still reject the literal at compile time. This
  // is the guarantee a bare !customOverloads gate would lose: the validator skips the builtin only
  // when a host overload actually wins dispatch, not merely when one is registered.
  @Test
  public void nonMatchingHostOverloadStillRejectsMalformedTimestampLiteralAtCompileTime() {
    Environment env = strictTimestampIntOnlyHostBuilder().build();
    CelException e = assertThrows(CelException.class, () -> env.compile("timestamp('garbage')"));
    assertEquals(CelException.Code.INVALID_ARGUMENT, e.code());
  }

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

  // The gate must refine the constant through the same ObjectType adapters as
  // FunctionOverloads.select, so a host overload whose signature matches only via an adapter (not
  // the raw String type) still wins dispatch and is not falsely rejected. An integer constant the
  // adapter rejects is not refined, matches no host overload, and falls through to the builtin.
  @Test
  public void adapterMatchingHostOverloadWinsDispatchForTimestampLiteral() {
    Environment env =
        Cel.newBuilder()
            .validation(Environment.Validation.STRICT)
            .objectType(wrappedAdapter())
            .function(
                "timestamp",
                "custom_timestamp_wrapped",
                false,
                List.of(CelType.of("wrapped")),
                CelType.TIMESTAMP,
                args -> HOST_TIMESTAMP)
            .build();
    Program program = env.compile("timestamp('garbage')");
    assertEquals(HOST_TIMESTAMP, program.evaluate());
    assertEquals(Instant.ofEpochSecond(5), env.compile("timestamp(5)").evaluate());
  }

  // A registered ObjectType adapter that rejects the constant String argument must be skipped by
  // the gate's adapter loop (its accepts()==false branch is taken and the loop falls through
  // without refining the type), so the constant keeps its raw String type and a timestamp(string)
  // host overload still wins dispatch under STRICT — the gate must not falsely reject the literal
  // merely because a non-matching adapter is registered.
  @Test
  public void nonAcceptingAdapterIsSkippedAndStringHostOverloadWinsDispatch() {
    Environment env =
        Cel.newBuilder()
            .validation(Environment.Validation.STRICT)
            .objectType(numberedAdapter())
            .function(
                "timestamp",
                "custom_timestamp_string",
                false,
                List.of(CelType.STRING),
                CelType.TIMESTAMP,
                args -> HOST_TIMESTAMP)
            .build();
    Program program = env.compile("timestamp('garbage')");
    assertEquals(HOST_TIMESTAMP, program.evaluate());
  }

  /** Adapter that treats only {@link Long} values as the {@code numbered} runtime type. */
  private static ObjectType numberedAdapter() {
    return new ObjectType() {
      @Override
      public String name() {
        return "numbered";
      }

      @Override
      public Map<String, CelType> fields() {
        return Map.of();
      }

      @Override
      public Object construct(Map<String, Object> fields) {
        throw new UnsupportedOperationException("numbered is not constructible");
      }

      @Override
      public Object get(Object value, String field) {
        throw new UnsupportedOperationException("numbered has no fields");
      }

      @Override
      public boolean has(Object value, String field) {
        return false;
      }

      @Override
      public boolean accepts(Object value) {
        return value instanceof Long;
      }
    };
  }
}
