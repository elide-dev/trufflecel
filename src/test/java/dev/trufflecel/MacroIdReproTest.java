package dev.trufflecel;

import static dev.trufflecel.CanonicalAst.*;
import static org.junit.Assert.*;

import com.google.protobuf.Message;
import java.util.*;
import org.junit.Test;

/**
 * Regression tests for macro-call metadata node ID collisions ( Ast.assign / assignMacro ).
 *
 * <p>Before the fix, {@code Ast}'s ID assignment never processed {@code macroCall} subtrees: parsed
 * trees left metadata IDs at 0, and imported trees retained {@link CanonicalAst.MacroSource}'s
 * per-call 1..N counter, colliding head-on with the main expression tree's IDs. When a validator
 * walked metadata via {@link Validator.Context#type}, the flat ID map resolved to foreign types.
 */
public final class MacroIdReproTest {

  /** Recursively collect every node, descending into both children and macroCall subtrees. */
  private static List<Ast.Node> allNodes(Ast.Node root) {
    var result = new ArrayList<Ast.Node>();
    var pending = new ArrayDeque<Ast.Node>();
    pending.push(root);
    while (!pending.isEmpty()) {
      Ast.Node node = pending.pop();
      result.add(node);
      if (node.macroCall() != null) pending.push(node.macroCall());
      for (int i = node.children().size() - 1; i >= 0; i--) pending.push(node.children().get(i));
    }
    return result;
  }

  /** Collect only macroCall metadata nodes (nodes inside macroCall subtrees). */
  private static List<Ast.Node> macroNodes(Ast.Node root) {
    var result = new ArrayList<Ast.Node>();
    var pending = new ArrayDeque<Ast.Node>();
    pending.push(root);
    while (!pending.isEmpty()) {
      Ast.Node node = pending.pop();
      for (Ast.Node child : node.children()) pending.push(child);
      if (node.macroCall() != null) collectMacroTree(node.macroCall(), result);
    }
    return result;
  }

  private static void collectMacroTree(Ast.Node node, List<Ast.Node> out) {
    out.add(node);
    for (Ast.Node child : node.children()) collectMacroTree(child, out);
  }

  private static Environment macroEnv() {
    return Cel.newBuilder()
        .variable("x", CelType.STRING)
        .variable("y", CelType.INT)
        .macro(
            Macro.receiver(
                "twice",
                0,
                (ctx, target, args) -> {
                  var t = Objects.requireNonNull(target);
                  return Ast.Node.call("+", t, t);
                }))
        .build();
  }

  // -- Parsed tree path: custom macros set macroCall on the ExprNode ----

  @Test
  public void parsedTreeAssignsUniqueMacroCallIds() {
    var env = macroEnv();
    Ast tree = Ast.parse(env, "[x.twice(), y.twice()]");
    var main = new HashSet<Long>();
    for (Ast.Node node : tree.nodes()) {
      assertTrue("main tree id must be positive: " + node.id(), node.id() > 0);
      assertTrue("duplicate main tree id " + node.id(), main.add(node.id()));
    }
    var macros = macroNodes(tree.root());
    assertFalse("expected macroCall metadata", macros.isEmpty());
    var macroIds = new HashSet<Long>();
    for (Ast.Node node : macros) {
      assertTrue("macroCall id must be positive (was 0 before fix): " + node.id(), node.id() > 0);
      assertTrue("duplicate macroCall id " + node.id(), macroIds.add(node.id()));
    }
    var intersection = new HashSet<>(main);
    intersection.retainAll(macroIds);
    assertTrue("macroCall IDs collide with main tree IDs: " + intersection, intersection.isEmpty());
  }

  @Test
  public void parsedTreeValidatorSeesDynForMacroCallMetadata() {
    var env = macroEnv();
    Ast tree = Ast.parse(env, "[x.twice(), y.twice()]");
    var metaTypes = new LinkedHashMap<Long, CelType>();
    Environment withValidator =
        env.toBuilder()
            .validator(context -> {
              for (Ast.Node meta : macroNodes(context.root())) {
                metaTypes.put(meta.id(), context.type(meta));
              }
              return List.of();
            })
            .build();
    tree.compile(withValidator);
    assertFalse("validator traversed macroCall metadata", metaTypes.isEmpty());
    for (var entry : metaTypes.entrySet()) {
      assertEquals(
          "metadata id " + entry.getKey() + " resolved to " + entry.getValue() + " instead of dyn",
          CelType.DYN,
          entry.getValue());
    }
  }

  // -- Imported tree path: CanonicalAst.attachMacroCalls + MacroSource  ----

