package dev.trufflecel;

import static java.util.Objects.requireNonNull;
import static org.junit.Assert.*;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.Test;

/**
 * Regression coverage for source locations of CEL expressions embedded inside quoted YAML scalars.
 * Reported bug: {@link ConfigurationData} paired the YAML-decoded quoted scalar with a raw document
 * base offset, so diagnostics on tokens past the first YAML line fold drifted left by the
 * folded-region size; the caret landed on indentation instead of the defect.
 */
// jspecify is not yet a dependency (dev.trufflecel is not @NullMarked package-by-package;
// see docs/TRUFFLECHECK_BASELINE.md), so this top-level test class is not @NullMarked.
@SuppressWarnings("RequireExplicitNullMarking")
public class QuotedFoldReproTest {

  private static void assertDocumentLocation(String yaml, CelException error, String token) {
    int offset = yaml.indexOf(token);
    assertTrue("token '" + token + "' must occur in the policy", offset >= 0);
    assertEquals(yaml.indexOf(token), error.offset());
    int lineStart = yaml.lastIndexOf('\n', offset - 1) + 1;
    int line = 1;
    for (int i = 0; i < offset; i++) {
      if (yaml.charAt(i) == '\n') line++;
    }
    assertEquals(line, error.line());
    assertEquals(offset - lineStart + 1, error.column());
  }

  private static Optional<Ast.Node> find(Ast.Node node, String call) {
    if (node.kind() == Ast.Kind.CALL && node.name().equals(call)) return Optional.of(node);
    return node.children().stream()
        .map(child -> find(child, call))
        .flatMap(Optional::stream)
        .findFirst();
  }

  @Test
  public void foldedDoubleQuotedConditionReportsExactDocumentOffsets() {
    // Condition's decoded value is `AA + undeclared`, but YAML folds `\n` + indentation into a
    // single space, so the raw interior is `AA +\n      undeclared`. Declaring `AA` leaves
    // `undeclared` as the only diagnostic, which must point at its true document position.
    var env = Cel.newBuilder().variable("AA", CelType.INT).build();
    String yaml =
        """
        name: fold
        rule:
          match:
            - condition: "AA +
              undeclared"
              output: 'true'
        """;
    var error = assertThrows(CelException.class, () -> PolicyCompiler.compile(env, yaml));
    assertDocumentLocation(yaml, error, "undeclared");
    assertEquals(CelException.OffsetEncoding.UTF16, error.offsetEncoding());
    assertTrue(error.format(yaml), error.format(yaml).endsWith("      undeclared\"\n      ^"));
  }

  @Test
  public void controlSingleLineQuotedScalarHasNoLocationDrift() {
    // A single-line quoted scalar without escapes decodes to its raw interior, so offsets stay
    // exact both before and after the fix; this isolates folding, not quoting, as the trigger.
    var env = Cel.newBuilder().variable("AA", CelType.INT).build();
    String yaml =
        """
        name: control
        rule:
          match:
            - condition: "AA + undeclared"
              output: 'true'
        """;
    var error = assertThrows(CelException.class, () -> PolicyCompiler.compile(env, yaml));
    assertDocumentLocation(yaml, error, "undeclared");
  }

  @Test
  public void foldedSingleQuotedConditionReportsExactDocumentOffsets() {
    // Single-quoted scalars fold by the same YAML rule; `''` would be an escape, but absent it the
    // raw interior tokenizes identically and keeps document-accurate offsets.
    var env = Cel.newBuilder().variable("AA", CelType.INT).build();
    String yaml =
        """
        name: fold-single
        rule:
          match:
            - condition: 'AA +
              undeclared'
              output: 'true'
        """;
    var error = assertThrows(CelException.class, () -> PolicyCompiler.compile(env, yaml));
    assertDocumentLocation(yaml, error, "undeclared");
  }

  @Test
  public void validatorFindingOnFoldedTokenReportsExactDocumentOffsets() {
    var env =
        Cel.newBuilder()
            .variable("x", CelType.INT)
            .validator(context -> {
              Ast.Node and =
                  find(context.root(), "&&")
                      .orElseThrow(() -> new AssertionError("root tree must contain &&"));
              return List.of(context.issue(and, CelException.Code.TYPE, "validator finding"));
            })
            .build();
    String yaml =
        """
        name: validator
        rule:
          match:
            - condition: "x > 0
                &&
              x < 1"
              output: 'true'
        """;
    var error = assertThrows(CelException.class, () -> PolicyCompiler.compile(env, yaml));
    assertDocumentLocation(yaml, error, "&&");
  }

