package dev.trufflecel;

import static org.junit.Assert.*;

import java.util.*;
import org.jspecify.annotations.Nullable;
import org.junit.Test;

public final class AstValidationTest {
  private static final Ast.Node ONE = Ast.Node.literal(1);

  private static Ast.Node node(Ast.Kind kind, @Nullable Object value, Ast.Node... children) {
    return new Ast.Node(0, kind, "", value, List.of(children), false, -1);
  }

  @Test
  public void editedTreesRejectMalformedShapesBeforeCompilation() {
    for (Ast.Node malformed :
        List.of(
            node(Ast.Kind.CONSTANT, null),
            node(Ast.Kind.CONSTANT, List.of("x")),
            node(Ast.Kind.CONSTANT, 1L, ONE),
            node(Ast.Kind.IDENT, null),
            new Ast.Node(0, Ast.Kind.IDENT, "x", null, List.of(ONE), false, -1),
            node(Ast.Kind.BLOCK_INDEX, 0L, ONE),
            node(Ast.Kind.BLOCK_INDEX, "x"),
            node(Ast.Kind.BLOCK_INDEX, (long) Integer.MAX_VALUE + 1),
            node(Ast.Kind.SELECT, false),
            node(Ast.Kind.SELECT, null, ONE),
            node(Ast.Kind.INDEX, null, ONE, ONE),
            node(Ast.Kind.CONDITIONAL, null),
            node(Ast.Kind.OBJECT, null),
            node(Ast.Kind.OBJECT, List.of("a")),
            node(Ast.Kind.CALL, null))) {
      assertThrows(malformed.toString(), IllegalArgumentException.class, () -> Ast.of(malformed));
      Ast.Editor editor = Ast.of(ONE).editor();
      assertThrows(IllegalArgumentException.class, () -> editor.replace(1, malformed));
      assertEquals(ONE.value(), editor.freeze().root().value());
    }
    for (Object names :
        Arrays.asList(
            null,
            List.of(),
            List.of("a", "b"),
            List.of("", "b", ""),
            List.of("a", "", ""),
            List.of("a", "a", ""),
            List.of("a", "b", "a"),
            List.of("a", "b", "b"))) {
      Ast.Node malformed = node(Ast.Kind.COMPREHENSION, names, ONE, ONE, ONE, ONE, ONE);
      assertThrows(IllegalArgumentException.class, () -> Ast.of(malformed));
    }
    Ast.Node childless = node(Ast.Kind.COMPREHENSION, List.of("a", "b", ""));
    assertThrows(IllegalArgumentException.class, () -> Ast.of(childless));
    Map<String, Integer> aggregate = Map.of("a", 1);
    assertThrows(IllegalArgumentException.class, () -> Ast.Node.literal(aggregate));
    Ast.Node optional = ONE.optional(true);
    assertTrue(optional.optionalEntry());
    assertEquals("[?1]", Ast.of(Ast.Node.list(optional)).unparse());
    Ast.Node deep = ONE;
    for (int i = 0; i < 257; i++) deep = Ast.Node.list(deep);
    Ast.Node excessive = deep;
    Ast.Editor editor = Ast.of(ONE).editor();
    assertThrows(CelException.class, () -> editor.transform(n -> excessive));
    assertEquals(1L, editor.freeze().root().value());
    Ast.Node excessiveMacroCall =
        new Ast.Node(0, Ast.Kind.CONSTANT, "", 1L, List.of(), false, -1, false, excessive);
    assertThrows(CelException.class, () -> Ast.of(excessiveMacroCall));
  }

  @Test
  public void explicitLimitsApplyToEditsAndFreezing() {
    Ast.Node deep = ONE;
    for (int i = 0; i < 280; i++) deep = Ast.Node.list(deep);
    // A tree accepted under explicit limits above the defaults stays editable under those limits.
    Ast relaxed = Ast.of(deep, 100_000, 300);
    // Compare shapes by id and kind: record equals on a 281-deep tree recurses through
    // ObjectMethods frames and can overflow the stack under coverage instrumentation.
    assertEquals(shape(relaxed), shape(relaxed.editor().freeze()));
    Ast.Node leaf = relaxed.nodes().get(relaxed.nodes().size() - 1);
    Ast edited = relaxed.editor().replace(leaf.id(), Ast.Node.literal(2L)).freeze();
    assertEquals(2L, edited.nodes().get(edited.nodes().size() - 1).value());
    Ast.Node overLimit = ONE;
    for (int i = 0; i < 25; i++) overLimit = Ast.Node.list(overLimit);
    Ast.Node tooDeep = overLimit;
    long leafId = leaf.id();
    Ast.Editor replaceEditor = relaxed.editor();
    assertThrows(CelException.class, () -> replaceEditor.replace(leafId, tooDeep));
    Ast.Editor transformEditor = relaxed.editor();
    assertThrows(
        CelException.class, () -> transformEditor.transform(n -> n.id() == leafId ? tooDeep : n));
    // Stricter explicit limits are retained by the editor rather than widened to the defaults.
    Ast strict = Ast.of(Ast.Node.list(ONE), 3, 2);
    long strictLeaf = strict.root().children().get(0).id();
    Ast.Node nested = Ast.Node.list(ONE);
    Ast.Editor strictReplace = strict.editor();
    assertThrows(CelException.class, () -> strictReplace.replace(strictLeaf, nested));
    Ast.Editor strictTransform = strict.editor();
    assertThrows(
        CelException.class,
        () -> strictTransform.transform(n -> n.id() == strictLeaf ? nested : n));
    assertEquals(
        2L,
        strict
            .editor()
            .replace(strictLeaf, Ast.Node.literal(2L))
            .freeze()
            .root()
            .children()
            .get(0)
            .value());
  }