  @Test
  public void importedTreeAssignsUniqueMacroCallIds() {
    var env = macroEnv();
    Message parsed = CanonicalAst.parse(env, "[x.twice(), y.twice()]");
    Ast tree = CanonicalAst.ast(env, parsed);
    var main = new HashSet<Long>();
    for (Ast.Node node : tree.nodes()) {
      assertTrue("main tree id must be positive", node.id() > 0);
      assertTrue("duplicate main tree id " + node.id(), main.add(node.id()));
    }
    var macros = macroNodes(tree.root());
    assertFalse("expected macroCall metadata", macros.isEmpty());
    var macroIds = new HashSet<Long>();
    for (Ast.Node node : macros) {
      assertTrue(
          "macroCall id must be positive (collided before fix): " + node.id(), node.id() > 0);
      assertTrue("duplicate macroCall id " + node.id(), macroIds.add(node.id()));
    }
    var intersection = new HashSet<>(main);
    intersection.retainAll(macroIds);
    assertTrue("macroCall IDs collide with main tree IDs: " + intersection, intersection.isEmpty());
  }

  @Test
  public void importedTreeValidatorSeesDynForMacroCallMetadata() {
    var env = macroEnv();
    Message parsed = CanonicalAst.parse(env, "[x.twice(), y.twice()]");
    Ast tree = CanonicalAst.ast(env, parsed);
    var metaTypes = new LinkedHashMap<Long, CelType>();
    Environment withValidator =
        env.toBuilder()
            .validator(context -> {
              for (Ast.Node meta : macroNodes(context.root())) {
                metaTypes.put(meta.id(), context.type(meta));
              }
              return List.of();
            })
            .build();
    tree.compile(withValidator);
    assertFalse("validator traversed macroCall metadata", metaTypes.isEmpty());
    for (var entry : metaTypes.entrySet()) {
      assertEquals(
          "metadata id " + entry.getKey() + " resolved to " + entry.getValue() + " instead of dyn",
          CelType.DYN,
          entry.getValue());
    }
  }

  // -- Round-trip export/import ----

  @Test
  public void roundTripExportImportPreservesMacroCallIdDisjointness() {
    var env = macroEnv();
    Ast original = Ast.parse(env, "[x.twice(), y.twice()]");
    Message exported = CanonicalAst.parsed(original);
    Ast reimported = CanonicalAst.ast(env, exported);
    var main = new HashSet<Long>();
    for (Ast.Node node : reimported.nodes()) assertTrue(main.add(node.id()));
    var macros = macroNodes(reimported.root());
    assertFalse(macros.isEmpty());
    var macroIds = new HashSet<Long>();
    for (Ast.Node node : macros) assertTrue(macroIds.add(node.id()));
    var intersection = new HashSet<>(main);
    intersection.retainAll(macroIds);
    assertTrue("re-imported macroCall IDs collide: " + intersection, intersection.isEmpty());
  }

  // -- Directly constructed trees with colliding macroCall IDs ----

  @Test
  public void manualMacroCallWithExplicitCollisionGetsFreshId() {
    Ast.Node call = Ast.Node.call("f", Ast.Node.identifier("x"));
    // Simulate imported metadata with IDs that would collide with the main tree.
    Ast.Node collidingMacro =
        new Ast.Node(
            1,
            Ast.Kind.CALL,
            "macro",
            false,
            List.of(new Ast.Node(2, Ast.Kind.IDENT, "arg", null, List.of(), false, -1)),
            false,
            -1);
    Ast.Node root =
        new Ast.Node(0, Ast.Kind.CALL, "f", false, List.of(call), false, -1, false, collidingMacro);
    Ast tree = Ast.of(root);
    var all = allNodes(tree.root());
    var ids = new HashSet<Long>();
    for (Ast.Node node : all) {
      assertTrue("id must be positive: " + node.id(), node.id() > 0);
      assertTrue("duplicate id " + node.id(), ids.add(node.id()));
    }
  }

  @Test
  public void nestedMacroMetadataGetsUniqueIds() {
    var env = macroEnv();
    Ast tree = Ast.parse(env, "x.twice().twice()");
    var all = allNodes(tree.root());
    var ids = new HashSet<Long>();
    for (Ast.Node node : all) {
      assertTrue("id must be positive: " + node.id(), node.id() > 0);
      assertTrue("duplicate id " + node.id(), ids.add(node.id()));
    }
  }

  @Test
  public void frozenTreeIdOverflowCheckAppliesToMetadata() {
    Ast.Node maxId =
        new Ast.Node(Long.MAX_VALUE - 1, Ast.Kind.IDENT, "x", null, List.of(), false, -1);
    Ast.Node maxMacro = new Ast.Node(0, Ast.Kind.CALL, "m", false, List.of(), false, -1);
    // The root keeps an explicit id so the main-tree assignment succeeds; only the metadata
    // assignment reaches the exhausted counter.
    Ast.Node root =
        new Ast.Node(1, Ast.Kind.CALL, "f", false, List.of(maxId), false, -1, false, maxMacro);
    var thrown = assertThrows(IllegalArgumentException.class, () -> Ast.of(root));
    assertEquals("expression id overflow", thrown.getMessage());
  }
}
