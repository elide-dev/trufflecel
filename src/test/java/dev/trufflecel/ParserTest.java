package dev.trufflecel;

import static java.util.Objects.requireNonNull;
import static org.junit.Assert.*;

import java.time.Instant;
import java.util.*;
import org.junit.Test;

public class ParserTest {
  @Test
  public void malformedProgramsFailBeforeExecution() {
    for (String source :
        List.of(
            "",
            " ",
            "// nothing",
            "1 +",
            "(1",
            "[1",
            "{1:}",
            "1 2",
            "@",
            "f(1,)",
            "a..b",
            "has(a)",
            "[1].all(1, true)",
            "[1].all(x)",
            "as",
            "٣",
            "x٣",
            "0xＦＦ",
            "0xffffffffffffffff",
            "18446744073709551616u",
            "-1u",
            "1.2u",
            "1e10000",
            "0x",
            "1e",
            "a.``,",
            "a.`bad\\field`",
            "a.`no close",
            "a.`\n`",
            "'unterminated",
            "'line\nbreak'",
            "'\\q'",
            "'\\x0'",
            "'\\xzz'",
            "'\\uD800'",
            "'\\U00110000'",
            "b'\\u0041'",
            "'abc\\",
            "! -1",
            "Foo{a:1,a:2}",
            "m.?a(1)",
            "[1,2].?size()",
            "m.?a()")) {
      assertThrows(source, CelException.class, () -> Cel.compile(source));
    }
    CelException e = assertThrows(CelException.class, () -> Cel.compile("1 +"));
    assertEquals(CelException.Code.SYNTAX, e.code());
    assertTrue(e.offset() >= 0);
    assertTrue(requireNonNull(e.getMessage()).contains("offset"));
  }

  @Test
  public void incompleteOperatorsReportTheirOriginalOffset() {
    for (String suffix : List.of("&", "|", "=", "& 2", "| 2", "= 2")) {
      String source = "1 " + suffix;
      var failure = assertThrows(CelException.class, () -> Cel.compile(source));
      assertEquals(CelException.Code.SYNTAX, failure.code());
      assertEquals(2, failure.offset());
    }
  }

  @Test
  public void lexerErrorsPointAtTheMalformedLiteralStartNotThePreviousToken() {
    // Each entry is <source, opening-quote/backtick offset, expected message fragment>. Lexer
    // failures thrown while a string/bytes/raw/backquoted literal is being scanned must report
    // the literal's opening position, never the previously consumed operator/punctuation token.
    record Case(String source, int offset, String fragment) {}
    var cases =
        List.of(
            // First-token failures used to land at locate(cursor) past the literal; they now start
            // at the opening quote/backtick (the prefix `b`/`r` is excluded from the offset).
            new Case("'ab", 0, "unterminated string literal"),
            new Case("b'ab", 1, "unterminated string literal"),
            new Case("r'ab", 1, "unterminated string literal"),
            new Case("`", 0, "invalid quoted field"),
            // Unterminated single-quoted/double-quoted strings after operators/punctuation.
            new Case("x + 'abc", 4, "unterminated string literal"),
            new Case("x + \"abc", 4, "unterminated string literal"),
            new Case("f('ab", 2, "unterminated string literal"),
            new Case("msg.name == 'x", 12, "unterminated string literal"),
            // Unterminated bytes/raw literals: the offending quote sits after the `b`/`r` prefix.
            new Case("x + b'ab", 5, "unterminated string literal"),
            new Case("x + r'ab", 5, "unterminated string literal"),
            new Case("x + b\"ab", 5, "unterminated string literal"),
            new Case("x + r\"ab", 5, "unterminated string literal"),
            // Literal newlines (real characters) are rejected in non-triple string/bytes literals.
            new Case("x + 'a\nb'", 4, "newline in string literal"),
            new Case("x + b'a\nb'", 5, "newline in string literal"),
            // Backquoted field lexing reports the opening backtick.
            new Case("a.``", 2, "invalid quoted field"),
            new Case("a.`no close", 2, "invalid quoted field"),
            new Case("a.`ab\ncd`", 2, "invalid quoted field"),
            new Case("a.`bad\\field`", 2, "invalid quoted field"),
            // Escape errors: all reuse the literal start captured when string() was entered.
            new Case("x + '\\4'", 4, "invalid escape"),
            new Case("x + '\\q'", 4, "invalid escape"),
            new Case("x + '\\xG0'", 4, "invalid escape digit"),
            new Case("x + '\\xzz'", 4, "invalid escape digit"),
            new Case("x + '\\uD800'", 4, "invalid Unicode scalar"),
            new Case("x + '\\U00110000'", 4, "invalid Unicode scalar"),
            new Case("x + b'\\u0041'", 5, "Unicode escape in bytes literal"),
            // Trailing backslash: escape runs into end of source.
            new Case("x + '\\", 4, "unterminated escape"),
            // Truncated Unicode escape: digits() hits end of source mid-escape.
            new Case("x + '\\u", 4, "truncated escape"));
    for (Case c : cases) {
      CelException failure =
          assertThrows(c.source, CelException.class, () -> Cel.compile(c.source));
      assertEquals(c.source, CelException.Code.SYNTAX, failure.code());
      assertEquals(c.source + " -> " + failure.getMessage(), c.offset, failure.offset());
      String message = failure.getMessage();
      assertNotNull(message);
      assertTrue(c.source + " -> " + message, message.contains(c.fragment));
    }
  }

