package dev.trufflecel;

import static java.util.Objects.requireNonNull;
import static org.junit.Assert.*;

import org.junit.Test;

public final class ParserRecoveryTest {
  private static int[] shifted(String source) {
    int[] offsets = new int[source.length() + 1];
    for (int i = 0; i < offsets.length; i++) offsets[i] = i + 17;
    return offsets;
  }

  // The Parser constructor lexes the first token, so for inputs such as @ or '\q' construction,
  // not parse(), throws: these helpers keep both inside a single assertThrows call.
  private static ExprNode parsePlain(String source, Environment env) {
    return new Parser(source, env).parse();
  }

  private static ExprNode parseShifted(String source, Environment env) {
    return new Parser(source, env, shifted(source)).parse();
  }

  @Test
  public void embeddedExpressionsRetainOriginalSourceOffsets() {
    Environment env = Cel.newBuilder().build();
    String expression = "[1].map(x, x + 1)";
    ExprNode plain = new Parser(expression, env).parse();
    ExprNode embedded = new Parser(expression, env, shifted(expression)).parse();
    var left = Ast.preorder(Ast.snapshot(plain));
    var right = Ast.preorder(Ast.snapshot(embedded));
    for (int i = 0; i < left.size(); i++)
      assertEquals(left.get(i).offset() + 17, right.get(i).offset());
    assertEquals(17, embedded.sourceStart);
    assertEquals(17 + expression.length(), embedded.sourceEnd);
    assertEquals(
        requireNonNull(plain.bindings)[0].sourceStart + 17,
        requireNonNull(embedded.bindings)[0].sourceStart);
    for (String invalid :
        java.util.List.of(
            "[1 + , 2 + ]",
            "@",
            "'\\q'",
            "1 + @",
            "9223374407370955808",
            "[",
            // Lexer errors inside string/bytes/raw/backquoted scanners report the literal start;
            // they must remap through `offsets[]` like other diagnostics, not report the previous
            // token's already-mapped offset.
            "'ab",
            "x + 'abc",
            "x + b'ab",
            "x + r'ab",
            "x + '\\4'",
            "x + '\\uD800'",
            "a.``",
            "a.`no close",
            "b'ab",
            "r'ab")) {
      CelException normal = assertThrows(CelException.class, () -> parsePlain(invalid, env));
      CelException shifted = assertThrows(CelException.class, () -> parseShifted(invalid, env));
      assertEquals(invalid, normal.issues().size(), shifted.issues().size());
      for (int i = 0; i < normal.issues().size(); i++)
        assertEquals(
            invalid, normal.issues().get(i).offset() + 17, shifted.issues().get(i).offset());
    }
  }

  @Test
  public void independentEntriesReportSeveralErrors() {
    Environment env = Cel.newBuilder().inferVariables(true).build();
    for (String source :
        new String[] {
          "[1 + , 2 + ]",
          "f(1 + , 2 + )",
          "{'a': , 'b': }",
          "Thing{a: ,b: }",
          "{'a' 1, 'b' 2}",
          "Thing{1:1,2:2}"
        }) {
      CelException error = assertThrows(CelException.class, () -> env.compile(source));
      assertEquals(source, CelException.Code.SYNTAX, error.code());
      assertTrue(source + " " + error.getMessage(), error.issues().size() >= 2);
      for (CelException.Issue issue : error.issues()) assertTrue(issue.line() > 0);
    }
    String manyEmptyArguments = "f(" + ", ".repeat(200) + ")";
    CelException bounded = assertThrows(CelException.class, () -> env.compile(manyEmptyArguments));
    assertEquals(100, bounded.issues().size());
    var tiny = Cel.newBuilder().maxAstNodes(2).build();
    assertEquals(
        CelException.Code.RESOURCE_EXHAUSTED,
        assertThrows(CelException.class, () -> tiny.compile("[1 + , 2 + , 3 + ]")).code());
    assertThrows(CelException.class, () -> env.compile("[1 + , 2 + @]"));
    assertThrows(CelException.class, () -> env.compile("[1 + , 2 +"));
    assertThrows(CelException.class, () -> env.compile("{'a' (1+2), 'b': }"));
    assertEquals(java.util.List.of(1L, 2L), env.compile("[1,2]").evaluate());
    var calls = new java.util.concurrent.atomic.AtomicInteger();
    Environment custom =
        Cel.newBuilder()
            .macro(
                Macro.global(
                    "f",
                    1,
                    (c, t, a) -> {
                      calls.incrementAndGet();
                      return a.get(0);
                    }))
            .build();
    assertThrows(CelException.class, () -> custom.compile("f(1 + )"));
    assertEquals(0, calls.get());
  }
}
