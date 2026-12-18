package dev.trufflecel;

import static java.util.Objects.requireNonNull;
import static org.junit.Assert.*;

import java.util.*;
import org.junit.Test;

public class CostEstimatorTest {
  @Test
  public void boundsCoverActualChargedOperations() {
    var env =
        Cel.newBuilder()
            .variable("x", CelType.INT)
            .variable("xs", CelType.list(CelType.INT))
            .build();
    var bindings = Map.<String, Object>of("x", 3L, "xs", List.of(1, 2, 3, 4));
    for (String source :
        List.of(
            "1+2",
            "x+2",
            "x > 0 ? x*2 : x/2",
            "xs.filter(y,y>1).size()",
            "xs.all(y, y>0)",
            "xs.sortBy(y,-y)",
            "[x,1].all(y,y>0)",
            "{'a':x}.all(k,true)",
            "cel.bind(y,x+1,y*y)",
            "has({'a':x}.a)",
            "[x,1][0]",
            "optional.of(x).optMap(y, y+1)")) {
      var estimate = CostEstimator.estimate(env, source, Map.of("xs", 4L));
      var actual =
          env.compile(source).evaluateWithDetails(bindings, EvaluationOptions.newBuilder().build());
      assertTrue(source + ": " + estimate, estimate.maximum().isPresent());
      assertTrue(
          source + ": actual=" + actual.actualCost() + ", estimate=" + estimate,
          actual.actualCost() <= estimate.maximum().getAsLong());
      assertEquals(0, estimate.minimum());
      assertEquals(Map.of("xs", 4L), estimate.sizeBounds());
    }
    // A '+' with two identifier operands cannot be proven non-text at plan time: the runtime does
    // not validate activation binding values against declared types, so either identifier could
    // carry a type-confused String/Bytes value and the runtime '+' would charge length-
    // proportionally (Functions.apply). The sound estimate is an absent maximum even though
    // properly-typed bindings still evaluate cheaply; see typeConfusedConcatenationIsSound.
    var unbounded = CostEstimator.estimate(env, "xs.map(y, y+x)", Map.of("xs", 4L));
    assertFalse(unbounded.toString(), unbounded.maximum().isPresent());
    assertTrue(
        unbounded.toString(),
        unbounded.unknowns().stream().anyMatch(reason -> reason.contains("concatenation")));
  }

  @Test
  public void unknownWorkIsNotPresentedAsAFiniteUpperBound() {
    var env =
        Cel.newBuilder()
            .variable("xs", CelType.list(CelType.INT))
            .variable("s", CelType.STRING)
            .function("host", List.of(), CelType.INT, args -> 1L)
            .build();
    for (String source :
        List.of(
            "xs.map(x,x+1)",
            "host()",
            "[host(),1]",
            "s.trim()",
            "cel.block([1],cel.index(0))",
            "true ? host() : 1")) {
      var estimate = CostEstimator.estimate(env, source);
      assertFalse(source, estimate.maximum().isPresent());
      assertFalse(estimate.unknowns().isEmpty());
    }
    assertFalse(
        CostEstimator.estimate(env, "xs.map(x,x+1)", Map.of("xs", Long.MAX_VALUE))
            .maximum()
            .isPresent());
    assertFalse(
        CostEstimator.estimate(env, "xs.all(x,true)", Map.of("xs", Long.MAX_VALUE / 2))
            .maximum()
            .isPresent());
    var override =
        Cel.newBuilder().function("size", List.of(CelType.STRING), CelType.INT, a -> 1L).build();
    assertTrue(
        CostEstimator.estimate(override, "size('x')").unknowns().contains("host function: size"));
    Map<String, Long> negativeSize = Map.of("xs", -1L);
    assertThrows(
        IllegalArgumentException.class, () -> CostEstimator.estimate(env, "1", negativeSize));
    Map<String, Long> emptyName = Map.of("", 1L);
    assertThrows(IllegalArgumentException.class, () -> CostEstimator.estimate(env, "1", emptyName));
    Environment tinySource = Cel.newBuilder().maxSourceLength(1).build();
    assertThrows(CelException.class, () -> CostEstimator.estimate(tinySource, "1+1"));
  }