  @Test
  public void escapedDoubleQuotedScalarsStillParseAgainstTheDecodedValue() {
    var env = Cel.newBuilder().variable("x", CelType.BOOL).build();
    // The YAML scalar spells `true` via a unicode escape; the raw interior carries the backslash
    // escape, which the CEL parser cannot tokenize outside string literals, so the decoded value
    // must remain the parser source. Using a non-constant `x` keeps the first choice
    // non-unconditional. The regression guard is that the policy still parses and evaluates; the
    // raw interior would not.
    String clean =
        """
        name: escape-clean
        rule:
          match:
            - condition: "tr\\u0075e && x"
              output: "'yes'"
            - output: "'no'"
        """;
    assertEquals("yes", PolicyCompiler.compile(env, clean).evaluate(Map.of("x", true)));
    assertEquals("no", PolicyCompiler.compile(env, clean).evaluate(Map.of("x", false)));
    // A folded, escaped scalar must still parse against the decoded value too.
    String folded =
        """
        name: escape-fold
        rule:
          match:
            - condition: "tr\\u0075e &&
                x"
              output: "'yes'"
            - output: "'no'"
        """;
    assertEquals("yes", PolicyCompiler.compile(env, folded).evaluate(Map.of("x", true)));
    assertEquals("no", PolicyCompiler.compile(env, folded).evaluate(Map.of("x", false)));
    // A diagnostic in an escaped quoted scalar must still be a checker finding, not a SYNTAX
    // error from a raw-interior backslash leaking into tokenization.
    String diagnostic =
        """
        name: escape-diag
        rule:
          match:
            - condition: "tr\\u0075e && undeclared"
              output: "'true'"
        """;
    var error = assertThrows(CelException.class, () -> PolicyCompiler.compile(env, diagnostic));
    assertNotEquals(CelException.Code.SYNTAX, error.code());
    assertTrue(requireNonNull(error.getMessage()), error.getMessage().contains("undeclared"));
    assertDocumentLocation(diagnostic, error, "undeclared");
  }

  @Test
  public void escapedSingleQuotedScalarsStillParseAgainstTheDecodedValue() {
    var env = Cel.newBuilder().variable("x", CelType.STRING).build();
    // `''` is the only escaped sequence in a single-quoted YAML scalar and decodes to one
    // `'`; in a CEL string the raw `''` would survive as two quote chars, so the decoded value
    // must remain the parser source to preserve the YAML-decoded CEL semantics.
    String clean =
        """
        name: escape-single
        rule:
          match:
            - condition: 'x == "isn''t"'
              output: "'yes'"
            - output: "'no'"
        """;
    assertEquals("yes", PolicyCompiler.compile(env, clean).evaluate(Map.of("x", "isn't")));
    assertEquals("no", PolicyCompiler.compile(env, clean).evaluate(Map.of("x", "isn''t")));
    // A diagnostic in an escaped single-quoted scalar must still be a checker finding too.
    String diagnostic =
        """
        name: escape-single-diag
        rule:
          match:
            - condition: 'x == "isn''t" && undeclared'
              output: "'true'"
        """;
    var error = assertThrows(CelException.class, () -> PolicyCompiler.compile(env, diagnostic));
    assertNotEquals(CelException.Code.SYNTAX, error.code());
    assertTrue(requireNonNull(error.getMessage()), error.getMessage().contains("undeclared"));
    assertDocumentLocation(diagnostic, error, "undeclared");
  }

