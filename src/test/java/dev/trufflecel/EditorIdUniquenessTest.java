package dev.trufflecel;

import static org.junit.Assert.*;

import java.util.List;
import org.junit.Test;

/**
 * Regression tests for expression-id uniqueness validation in {@link Ast.Editor}.
 *
 * <p>{@code Editor.replace}/{@code Editor.transform} must reject edits that would leave the tree
 * with two nodes sharing the same positive id; otherwise an id-addressed {@code replace(id, ...)}
 * silently rewrites every matching node. These tests guard both the rejection and the happy paths
 * (fresh id-0 nodes and legitimate same-id swaps) so the validation is neither absent nor
 * over-aggressive.
 */
public final class EditorIdUniquenessTest {

  // eq(<ident>, 1): Ast.assign provisions positive ids bottom-up, so the IDENT gets id 1, the
  // CONSTANT gets id 2, and the enclosing CALL gets id 3.
  private static Ast eq(String identName) {
    return Ast.of(Ast.Node.call("eq", Ast.Node.identifier(identName), Ast.Node.literal(1L)));
  }

  private static Ast.Node ident(Ast tree, long id) {
    return tree.find(id).orElseThrow();
  }

  @Test
  public void replaceRejectsDuplicateIdAtEditTime() {
    Ast tree = eq("x");
    Ast.Node capturedIdent = ident(tree, 1);
    Ast.Editor editor = tree.editor();
    var thrown =
        assertThrows(IllegalArgumentException.class, () -> editor.replace(2, capturedIdent));
    String message = thrown.getMessage();
    assertNotNull(message);
    assertTrue(message.contains("duplicate expression id"));
    assertTrue(message.contains("1"));
  }

  @Test
  public void rejectedEditIsNotRetainedSoSubsequentReplaceTargetsSingleNode() {
    // Before the fix the duplicate-introducing edit was accepted; a later replace(1, ...) then
    // overwrote both id-1 positions, yielding eq(42, 42) with no error. The rejecting edit must
    // not be retained, so the editor stays usable and the follow-up touches only one node.
    Ast tree = eq("x");
    Ast.Node capturedIdent = ident(tree, 1);
    Ast.Editor editor = tree.editor();
    assertThrows(IllegalArgumentException.class, () -> editor.replace(2, capturedIdent));
    Ast result = editor.replace(1, Ast.Node.literal(42L)).freeze();
    assertEquals("eq(42, 1)", result.unparse());
  }

  @Test
  public void transformRejectsDuplicateIdAtEditTime() {
    Ast tree = eq("x");
    Ast.Node capturedIdent = ident(tree, 1);
    Ast.Editor editor = tree.editor();
    var thrown =
        assertThrows(
            IllegalArgumentException.class,
            () -> editor.transform(n -> n.id() == 2 ? capturedIdent : n));
    String message = thrown.getMessage();
    assertNotNull(message);
    assertTrue(message.contains("duplicate expression id"));
    assertEquals("eq(x, 1)", editor.freeze().unparse());
  }

  @Test
  public void replaceAcceptsFreshIdZeroNode() {
    Ast tree = eq("x");
    Ast result = tree.editor().replace(1, Ast.Node.literal(42L)).freeze();
    assertEquals("eq(42, 1)", result.unparse());
    assertEquals(42L, result.root().children().get(0).value());
  }

  @Test
  public void replaceAcceptsSameIdCleanSwap() {
    // Replacing a node with another carrying the same id is a single-position swap, not a
    // collision: the resulting tree still has exactly one node with that id.
    Ast treeA = eq("x");
    Ast treeB = eq("y");
    Ast swapped = treeA.editor().replace(1, ident(treeB, 1)).freeze();
    assertEquals("eq(y, 1)", swapped.unparse());
    assertEquals(1L, swapped.find(1).orElseThrow().id());
  }

  @Test
  public void replaceRejectsDuplicateIdDeepInReplacementSubtree() {
    Ast.Node a = new Ast.Node(9, Ast.Kind.IDENT, "a", null, List.of(), false, -1);
    Ast.Node b = new Ast.Node(9, Ast.Kind.IDENT, "b", null, List.of(), false, -1);
    Ast.Node replacement = Ast.Node.list(a, b);
    Ast.Editor editor = eq("x").editor();
    var thrown =
        assertThrows(IllegalArgumentException.class, () -> editor.replace(2, replacement));
    String message = thrown.getMessage();
    assertNotNull(message);
    assertTrue(message.contains("duplicate expression id"));
    assertTrue(message.contains("9"));
  }
}