  private static Ast.Node macro(String name, @Nullable Object names, Ast.Node... children) {
    return new Ast.Node(0, Ast.Kind.MACRO, name, names, List.of(children), false, -1);
  }

  @Test
  public void macroNodesRequireTheirExactBindingAndChildShapes() {
    for (Ast.Node bad :
        List.of(
            macro("has", null),
            macro("has", null, ONE),
            macro("map", null, ONE, ONE),
            macro("map", List.of(), ONE, ONE),
            macro("map", List.of("a", "b", "c"), ONE, ONE),
            macro("map", List.of(""), ONE, ONE),
            macro("map", List.of("a.b"), ONE, ONE),
            macro("all", List.of("a", "a"), ONE, ONE),
            macro("unknown", List.of("a"), ONE, ONE),
            macro("bind", List.of("a", "b"), ONE, ONE),
            macro("filter", List.of("a"), ONE),
            macro("all", List.of("a"), ONE, ONE, ONE),
            macro("map", List.of("a", "b"), ONE, ONE),
            macro("map", List.of("a"), ONE),
            macro("map", List.of("a"), ONE, ONE, ONE, ONE),
            macro("transformList", List.of("a"), ONE, ONE),
            macro("transformList", List.of("a", "b"), ONE),
            macro("transformList", List.of("a", "b"), ONE, ONE, ONE, ONE)))
      assertThrows(bad.name(), IllegalArgumentException.class, () -> Ast.of(bad));
    for (String source :
        List.of(
            "[1].exists_one(x,true)",
            "[1].existsOne(i,v,true)",
            "[1].filter(x,true)",
            "optional.of(1).optMap(x,x)",
            "optional.of(1).optFlatMap(x,optional.of(x))",
            "[1].sortBy(x,x)",
            "[1].transformList(i,v,v)",
            "[1].transformList(i,v,true,v)",
            "[1].transformMap(i,v,true,v)",
            "[1].transformMapEntry(i,v,true,{i:v})")) {
      Environment env = Cel.newBuilder().build();
      Ast tree = Ast.parse(env, source);
      assertEquals(source, env.compile(source).evaluate(), tree.compile(env).evaluate());
    }
    Environment.Builder builder = Cel.newBuilder();
    Set<String> bind = Set.of("bind");
    assertThrows(IllegalArgumentException.class, () -> builder.standardMacros(bind));
  }

  @Test
  public void plainCallsCannotTurnIntoStandardMacrosOnExport() {
    for (var node :
        List.of(
            Ast.Node.call("has", Ast.Node.select(ONE, "x", false)),
            Ast.Node.call("cel.index", ONE),
            Ast.Node.call("a.b", ONE),
            Ast.Node.call("optional.missing", ONE),
            Ast.Node.call(".a.b", ONE),
            Ast.Node.call(".proto.getExt", ONE, ONE),
            Ast.Node.receiverCall(ONE, "map", Ast.Node.identifier("v"), ONE),
            Ast.Node.receiverCall(Ast.Node.identifier("cel"), "index", ONE),
            Ast.Node.receiverCall(Ast.Node.identifier(".proto"), "hasExt", ONE, ONE),
            new Ast.Node(
                0, Ast.Kind.OBJECT, "T", List.of("a", "a"), List.of(ONE, ONE), false, -1))) {
      var tree = Ast.of(node);
      assertThrows(IllegalArgumentException.class, tree::unparse);
    }
    String builtin = Ast.of(Ast.Node.call("math.abs", Ast.Node.literal(-2L))).unparse();
    assertEquals(2L, Cel.compile(builtin).evaluate());
    assertEquals(".f(1)", Ast.of(Ast.Node.call(".f", ONE)).unparse());
    assertEquals("has()", Ast.of(Ast.Node.call("has")).unparse());
    assertEquals(
        "(a).has(1)",
        Ast.of(Ast.Node.receiverCall(Ast.Node.identifier("a"), "has", ONE)).unparse());
    assertEquals("(1).`a.b`()", Ast.of(Ast.Node.receiverCall(ONE, "a.b")).unparse());
  }