  @Test
  public void localBindingsCannotBorrowActivationSizeGuarantees() {
    var env = Cel.newBuilder().inferVariables(true).build();
    for (String source :
        List.of(
            "xs.map(xs,xs.all(x,true))",
            "rows.all(row,row.items.all(x,true))",
            "cel.bind(xs,[z,2,3],xs.all(x,true))")) {
      var estimate =
          CostEstimator.estimate(env, source, Map.of("xs", 1L, "rows", 1L, "row.items", 1L));
      assertFalse(source, estimate.maximum().isPresent());
      assertTrue(
          source,
          estimate.unknowns().stream().anyMatch(x -> x.startsWith("local collection size:")));
    }
    var outer = CostEstimator.estimate(env, "xs.all(x,ys.all(y,true))", Map.of("xs", 2L, "ys", 3L));
    assertTrue(outer.toString(), outer.maximum().isPresent());
  }

  @Test
  public void literalAndAttributeSizesAndArbitraryComprehensions() {
    Macro sum =
        Macro.global(
            "sum",
            1,
            (c, t, a) ->
                Ast.Node.comprehension(
                    "acc",
                    "item",
                    "",
                    a.get(0),
                    Ast.Node.literal(0),
                    Ast.Node.literal(true),
                    Ast.Node.call("+", Ast.Node.identifier("acc"), Ast.Node.identifier("item")),
                    Ast.Node.identifier("acc")));
    Environment env =
        Cel.newBuilder()
            .variable("x", CelType.INT)
            .variable("xs", CelType.list(CelType.INT))
            .variable("record", CelType.map(CelType.STRING, CelType.list(CelType.INT)))
            .constant("fixedList", List.of(1, 2))
            .constant("fixedMap", Map.of("a", 1))
            .macro(sum)
            .macro(
                Macro.global(
                    "emptyLoop",
                    0,
                    (c, t, a) ->
                        Ast.Node.comprehension(
                            "acc",
                            "item",
                            "",
                            Ast.Node.list(),
                            Ast.Node.identifier("x"),
                            Ast.Node.literal(true),
                            Ast.Node.identifier("acc"),
                            Ast.Node.identifier("acc"))))
            .function("host", List.of(), CelType.BOOL, a -> true)
            .build();
    for (String source :
        List.of(
            "fixedList.all(v,v>x)",
            "fixedMap.all(k,x>0)",
            "record.items.all(x,x>0)",
            "emptyLoop()",
            "[].all(x,host())",
            "optional.of(x).optFlatMap(v,optional.of(v))")) {
      var estimate = CostEstimator.estimate(env, source, Map.of("xs", 3L, "record.items", 3L));
      var result =
          env.compile(source)
              .evaluateWithDetails(
                  Map.of(
                      "x", 1L, "xs", List.of(1, 2, 3), "record", Map.of("items", List.of(1, 2, 3))),
                  EvaluationOptions.newBuilder().build());
      assertTrue(source + estimate, estimate.maximum().isPresent());
      assertTrue(source + estimate, result.actualCost() <= estimate.maximum().getAsLong());
    }
    // sum(xs) expands to a comprehension whose step is `acc + item`; both operands are identifiers
    // (the accumulator and the iteration variable), so neither can be proven non-text at plan
    // time: a type-confused binding could feed String/Bytes values that the runtime '+' charges
    // length-proportionally. The sound estimate is therefore an absent maximum. (The accumulator
    // is initialized to a Long literal, so a properly-typed xs evaluates cheaply regardless.)
    var sumEstimate = CostEstimator.estimate(env, "sum(xs)", Map.of("xs", 3L, "record.items", 3L));
    assertFalse(sumEstimate.toString(), sumEstimate.maximum().isPresent());
    assertTrue(
        sumEstimate.toString(),
        sumEstimate.unknowns().stream().anyMatch(reason -> reason.contains("concatenation")));
    for (String source :
        List.of(
            "google.protobuf.Int64Value{value:x}",
            "(x>0 ? xs : []).all(v,true)",
            "x>0 ? 1 : host()")) {
      Environment dynamic =
          Cel.newBuilder()
              .inferVariables(true)
              .function("host", List.of(), CelType.INT, a -> 1L)
              .build();
      assertFalse(source, CostEstimator.estimate(dynamic, source).maximum().isPresent());
    }
  }