  @Test
  public void parserAndUnexpectedCharacterErrorsKeepTheirExistingOffsets() {
    // Control cases confirming the fix is scoped to the lexer literal scanner.
    // Parser-level "expected expression": points at the EOF token of `1 +`, the previous fix path.
    CelException parserLevel = assertThrows(CelException.class, () -> Cel.compile("1 +"));
    assertEquals(CelException.Code.SYNTAX, parserLevel.code());
    assertEquals(3, parserLevel.offset());
    // Unexpected character: direct throw continues to use locate(cursor) at the offending char.
    assertEquals(0, assertThrows(CelException.class, () -> Cel.compile("@")).offset());
    assertEquals(4, assertThrows(CelException.class, () -> Cel.compile("1 + @")).offset());
  }

  @Test
  public void literalEscapesAndRawForms() {
    assertEquals(
        "\u0007\b\f\n\r\t\u000b\\?\"'`",
        Cel.compile("'\\a\\b\\f\\n\\r\\t\\v\\\\\\?\\\"\\\'\\`'").evaluate());
    assertEquals("ABC😀", Cel.compile("'\\x41\\102\\u0043\\U0001f600'").evaluate());
    assertEquals("\\n", Cel.compile("r'\\n'").evaluate());
    assertEquals("a\nb", Cel.compile("'''a\nb'''").evaluate());
    assertArrayEquals(new byte[] {(byte) 255, 0}, (byte[]) Cel.compile("b'\\xff\\000'").evaluate());
    assertEquals(0.5, Cel.compile(".5").evaluate());
    assertEquals(16L, Cel.compile("0x10").evaluate());
    assertEquals(-16L, Cel.compile("-0x10").evaluate());
    assertEquals(true, Cel.compile("!!!!true").evaluate());
    assertEquals(2L, Cel.compile("----2").evaluate());
    assertEquals(2L, Cel.compile("-(-2)").evaluate());
    assertEquals(3L, Cel.compile("// pre\n1+2//tail").evaluate());
    assertEquals(7L, Cel.compile("{'in':7}.`in`").evaluate());
  }

  @Test
  public void rawStringBackslashesAreOrdinaryContent() {
    // A backslash in a raw string is plain content: it neither escapes the closing quote nor
    // spans a newline, matching the CEL spec ABNF and the cel-go/cel-java reference lexers.
    // A raw single/double-quoted literal whose content ends in a backslash is valid and the
    // trailing backslash is the value's final character.
    assertEquals("\\", Cel.compile("r\"\\\"").evaluate());
    assertEquals("\\", Cel.compile("r'\\'").evaluate());
    // A trailing lone quote after the closing delimiter is a syntax error, not extra content.
    assertThrows(CelException.class, () -> Cel.compile("r\"\\\"\""));
    assertThrows(CelException.class, () -> Cel.compile("r'\\''"));
    // A backslash before a real newline must not let a single-quoted raw literal span lines.
    CelException newline = assertThrows(CelException.class, () -> Cel.compile("r'a\\\nb'"));
    String newlineMessage = newline.getMessage();
    assertNotNull(newlineMessage);
    assertTrue(newlineMessage, newlineMessage.contains("newline in string literal"));
    // Triple-quoted raw literals terminate at the first delimiter run, so a trailing backslash
    // preceding the terminator is content.
    assertEquals("a\\", Cel.compile("r\"\"\"a\\\"\"\"").evaluate());
    assertEquals("a\\", Cel.compile("r'''a\\'''").evaluate());
    // Raw bytes literals: a trailing raw backslash is a single 0x5C byte.
    assertArrayEquals(new byte[] {'\\'}, (byte[]) Cel.compile("br\"\\\"").evaluate());
    assertArrayEquals(new byte[] {'\\'}, (byte[]) Cel.compile("br'\\'").evaluate());
    // Sanity controls: ordinary raw content and mid-content backslashes are unaffected.
    assertEquals("\\n", Cel.compile("r'\\n'").evaluate());
    assertEquals("\\d+", Cel.compile("r'\\d+'").evaluate());
    assertEquals("a\\nb", Cel.compile("r'a\\nb'").evaluate());
  }