  @Test
  public void sourceRenderingQuotesFieldsAndRejectsUnspellableNames() {
    for (String field : List.of("true", "false", "null", "in", "as", "a b")) {
      Ast ast = Ast.of(Ast.Node.select(Ast.Node.map(Ast.Node.literal(field), ONE), field, false));
      assertEquals(1L, Cel.compile(ast.unparse()).evaluate());
    }
    for (String field : List.of("", "`", "\\", "\n", "\r")) {
      Ast select = Ast.of(Ast.Node.select(ONE, field, false));
      assertThrows(IllegalArgumentException.class, select::unparse);
    }
    for (String name :
        List.of(
            "@internal",
            "as",
            "$iter:a",
            "$iter:a:2",
            "$iter:1:a",
            "$iter:-1:2",
            "$iter:+1:2",
            "$iter:2147483648:2",
            "$iter:1:2:",
            "$iter:1:2::",
            ".null",
            "a..b")) {
      Ast identifier = Ast.of(Ast.Node.identifier(name));
      assertThrows(IllegalArgumentException.class, identifier::unparse);
    }
    assertEquals(".a.b", Ast.of(Ast.Node.identifier(".a.b")).unparse());
    assertEquals("cel.iterVar(1, 2)", Ast.of(Ast.Node.identifier("$iter:1:2")).unparse());
    assertEquals(
        "proto.getExt(x, pkg.ext)",
        Ast.of(
                new Ast.Node(
                    0,
                    Ast.Kind.SELECT,
                    "pkg.ext",
                    false,
                    List.of(Ast.Node.identifier("x")),
                    false,
                    -1,
                    true,
                    null))
            .unparse());
    assertEquals(
        "google.protobuf.Int64Value{?value: optional.of(1)}",
        Ast.of(
                Ast.Node.object(
                    "google.protobuf.Int64Value",
                    Map.of("value", Ast.Node.call("optional.of", ONE).optional(true))))
            .unparse());
    assertEquals("(1)[0]", Ast.of(Ast.Node.index(ONE, Ast.Node.literal(0), false)).unparse());
    Ast unaryPlus = Ast.of(Ast.Node.call("+", ONE));
    assertThrows(IllegalArgumentException.class, unaryPlus::unparse);
    Ast nullaryNot = Ast.of(Ast.Node.call("!"));
    assertThrows(IllegalArgumentException.class, nullaryNot::unparse);
    Ast badObject = Ast.of(Ast.Node.object("bad type", Map.of()));
    assertThrows(IllegalArgumentException.class, badObject::unparse);
    Ast badExtension =
        Ast.of(
            new Ast.Node(
                0, Ast.Kind.SELECT, "bad type", false, List.of(ONE), false, -1, true, null));
    assertThrows(IllegalArgumentException.class, badExtension::unparse);
    Ast parameterized = Ast.of(Ast.Node.literal(CelType.list(CelType.INT)));
    assertEquals(
        CelType.list(CelType.INT), parameterized.compile(Cel.newBuilder().build()).evaluate());
    assertThrows(IllegalArgumentException.class, parameterized::unparse);
    for (String text :
        List.of(
            "\uD800",
            "\uDC00",
            "ab\uD800cd",
            "ab\uDC00cd",
            "ab\uD800",
            "\uD800a",
            "a\uD800b\uD800c",
            "\uD83D\uD800")) {
      Ast surrogate = Ast.of(Ast.Node.literal(text));
      assertThrows(text, IllegalArgumentException.class, surrogate::unparse);
    }
    for (String text :
        List.of("a", "\u007f", "\uD83D\uDE00", "a\uD83D\uDE00b", "\uD83D\uDE00\uD83E\uDD18")) {
      Ast pair = Ast.of(Ast.Node.literal(text));
      assertEquals(text, Cel.compile(pair.unparse()).evaluate());
    }
  }

  @Test
  public void astOfAppliesExplicitDepthAndNodeLimits() {
    Ast.Node deep = ONE;
    for (int i = 0; i < 10; i++) deep = Ast.Node.list(deep);
    Ast.Node deepTree = deep;
    // 11-deep nesting exceeds 5 but fits 20.
    assertThrows(CelException.class, () -> Ast.of(deepTree, 100_000, 5));
    Ast.of(deepTree, 100_000, 20);
    Ast.Node[] elements = new Ast.Node[50];
    Arrays.fill(elements, ONE);
    Ast.Node wide = Ast.Node.list(elements);
    // 51 nodes exceed 10 but fit 100.
    assertThrows(CelException.class, () -> Ast.of(wide, 10, 256));
    Ast.of(wide, 100, 256);
  }

  private static List<String> shape(Ast ast) {
    return ast.nodes().stream()
        .map(n -> n.id() + ":" + n.kind() + ":" + n.children().size())
        .toList();
  }
}