  @Test
  public void dynamicStringBytesConcatenationIsNotCertifiedAsFinite() {
    // Runtime '+' charges x.length() + y.length() for String operands and x.size() + y.size()
    // for Bytes operands (Functions.apply, commit 86fb114); without static length bounds the
    // charge is unbounded, so an unfoldable concatenation must not be certified as a finite
    // per-node tick. Constant-folded concatenations are excluded via node.fold in cost().
    var env =
        Cel.newBuilder()
            .variable("s", CelType.STRING)
            .variable("b", CelType.BYTES)
            .variable("xs", CelType.list(CelType.STRING))
            .build();
    for (String source :
        List.of(
            "s + s",
            "b + b",
            "s + 'literal'",
            "cel.bind(a, s, a + a)",
            "dyn(s) + dyn(s)",
            "xs.map(i, i + s)")) {
      var estimate = CostEstimator.estimate(env, source, Map.of("xs", 4L));
      assertFalse(source + ": " + estimate, estimate.maximum().isPresent());
      assertFalse(source + ": " + estimate, estimate.unknowns().isEmpty());
      assertTrue(
          source + ": " + estimate,
          estimate.unknowns().stream().anyMatch(reason -> reason.contains("concatenation")));
    }
  }

  @Test
  public void concatenationBoundsCoverActualChargedOperations() {
    // The estimator contract (docs/TOOLING.md): maximum() is a conservative upper bound of
    // actualCost(), or absent when the work cannot be bounded. String/bytes concatenation over
    // dynamic operands grows with host-provided lengths, so a finite per-node estimate would be
    // unsound; the sound estimate is an absent maximum. Numeric, list and constant-folded '+'
    // remain a valid finite flat upper bound.
    var env =
        Cel.newBuilder()
            .variable("s", CelType.STRING)
            .variable("b", CelType.BYTES)
            .variable("x", CelType.INT)
            .variable("xs", CelType.list(CelType.INT))
            .build();
    var bindings =
        Map.<String, Object>of(
            "s",
            "a".repeat(1000),
            "b",
            new Bytes(new byte[1000]),
            "x",
            3L,
            "xs",
            List.of(1, 2, 3, 4));
    // Dynamic concat: absent maximum; runtime charge grows with operand length.
    var estimate = CostEstimator.estimate(env, "cel.bind(a, s, a + a + a + a)", Map.of("xs", 4L));
    assertFalse(estimate.toString(), estimate.maximum().isPresent());
    var actual =
        env.compile("cel.bind(a, s, a + a + a + a)")
            .evaluateWithDetails(bindings, EvaluationOptions.newBuilder().build());
    assertTrue("actual=" + actual.actualCost(), actual.actualCost() > 100);
    // Non-text concat: a finite flat maximum bounds the runtime charge. Folded string constants
    // (returned via node.fold), list literals (always collections) and a mixed operand pair (one
    // identifier, one non-text constant — the runtime '+' never charges for String+Long) stay
    // finitely bounded. Two identifier operands (xs + xs) do not: either may carry a type-confused
    // String/Bytes binding, so the concatenation charge is reachable and the estimate is absent.
    // A non-constant list literal '+' a host list identifier ([x, 1] + xs) does not fold (x is
    // free), so its LIST operand reaches maybeText and is certified non-text → finite (runtime
    // list concat never charges length-proportionally); [1, 2] + [3] fully folds instead.
    for (String source :
        List.of("'ab' + 'cd' + 'ef'", "[1, 2] + [3]", "[x, 1] + xs", "dyn(x) + 1", "x + 1")) {
      var nonText = CostEstimator.estimate(env, source, Map.of("xs", 4L));
      var result =
          env.compile(source).evaluateWithDetails(bindings, EvaluationOptions.newBuilder().build());
      assertTrue(source + ": " + nonText, nonText.maximum().isPresent());
      assertTrue(
          source + ": actual=" + result.actualCost() + ", estimate=" + nonText,
          result.actualCost() <= nonText.maximum().getAsLong());
    }
    var listConcat = CostEstimator.estimate(env, "xs + xs", Map.of("xs", 4L));
    assertFalse(listConcat.toString(), listConcat.maximum().isPresent());
    assertTrue(
        listConcat.toString(),
        listConcat.unknowns().stream().anyMatch(reason -> reason.contains("concatenation")));
    // A folded substring/bytes operand of '+': the inner concat folds to a plan-time value, but
    // the outer '+' against a dynamic identifier does not fold, so maybeText inspects the folded
    // value directly and reports the concat unbounded — sound, since the identifier may be
    // arbitrarily long. Covers the folded-String and folded-Bytes branches of maybeText.
    for (String source : List.of("'ab' + 'cd' + s", "b'ab' + b'cd' + b")) {
      var foldedText = CostEstimator.estimate(env, source, Map.of("xs", 4L));
      assertFalse(source + ": " + foldedText, foldedText.maximum().isPresent());
      assertTrue(
          source + ": " + foldedText,
          foldedText.unknowns().stream().anyMatch(reason -> reason.contains("concatenation")));
    }
    // A constant bytes literal operand of '+' (b declared BYTES) exercises the CONSTANT Bytes arm.
    var constantBytes = CostEstimator.estimate(env, "b + b'cd'", Map.of("xs", 4L));
    assertFalse(constantBytes.toString(), constantBytes.maximum().isPresent());
    assertTrue(
        constantBytes.toString(),
        constantBytes.unknowns().stream().anyMatch(reason -> reason.contains("concatenation")));
    // A folded numeric operand: (1 + 2) folds to a plan-time Long that the outer '+' combines with
    // x; maybeText inspects the folded value (Long, not String/Bytes) → non-text, so the outer '+'
    // against a non-text constant (x + Long) stays finitely bounded.
    var foldedNumeric = CostEstimator.estimate(env, "(1 + 2) + x", Map.of("xs", 4L));
    assertTrue(foldedNumeric.toString(), foldedNumeric.maximum().isPresent());
  }