  @Test
  public void foldedWhitespaceInsideCelStringLiteralsKeepsTheDecodedValue() {
    var env = Cel.newBuilder().build();
    // YAML folds the line break, trailing whitespace and continuation indentation into one space
    // inside the CEL string, so each policy evaluates to its YAML-decoded string.
    String doubleQuoted =
        """
        name: fold-literal
        rule:
          match:
            - output: "'hello
                world'"
        """;
    assertEquals("hello world", PolicyCompiler.compile(env, doubleQuoted).evaluate(Map.of()));
    String singleQuoted =
        """
        name: fold-literal-single
        rule:
          match:
            - output: '"hello   \t
                world" + "isn''t"'
        """;
    assertEquals("hello worldisn't", PolicyCompiler.compile(env, singleQuoted).evaluate(Map.of()));
    String plain =
        """
        name: fold-literal-plain
        rule:
          match:
            - output: string(1) + 'hello
                world'
        """;
    assertEquals("1hello world", PolicyCompiler.compile(env, plain).evaluate(Map.of()));
    // A triple-quoted CEL string accepts raw line breaks, so the raw interior would silently
    // change its value instead of failing.
    String triple =
        """
        name: fold-literal-triple
        rule:
          match:
            - output: "'''hello
                world'''"
        """;
    assertEquals("hello world", PolicyCompiler.compile(env, triple).evaluate(Map.of()));
    // Blank lines fold to line feeds and escapes decode; both are part of the CEL string.
    String escaped =
        """
        name: fold-literal-escaped
        rule:
          match:
            - output: "'''a

                b\\tc''' + \\"\\\\\\\\\\" + 'x\\u00e9\\U0001F600\\x41\\
                \\
                y'"
        """;
    assertEquals("a\nb\tc\\xé😀Ay", PolicyCompiler.compile(env, escaped).evaluate(Map.of()));
  }

  @Test
  public void foldedLineCommentExtendsToTheEndOfTheDecodedExpression() {
    var env = Cel.newBuilder().variable("x", CelType.BOOL).build();
    // YAML folds the comment's line break into a space, so the decoded expression is
    // `x // comment || true`: the comment swallows `|| true` and the condition is just `x`.
    String yaml =
        """
        name: fold-comment
        rule:
          match:
            - condition: "x // comment
                || true"
              output: "'yes'"
            - output: "'no'"
        """;
    assertEquals("yes", PolicyCompiler.compile(env, yaml).evaluate(Map.of("x", true)));
    assertEquals("no", PolicyCompiler.compile(env, yaml).evaluate(Map.of("x", false)));
  }

  @Test
  public void foldedLiteralsAndEscapesKeepExactDocumentOffsets() {
    var env = Cel.newBuilder().variable("x", CelType.BOOL).build();
    // Tokens after a folded literal, a decoded escape or a doubled quote still map exactly.
    String doubleQuoted =
        """
        name: fold-literal-diag
        rule:
          match:
            - condition: "x == ('hello
                world\\u00e9\\U0001F600' == \\"a\\") && undeclared"
              output: "'true'"
        """;
    var error = assertThrows(CelException.class, () -> PolicyCompiler.compile(env, doubleQuoted));
    assertDocumentLocation(doubleQuoted, error, "undeclared");
    String singleQuoted =
        """
        name: fold-literal-single-diag
        rule:
          match:
            - condition: 'x == ("isn''t
                it" == "a") && undeclared'
              output: "'true'"
        """;
    error = assertThrows(CelException.class, () -> PolicyCompiler.compile(env, singleQuoted));
    assertDocumentLocation(singleQuoted, error, "undeclared");
    String plain =
        """
        name: fold-literal-plain-diag
        rule:
          match:
            - condition: x == ('hello
                world' == 'a') && undeclared
              output: "'true'"
        """;
    error = assertThrows(CelException.class, () -> PolicyCompiler.compile(env, plain));
    assertDocumentLocation(plain, error, "undeclared");
    // Lexer failures after a fold use the same document positions.
    String lexer =
        """
        name: fold-lexer-diag
        rule:
          match:
            - condition: "x &&
                $"
              output: "'true'"
        """;
    error = assertThrows(CelException.class, () -> PolicyCompiler.compile(env, lexer));
    assertEquals(CelException.Code.SYNTAX, error.code());
    assertDocumentLocation(lexer, error, "$");
  }

  @Test
  public void carriageReturnFoldsAndEscapedLineBreaksKeepExactDocumentOffsets() {
    var env = Cel.newBuilder().variable("x", CelType.BOOL).build();
    // An escaped line break joins lines without a space; a blank line folds to a line feed; and
    // trailing whitespace before a CRLF break is dropped.
    String yaml =
        """
        name: crlf
        rule:
          match:
            - condition: "x \\
                &&\t

                undeclared"
              output: "'true'"
        """
            .replace("\n", "\r\n");
    var error = assertThrows(CelException.class, () -> PolicyCompiler.compile(env, yaml));
    assertDocumentLocation(yaml, error, "undeclared");
    String crlf =
        """
        name: crlf-literal
        rule:
          match:
            - output: "'a\\
                \\
                b' + 'c
                d'"
        """
            .replace("\n", "\r\n");
    assertEquals("ab" + "c d", PolicyCompiler.compile(env, crlf).evaluate(Map.of()));
  }
}