  @Test
  public void longUnaryRunsUseParityWithoutConsumingAstDepth() {
    var shallow = Cel.newBuilder().variable("x", CelType.INT).maxDepth(1).maxAstNodes(1).build();
    assertEquals(
        Long.MIN_VALUE,
        shallow.compile("-".repeat(20000) + "x").evaluate(Map.of("x", Long.MIN_VALUE)));
    assertEquals(
        Long.MIN_VALUE, shallow.compile("-".repeat(20001) + "9223372036854775808").evaluate());
    assertEquals(true, shallow.compile("!".repeat(20000) + "true").evaluate());
    assertEquals(false, Cel.compile("!".repeat(20001) + "true").evaluate());
    assertEquals(
        CelException.Code.RESOURCE_EXHAUSTED,
        assertThrows(CelException.class, () -> shallow.compile("-".repeat(20001) + "x")).code());
    var smallSource = Cel.newBuilder().maxSourceLength(10).build();
    assertEquals(
        CelException.Code.RESOURCE_EXHAUSTED,
        assertThrows(CelException.class, () -> smallSource.compile("!".repeat(20) + "true"))
            .code());
    var odd = Cel.compile("-".repeat(20001) + "x");
    assertEquals(-2L, odd.evaluate(Map.of("x", 2L)));
    assertEquals(
        CelException.Code.OVERFLOW,
        assertThrows(CelException.class, () -> odd.evaluate(Map.of("x", Long.MIN_VALUE))).code());
    assertEquals(
        CelException.Code.SYNTAX,
        assertThrows(CelException.class, () -> Cel.compile("!".repeat(20000))).code());
  }

  @Test
  public void inputLimitsPreventStackOverflow() {
    var env = Cel.newBuilder().maxSourceLength(10).build();
    assertEquals(
        CelException.Code.RESOURCE_EXHAUSTED,
        assertThrows(CelException.class, () -> env.compile("123456789012")).code());
    var small = Cel.newBuilder().maxDepth(16).build();
    for (String source :
        List.of(
            "(".repeat(20) + "1" + ")".repeat(20), "x" + ".a".repeat(20), "1" + "+1".repeat(20)))
      assertEquals(
          source,
          CelException.Code.RESOURCE_EXHAUSTED,
          assertThrows(CelException.class, () -> small.parse(source)).code());
    String longChain = "1" + "+1".repeat(10000);
    assertEquals(
        CelException.Code.RESOURCE_EXHAUSTED,
        assertThrows(CelException.class, () -> Cel.compile(longChain)).code());
    var builder = Cel.newBuilder();
    assertThrows(IllegalArgumentException.class, () -> builder.maxDepth(0));
    assertThrows(IllegalArgumentException.class, () -> builder.maxDepth(513));
    assertThrows(IllegalArgumentException.class, () -> builder.maxSourceLength(0));
    assertThrows(IllegalArgumentException.class, () -> builder.evaluationBudget(0));
    assertTrue(Cel.compile(String.join(" && ", Collections.nCopies(32, "true"))).test());
    assertEquals(25L, Cel.compile(String.join(" + ", Collections.nCopies(25, "1"))).evaluate());
  }

  @Test
  public void lexicalBoundariesAndTrailingSeparators() {
    for (String source : List.of("0Xf", "0XF", "0xA", "0xa"))
      assertEquals(
          source.toLowerCase(Locale.ROOT).endsWith("f") ? 15L : 10L,
          Cel.compile(source).evaluate());
    assertEquals(100.0, Cel.compile("1E+2").evaluate());
    assertEquals(0.01, Cel.compile("1e-2").evaluate());
    assertEquals(1L, Cel.compile("\r\t\n 1").evaluate());
    assertEquals(Map.of("x", 1L), Cel.compile("{'x':1,}").evaluate());
    assertEquals(Instant.EPOCH, Cel.compile("google.protobuf.Timestamp{seconds:0,}").evaluate());
    assertEquals("Aaf", Cel.compile("'\\x41\\x61\\x66'").evaluate());
    assertEquals("ABC", Cel.compile("'\\x41\\x42\\x43'").evaluate());
    assertEquals("x", Cel.compile("_x").evaluate(Map.of("_x", "x")));
    for (String source :
        List.of(
            ".",
            "0X",
            "1E",
            "1E+",
            "1.",
            "'\\4'",
            "'\\/'",
            "'\\:'",
            "'\\u'",
            "'\\x'",
            "'\\xG0'",
            "'\\xg0'",
            "'\\x/0'",
            "'\\x:0'",
            "'\\078'",
            "'a\rb'",
            "r'abc\\",
            "(1){a:1}",
            "[1].map(.x,x)",
            "has()",
            "has(1,2)",
            "{1:2,,}",
            "google.protobuf.Timestamp{seconds:0,,}"))
      assertThrows(source, CelException.class, () -> Cel.compile(source));
  }

