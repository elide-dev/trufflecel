package dev.trufflecel;

import static dev.trufflecel.CanonicalAst.*;
import static org.junit.Assert.*;

import com.google.protobuf.Message;
import java.util.*;
import org.junit.Test;

/**
 * Regression tests for nested {@code macro_calls} entries being dropped during canonical AST
 * round-trip.
 *
 * <p>Before the fix, {@link CanonicalAst}'s {@code attachMacroCalls} recursed into a node's
 * children only when the node itself had no {@code macro_calls} entry. When a macro expansion site
 * was nested inside another macro's expansion subtree, the inner site's {@code macroCall} metadata
 * was never attached, and {@link CanonicalAst#parsed} silently dropped its {@code macro_calls}
 * entry on re-export — diverging from what {@link CanonicalAst#parse} itself produces for the same
 * source.
 */
public final class NestedMacroReproTest {
  private static final Environment ENV = Cel.newBuilder().build();

  /** Extract the set of {@code macro_calls} keys from a {@code ParsedExpr}/{@code CheckedExpr}. */
  private static Set<Long> macroCallKeys(Message parsed) {
    var keys = new HashSet<Long>();
    for (Message entry : messages(child(parsed, "source_info"), "macro_calls"))
      keys.add((Long) field(entry, "key"));
    return keys;
  }

  /**
   * Every {@code macro_calls} key must identify a comprehension node in the expr tree, and that
   * node must carry the attached {@code macroCall} metadata after import.
   */
  private static void assertAllMacroCallsAttached(Message parsed, Ast tree) {
    for (long key : macroCallKeys(parsed)) {
      var node = tree.find(key);
      assertTrue("macro_calls key " + key + " not found in expr tree", node.isPresent());
      assertNotNull(
          "macro_calls key " + key + " has null macroCall after import", node.get().macroCall());
    }
  }

  @Test
  public void nestedMacrosPreserveAllMacroCallsKeysOnRoundTrip() {
    String source = "[1,2].map(x, [3].exists(y, y == x))";
    Message parsed = CanonicalAst.parse(ENV, source);
    Set<Long> originalKeys = macroCallKeys(parsed);
    assertEquals("parse should emit an entry for each expanded macro", 2, originalKeys.size());
    Ast tree = CanonicalAst.ast(ENV, parsed);
    assertAllMacroCallsAttached(parsed, tree);
    Message reexported = CanonicalAst.parsed(tree);
    assertEquals(
        "parsed(ast(...)) must preserve all macro_calls keys",
        originalKeys,
        macroCallKeys(reexported));
  }

  @Test
  public void chainedMacrosPreserveAllMacroCallsKeysOnRoundTrip() {
    String source = "[1,2].map(v, v + 1).exists(x, x > 2)";
    Message parsed = CanonicalAst.parse(ENV, source);
    Set<Long> originalKeys = macroCallKeys(parsed);
    assertEquals(2, originalKeys.size());
    Ast tree = CanonicalAst.ast(ENV, parsed);
    assertAllMacroCallsAttached(parsed, tree);
    Message reexported = CanonicalAst.parsed(tree);
    assertEquals(originalKeys, macroCallKeys(reexported));
  }

  @Test
  public void flatMacroRoundTripsAllMacroCallsKeys() {
    String source = "[1,2].exists(v, v > 1)";
    Message parsed = CanonicalAst.parse(ENV, source);
    Set<Long> originalKeys = macroCallKeys(parsed);
    assertEquals(1, originalKeys.size());
    Ast tree = CanonicalAst.ast(ENV, parsed);
    assertAllMacroCallsAttached(parsed, tree);
    Message reexported = CanonicalAst.parsed(tree);
    assertEquals(originalKeys, macroCallKeys(reexported));
  }

  @Test
  public void deeplyNestedMacrosPreserveAllKeys() {
    String source = "[1,2].map(x, [3].filter(y, [4].exists(z, z == y)).exists(w, w == x))";
    Message parsed = CanonicalAst.parse(ENV, source);
    Set<Long> originalKeys = macroCallKeys(parsed);
    assertTrue("expected multiple macro_calls entries", originalKeys.size() >= 3);
    Ast tree = CanonicalAst.ast(ENV, parsed);
    assertAllMacroCallsAttached(parsed, tree);
    Message reexported = CanonicalAst.parsed(tree);
    assertEquals(originalKeys, macroCallKeys(reexported));
  }

  @Test
  public void roundTripPreservesEvaluationAndUnparseSemantics() {
    for (String source :
        List.of(
            "[1,2].map(x, [3].exists(y, y == x))",
            "[1,2].map(v, v + 1).exists(x, x > 2)",
            "[1,2].exists(v, v > 1)",
            "[1,2,3].all(v, [1].exists(x, x == v))")) {
      Message parsed = CanonicalAst.parse(ENV, source);
      Object expected = ENV.compile(source).evaluate();
      Ast tree = CanonicalAst.ast(ENV, parsed);
      Message reexported = CanonicalAst.parsed(tree);
      assertEquals(source + " reexported eval", expected, program(ENV, reexported).evaluate());
      assertEquals(source + " tree unparse", expected, ENV.compile(tree.unparse()).evaluate());
      assertEquals(
          source + " reexported unparse",
          expected,
          ENV.compile(unparse(ENV, reexported)).evaluate());
    }
  }

  @Test
  public void everyExportedMacroCallKeyCorrespondsToExprTreeNode() {
    for (String source :
        List.of(
            "[1,2].map(x, [3].exists(y, y == x))",
            "[1,2].map(v, v + 1).exists(x, x > 2)",
            "[1,2].exists(v, v > 1)")) {
      Message parsed = CanonicalAst.parse(ENV, source);
      Ast tree = CanonicalAst.ast(ENV, parsed);
      Message reexported = CanonicalAst.parsed(tree);
      Set<Long> exprIds = new HashSet<>();
      for (Ast.Node node : tree.nodes()) exprIds.add(node.id());
      for (long key : macroCallKeys(reexported))
        assertTrue(
            "re-exported macro_calls key " + key + " dangles (no expr node)",
            exprIds.contains(key));
    }
  }
}
