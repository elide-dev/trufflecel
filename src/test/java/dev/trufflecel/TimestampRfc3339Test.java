package dev.trufflecel;

import static org.junit.Assert.*;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.Test;

/**
 * The {@code timestamp(string)} conversion must parse strictly per RFC 3339 (full date/time with
 * seconds and a {@code +HH:MM} or {@code Z} offset), as the CEL spec requires and as cel-go and
 * cel-java enforce. Previously the JDK's lenient {@code OffsetDateTime.parse} accepted forms RFC
 * 3339 forbids (missing seconds, hours-only offsets, offsets with seconds), so the malformed
 * literals below are now rejected at both compile time (constant folding) and runtime. Both paths
 * route through {@code Functions.apply}, so the same fix covers them.
 */
public final class TimestampRfc3339Test {

  private static Environment env() {
    return Cel.newBuilder()
        .validation(Environment.Validation.STRICT)
        .variable("s", CelType.STRING)
        .build();
  }

  private static CelException literalRejects(String literal) {
    Environment env = env();
    String expr = "timestamp('" + literal + "')";
    return assertThrows(CelException.class, () -> env.compile(expr));
  }

  private static CelException runtimeRejects(String value) {
    Program program = env().compile("timestamp(s)");
    Map<String, ?> args = Map.of("s", value);
    return assertThrows(CelException.class, () -> program.evaluate(args));
  }

  // The three forms the bug report calls out, plus adjacent non-RFC-3339 forms, must now fail to
  // parse instead of being silently accepted by the JDK's ISO_OFFSET_DATE_TIME formatter.
  @Test
  public void malformedLiteralsRejectedAtCompileTime() {
    for (String malformed :
        List.of(
            "2023-01-01T00:00+01:00", // missing seconds
            "2023-01-01T00:00:00+01", // hours-only offset
            "2023-01-01T00:00:00+01:00:30", // offset with seconds
            "2023-01-01T00:00:00+0100", // basic-format offset (no colon)
            "2023-01-01 00:00:00Z", // space separator instead of 'T'
            "2021-02-29T00:00:00Z", // invalid calendar date (Feb 29 in a non-leap year)
            "2023-13-01T00:00:00Z", // invalid month
            "2016-12-31T23:59:60Z", // leap second :60
            "abc", // not a timestamp
            "2023-01-01T00:00:00Zgarbage")) { // trailing garbage
      CelException e = literalRejects(malformed);
      assertEquals(malformed, CelException.Code.INVALID_ARGUMENT, e.code());
    }
  }

  // The same malformed values must be rejected on the runtime path (string bound to a variable),
  // not only when constant-folded at compile time.
  @Test
  public void malformedValuesRejectedAtRuntime() {
    for (String malformed :
        List.of(
            "2023-01-01T00:00+01:00",
            "2023-01-01T00:00:00+01",
            "2023-01-01T00:00:00+01:00:30",
            "2023-01-01T00:00:00+0100",
            "2023-01-01 00:00:00Z",
            "2021-02-29T00:00:00Z",
            "2023-13-01T00:00:00Z",
            "2016-12-31T23:59:60Z",
            "abc",
            "2023-01-01T00:00:00Zgarbage")) {
      CelException e = runtimeRejects(malformed);
      assertEquals(malformed, CelException.Code.INVALID_ARGUMENT, e.code());
    }
  }

  @Test
  public void canonicalRfc3339AcceptedByCompileTimeFolding() {
    Environment env = env();
    assertEquals(
        Instant.parse("2023-01-01T00:00:00Z"),
        env.compile("timestamp('2023-01-01T00:00:00Z')").evaluate());
    assertEquals(Instant.EPOCH, env.compile("timestamp('1970-01-01T00:00:00Z')").evaluate());
    assertEquals(
        Instant.parse("2009-02-13T23:31:20.123456789Z"),
        env.compile("timestamp('2009-02-13T23:31:20.123456789Z')").evaluate());
    assertEquals(
        Instant.parse("2009-02-13T23:31:20.500000000Z"),
        env.compile("timestamp('2009-02-13T23:31:20.5Z')").evaluate());
    assertEquals(
        Instant.parse("9999-12-31T23:59:59.999999999Z"),
        env.compile("timestamp('9999-12-31T23:59:59.999999999Z')").evaluate());
  }