  @Test
  public void transformMapEntryBoundsCoverPerEntryCharges() {
    // The runtime charges one tick per entry merged by transformMapEntry, so a step that returns
    // several entries must raise the static maximum, and an entries expression without a static
    // size must leave it absent rather than certify an undercount.
    var env =
        Cel.newBuilder()
            .variable("xs", CelType.list(CelType.INT))
            .variable("e", CelType.map(CelType.INT, CelType.INT))
            .build();
    var bindings =
        Map.<String, Object>of("xs", List.of(1L, 2L, 3L, 4L), "e", Map.of(10L, 1L, 20L, 2L));
    for (String source :
        List.of(
            "xs.transformMapEntry(i, v, {v: i})",
            "xs.transformMapEntry(i, v, {v: i, v + 100: i, v + 200: i})",
            "xs.transformMapEntry(i, v, v > 2, {v: i, v + 100: i})")) {
      var estimate = CostEstimator.estimate(env, source, Map.of("xs", 4L));
      var result =
          env.compile(source).evaluateWithDetails(bindings, EvaluationOptions.newBuilder().build());
      assertTrue(source + ": " + estimate, estimate.maximum().isPresent());
      assertTrue(
          source + ": actual=" + result.actualCost() + ", estimate=" + estimate,
          result.actualCost() <= estimate.maximum().getAsLong());
    }
    // A host-bound entries map is bounded only by an explicit caller size guarantee.
    String source = "xs.transformMapEntry(i, v, e)";
    var unbounded = CostEstimator.estimate(env, source, Map.of("xs", 1L));
    assertFalse(unbounded.toString(), unbounded.maximum().isPresent());
    var bounded = CostEstimator.estimate(env, source, Map.of("xs", 1L, "e", 2L));
    var single = Map.<String, Object>of("xs", List.of(1L), "e", Map.of(10L, 1L, 20L, 2L));
    var result =
        env.compile(source).evaluateWithDetails(single, EvaluationOptions.newBuilder().build());
    assertTrue(bounded.toString(), bounded.maximum().isPresent());
    assertTrue(
        "actual=" + result.actualCost() + ", estimate=" + bounded,
        result.actualCost() <= bounded.maximum().getAsLong());
  }