  @Test
  public void escapeAndIdentifierEdges() {
    assertEquals(List.of(1L), Cel.compile("[1,]").evaluate());
    for (String source : List.of(".as", "x.`a\rb`", "'\\u", "'\\x", "'\\0aa'", "'\\0AA'"))
      assertThrows(source, CelException.class, () -> Cel.compile(source));
    var env = Cel.newBuilder().build();
    assertThrows(CelException.class, () -> env.compile("{'x':1}.has('x')"));
  }

  @Test
  public void optionalMethodCallIsParseError() {
    // `.?name(...)` is not valid CEL: optional-select (`.?`) is only valid before a field name or
    // index, never before a call. cel-java and cel-go reject it at parse time; TruffleCEL must
    // too, instead of silently discarding the `?` and building an ordinary receiver call.
    record Invalid(String source, int parenOffset) {}
    var invalid =
        List.of(
            new Invalid("m.?a(1)", 4),
            new Invalid("m.?a()", 4),
            new Invalid("[1, 2].?size()", 12),
            new Invalid("x.?y(1, 2)", 4),
            new Invalid("m.?`a`(1)", 6));
    Environment parseOnly = Cel.newBuilder().build();
    for (Invalid c : invalid) {
      CelException full = assertThrows(c.source, CelException.class, () -> Cel.compile(c.source));
      assertEquals(c.source, CelException.Code.SYNTAX, full.code());
      assertEquals(c.source, c.parenOffset, full.offset());
      // A parse-only (unchecked) frontend must also reject before any type checking or
      // evaluation: the rejection is at PARSE, not deferred to CHECK/EVALUATE.
      CelException unchecked =
          assertThrows(c.source, CelException.class, () -> parseOnly.parse(c.source));
      assertEquals(c.source, CelException.Code.SYNTAX, unchecked.code());
      assertEquals(c.source, c.parenOffset, unchecked.offset());
    }
  }

  @Test
  public void optionalSelectIndexAndMemberCallStillParse() {
    // Regression: the fix only rejects `.?name(`; every legal optional and call form is unchanged.
    assertEquals(2L, Cel.compile("[1, 2].size()").evaluate());
    assertEquals("b", Cel.compile("{'a': 'b'}.?a.orValue('z')").evaluate());
    assertEquals(true, Cel.compile("{'a': 'b'}.?a.hasValue()").evaluate());
    assertEquals(false, Cel.compile("{'a': 'b'}.?missing.hasValue()").evaluate());
    assertEquals(1L, Cel.compile("[1, 2][?0].orValue(0)").evaluate());
    assertEquals(0L, Cel.compile("[1, 2][?9].orValue(0)").evaluate());
    // A member call on an optional-select result (`.hasValue()`, not `.?hasValue()`) is legal.
    assertEquals(true, Cel.compile("optional.of(1).hasValue()").evaluate());
    // Dangling `.?` (no field) is still rejected, unchanged.
    assertEquals(
        CelException.Code.SYNTAX,
        assertThrows(CelException.class, () -> Cel.compile("x.?")).code());
  }

  @Test
  public void loneTrailingCommaIsAnEmptyAggregate() {
    // Primary = "[" [ExprList] [","] "]" | "{" [MapInits] [","] "}" admits a lone comma.
    assertEquals(List.of(), Cel.compile("[,]").evaluate());
    assertEquals(Map.of(), Cel.compile("{,}").evaluate());
    assertEquals(0L, Cel.compile("google.protobuf.Int64Value{,}").evaluate());
    for (String source :
        List.of("[,1]", "[1,,]", "{,'a':1}", "google.protobuf.Int64Value{,value:1}"))
      assertEquals(
          source,
          CelException.Code.SYNTAX,
          assertThrows(CelException.class, () -> Cel.compile(source)).code());
  }
}