  @Test
  public void canonicalRfc3339AcceptedByRuntimeEvaluation() {
    Environment env = env();
    Program program = env.compile("timestamp(s)");
    assertEquals(
        Instant.parse("2023-01-01T00:00:00Z"),
        program.evaluate(Map.of("s", "2023-01-01T00:00:00Z")));
    assertEquals(Instant.EPOCH, program.evaluate(Map.of("s", "1970-01-01T00:00:00Z")));
    assertEquals(
        Instant.parse("2009-02-13T23:31:20.123456789Z"),
        program.evaluate(Map.of("s", "2009-02-13T23:31:20.123456789Z")));
    assertEquals(
        Instant.parse("2009-02-13T23:31:20.500000000Z"),
        program.evaluate(Map.of("s", "2009-02-13T23:31:20.5Z")));
  }

  // RFC 3339 explicitly permits a lowercase 't' separator and a lowercase 'z' UTC indicator; the
  // strict formatter must continue to accept them (no regression versus the JDK formatter).
  @Test
  public void lowercaseSeparatorAndUtcIndicatorAccepted() {
    Environment env = env();
    assertEquals(
        Instant.parse("2023-01-01T00:00:00Z"),
        env.compile("timestamp('2023-01-01t00:00:00z')").evaluate());
    assertEquals(
        Instant.parse("2023-01-01T00:00:00Z"),
        env.compile("timestamp('2023-01-01t00:00:00Z')").evaluate());
    assertEquals(
        Instant.parse("2023-01-01T00:00:00Z"),
        env.compile("timestamp(s)").evaluate(Map.of("s", "2023-01-01t00:00:00z")));
  }

  @Test
  public void numericOffsetAppliedAndAccepted() {
    Environment env = env();
    assertEquals(
        Instant.parse("2022-12-31T23:00:00Z"),
        env.compile("timestamp('2023-01-01T00:00:00+01:00')").evaluate());
    assertEquals(
        Instant.parse("2023-01-01T05:00:00Z"),
        env.compile("timestamp('2023-01-01T00:00:00-05:00')").evaluate());
    assertEquals(
        Instant.parse("2023-02-03T23:31:20Z"),
        env.compile("timestamp('2023-02-03T23:31:20+00:00')").evaluate());
    assertEquals(
        Instant.parse("2023-02-03T23:31:20Z"),
        env.compile("timestamp(s)").evaluate(Map.of("s", "2023-02-03T23:31:20+00:00")));
  }

  // The range check is unchanged: out-of-range dates still parse and then fail checkedTimestamp
  // with
  // OVERFLOW (the cel-spec `timestamp_range` corpus expects a "range" error), and the inclusive
  // 0001/9999 boundaries succeed.
  @Test
  public void rangeCheckStillAppliedAfterParse() {
    Environment env = env();
    assertEquals(CelException.Code.OVERFLOW, literalRejects("0000-01-01T00:00:00Z").code());
    // 10000 is a 5-digit year; RFC 3339's date-fullyear is 4DIGIT, so it fails to parse (matching
    // cel-go and the original OffsetDateTime.parse) before reaching the range check.
    assertEquals(
        CelException.Code.INVALID_ARGUMENT, literalRejects("10000-01-01T00:00:00Z").code());
    assertEquals(
        Instant.parse("0001-01-01T00:00:00Z"),
        env.compile("timestamp('0001-01-01T00:00:00Z')").evaluate());
    assertEquals(
        Instant.parse("9999-12-31T23:59:59Z"),
        env.compile("timestamp('9999-12-31T23:59:59Z')").evaluate());
  }

  // The integer and instant overloads of timestamp must be unaffected by the string parser change.
  @Test
  public void longAndInstantArgumentsUnaffected() {
    Environment env = env();
    assertEquals(Instant.EPOCH, env.compile("timestamp(0)").evaluate());
    assertEquals(Instant.ofEpochSecond(1), env.compile("timestamp(1)").evaluate());
    assertEquals(
        Instant.parse("9999-12-31T23:59:59Z"), env.compile("timestamp(253402300799)").evaluate());
    assertEquals(
        CelException.Code.OVERFLOW,
        assertThrows(CelException.class, () -> env.compile("timestamp(253402300800)").evaluate())
            .code());
  }
}