  @Test
  public void transformMapEntryIgnoresShadowedActivationBounds() {
    // The iteration variable v shadows an activation map also named v; v's caller bound must not
    // size the entries each step merges, since the local map's size is not statically bounded.
    var env =
        Cel.newBuilder()
            .variable("xs", CelType.list(CelType.map(CelType.INT, CelType.INT)))
            .variable("v", CelType.map(CelType.INT, CelType.INT))
            .build();
    String source = "xs.transformMapEntry(i, v, v)";
    var estimate = CostEstimator.estimate(env, source, Map.of("xs", 1L, "v", 0L));
    assertFalse(estimate.toString(), estimate.maximum().isPresent());
    assertTrue(
        estimate.toString(), estimate.unknowns().stream().anyMatch(u -> u.contains("local")));
    var result =
        env.compile(source)
            .evaluateWithDetails(
                Map.of("xs", List.of(Map.of(1L, 1L, 2L, 2L, 3L, 3L)), "v", Map.of()),
                EvaluationOptions.newBuilder().build());
    assertEquals(3, requireNonNull(((Map<?, ?>) result.value())).size());
  }

  @Test
  public void typeConfusedConcatenationIsSound() {
    // The runtime does not validate activation binding values against declared variable types, so
    // a host can bind a String or Bytes under any declared type and the runtime '+' then charges
    // proportionally to operand length (Functions.apply). A type-confused binding therefore makes
    // any identifier operand of '+' a potential String/Bytes value, so an unfoldable '+' over
    // identifier operands must report an absent maximum regardless of the declared types, instead
    // of certifying a small flat bound that the runtime charge exceeds. This is the complement to
    // dynamicStringBytesConcatenationIsNotCertifiedAsFinite: there the declared type is text; here
    // it is non-text but the runtime value may still be text. docs/TOOLING.md: maximum() is a
    // conservative upper bound of actualCost(), or absent when the work cannot be bounded.
    var env =
        Cel.newBuilder()
            .variable("x", CelType.INT)
            .variable("b", CelType.INT)
            .variable("xs", CelType.list(CelType.INT))
            .build();
    // x and b are declared INT but bound to String/Bytes: the runtime '+' charges length-
    // proportionally (Functions.apply), exactly the case the static analysis must not certify.
    var confused =
        Map.<String, Object>of(
            "x", "a".repeat(1000), "b", new Bytes(new byte[1000]), "xs", List.of(1, 2, 3, 4));
    for (String source :
        List.of(
            "x + x", "b + b", "cel.bind(a, x, a + a)", "true ? x + x : 1", "xs.map(t, x + x)")) {
      var estimate = CostEstimator.estimate(env, source, Map.of("xs", 4L));
      assertFalse(source + ": " + estimate, estimate.maximum().isPresent());
      assertTrue(
          source + ": " + estimate,
          estimate.unknowns().stream().anyMatch(reason -> reason.contains("concatenation")));
      // The exploited evaluation succeeds and charges far beyond any small flat-tick bound.
      var actual =
          env.compile(source).evaluateWithDetails(confused, EvaluationOptions.newBuilder().build());
      assertTrue(
          source + ": actual=" + actual.actualCost() + " should exceed a flat 1-tick '+' bound",
          actual.actualCost() > 100);
    }
    // Control: a properly-typed int binding evaluates cheaply, yet the estimate is still absent
    // (the soundness fix is conservative — it never assumes the binding matches the declared type).
    var proper = Map.<String, Object>of("x", 5L, "b", 5L, "xs", List.of(1, 2, 3, 4));
    var properActual =
        env.compile("x + x").evaluateWithDetails(proper, EvaluationOptions.newBuilder().build());
    assertTrue("control actual=" + properActual.actualCost(), properActual.actualCost() < 100);
    assertFalse(CostEstimator.estimate(env, "x + x", Map.of("xs", 4L)).maximum().isPresent());
    // Plan-time-determined operands remain a finite flat bound: a constant-right operand (mixed
    // types never trigger the String/Bytes charge), constant arithmetic, and list literals.
    for (String source : List.of("x + 1", "1 + 2", "[1, 2] + [3]", "'ab' + 'cd'")) {
      var bounded = CostEstimator.estimate(env, source, Map.of("xs", 4L));
      assertTrue(source + ": " + bounded, bounded.maximum().isPresent());
    }
  }
}
