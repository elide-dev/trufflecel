package dev.trufflecel;

import static java.util.Objects.requireNonNull;
import static org.junit.Assert.*;

import com.oracle.truffle.api.source.Source;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import org.graalvm.polyglot.Context;
import org.jspecify.annotations.Nullable;
import org.junit.Test;

/**
 * Compile-time validation, constant folding and regular-expression precompilation. Folding is
 * always on; these tests pin its invisibility under the deferred policy (values, categories and
 * budget costs are unchanged) and the every-path rule of strict validation.
 */
public final class ValidationTest {
  private static Environment standard(Environment.Validation policy) {
    return Cel.newBuilder()
        .validation(policy)
        .variable("x", CelType.INT)
        .variable("b", CelType.BOOL)
        .variable("s", CelType.STRING)
        .variable("xs", CelType.list(CelType.INT))
        .variable("m", CelType.map(CelType.STRING, CelType.INT))
        .variable("t", CelType.TIMESTAMP)
        .function("same", List.of(CelType.INT), CelType.INT, args -> args.get(0))
        .function(
            "pair", List.of(CelType.INT, CelType.INT), CelType.INT, args -> (Long) args.get(0))
        .build();
  }

  private static CelException rejects(Environment env, String source) {
    return assertThrows(CelException.class, () -> env.compile(source));
  }

  @Test
  public void bindingDepthIsIndependentOfComprehensions() {
    var builder = Cel.newBuilder();
    assertThrows(IllegalArgumentException.class, () -> builder.maxBindNesting(-1));
    for (var mode : Environment.Validation.values()) {
      var env = Cel.newBuilder().validation(mode).maxBindNesting(1).build().toBuilder().build();
      assertEquals(3L, env.compile("cel.bind(a,1,a) + cel.bind(b,2,b)").evaluate());
      assertEquals(true, env.compile("[1].all(i, cel.bind(v,i,v==1))").evaluate());
      for (String source :
          List.of("cel.bind(a,1,cel.bind(b,a,b))", "cel.bind(a,cel.bind(b,2,b),a)"))
        assertEquals(CelException.Code.RESOURCE_EXHAUSTED, rejects(env, source).code());
      assertEquals(
          CelException.Code.RESOURCE_EXHAUSTED,
          rejects(env.toBuilder().maxBindNesting(0).build(), "cel.bind(v,1,v)").code());
    }
  }

  @Test
  public void strictReportsEveryIssueWithPositions() {
    Environment env = standard(Environment.Validation.STRICT);
    // A fold failure is located where its node occurs, across lines and columns. A non-constant
    // sibling may evaluate to Unknown, which wins over a captured error at runtime, so the same
    // failures inside a list/map/index with a variable sibling no longer reject at compile time.
    CelException e = rejects(env, "\n 1 / 0");
    assertEquals(1, e.issues().size());
    assertEquals(CelException.Code.DIVIDE_BY_ZERO, e.code());
    assertEquals(4, e.offset());
    assertEquals(2, e.line());
    assertEquals(4, e.column());
    assertEquals("division by zero at offset 4 (line 2, column 4)", e.getMessage());
    // All-constant aggregates still fold and report their captured failure at the aggregate.
    CelException list = rejects(env, "[1 / 0, 2 % 0]");
    assertEquals(1, list.issues().size());
    assertEquals(CelException.Code.DIVIDE_BY_ZERO, list.code());
    assertEquals(0, list.offset());
    // A variable sibling keeps a failing constant operand out of strict rejection, because that
    // sibling may be Unknown and win over the error at runtime (the unknown-sibling guard now
    // covers list, map, object and index literals, not just calls).
    env.compile("[x, 1 / 0, 2 % 0]");
    env.compile("xs[1 / 0]");
    env.compile("{'a': 1 / 0, 'b': m}");
    // Parser and checker failures are located as well; the single-issue message is unchanged.
    CelException syntax = rejects(env, "1 +\n+ 2");
    assertEquals(CelException.Code.SYNTAX, syntax.code());
    assertEquals(2, syntax.line());
    assertEquals(3, syntax.column());
    assertTrue(
        requireNonNull(syntax.getMessage()),
        syntax.getMessage().endsWith("at offset 6 (line 2, column 3)"));
    CelException type = rejects(env, "x + 'a'");
    assertEquals(CelException.Code.TYPE, type.code());
    assertEquals(1, type.line());
    assertEquals(3, type.column());
    assertEquals(1, type.issues().size());
  }

  @Test
  public void strictRejectsFailuresOnEveryPath() {
    Environment env = standard(Environment.Validation.STRICT);
    for (String source :
        List.of(
            "1 / 0",
            "(1 / 0 == 0) ? x : 1",
            "cel.bind(v, x, 1 / 0)",
            "cel.block([x], 1 / 0)",
            "same(1 / 0)",
            "pair(1, 1 / 0)",
            "has({'a': 1 / 0}.a) ? x : 1",
            "optional.none().orValue(1 / 0)",
            "(1 / 0 == 0).orValue(true)",
            "[1, 2].all(i, 1 / (i - 1) == 1)",
            "b && 'abc'.matches('(')",
            "b && s.matches('(')",
            "b && timestamp('abc') < t",
            "b || duration('1x') == duration('1s')"))
      assertEquals(
          source, CelException.Code.class, rejects(env, source).code().getDeclaringClass());
    // All-constant aggregates still fold and reject: no non-constant sibling can be Unknown to win.
    assertEquals(CelException.Code.INDEX, rejects(env, "[[1, 2][5]]").code());
    assertEquals(CelException.Code.NO_SUCH_KEY, rejects(env, "[{'a': 1}.b]").code());
    assertEquals(CelException.Code.DIVIDE_BY_ZERO, rejects(env, "[1 / 0]").code());
    assertEquals(CelException.Code.OVERFLOW, rejects(env, "[9223372036854775807 + 1]").code());
    assertEquals(CelException.Code.INVALID_ARGUMENT, rejects(env, "[{'a': 1, 'a': 2}]").code());
    // A non-constant sibling may be Unknown, which wins over a captured error at runtime, so the
    // same failures inside a list/map/object/index with a variable sibling compile under STRICT.
    for (String source :
        List.of(
            "[[1, 2][5], x]",
            "[{'a': 1}.b, x]",
            "xs[1 / 0]",
            "xs.map(i, i)[1 / 0]",
            "[{'a': 1, 'a': 2}, m]",
            "[9223372036854775807 + 1, x]",
            "[1 / 0, x]")) env.compile(source);
    assertEquals(CelException.Code.INVALID_ARGUMENT, rejects(env, "b && s.matches('(')").code());
    assertEquals(CelException.Code.INVALID_ARGUMENT, rejects(env, "timestamp('abc')").code());
    assertEquals(
        CelException.Code.OVERFLOW,
        rejects(env, "b && duration('99999999999h') == duration('1s')").code());
    assertEquals(CelException.Code.NO_OVERLOAD, rejects(env, "same(dyn(1u))").code());
    // An invalid constant pattern inside a constant call is reported once; a failing operand of
    // such a call is a separate finding.
    assertEquals(1, rejects(env, "'abc'.matches('(')").issues().size());
    assertEquals(2, rejects(env, "(1 / 0 == 0 ? 'a' : 'b').matches('(')").issues().size());
    // A validator defect inside an all-constant aggregate is reported once, at the inner defect,
    // never duplicated at the enclosing list/map/select delimiter. One finding per appearance.
    assertEquals(1, rejects(env, "[timestamp('abc')]").issues().size());
    assertEquals(1, rejects(env, "['abc'.matches('('), true]").issues().size());
    assertEquals(1, rejects(env, "[{'k': timestamp('abc')}]").issues().size());
    assertEquals(1, rejects(env, "{'k': timestamp('abc')}.k").issues().size());
    assertEquals(2, rejects(env, "[timestamp('abc'), timestamp('abd')]").issues().size());
    // Strict unchecked compilation of a sound program succeeds; literal validators only apply
    // to one-argument conversions of string literals.
    assertEquals(2L, env.parse("x + 1").evaluate(Map.of("x", 1L)));
    assertEquals(Instant.ofEpochSecond(1), env.compile("timestamp(1)").evaluate());
    assertEquals(
        Instant.EPOCH, env.compile("timestamp(s)").evaluate(Map.of("s", "1970-01-01T00:00:00Z")));
    assertEquals(
        CelException.Code.NO_OVERLOAD,
        assertThrows(CelException.class, () -> env.parse("duration('1s', 2)")).code());
    // The recheck after folding sees the folded value's precise type.
    assertEquals(CelException.Code.TYPE, rejects(env, "xs[dyn('a')]").code());
    assertEquals(CelException.Code.TYPE, rejects(env, "m[dyn(1)]").code());
    // Unchecked compilation still reports every-path failures, including host overload arity.
    assertEquals(
        CelException.Code.NO_OVERLOAD,
        assertThrows(CelException.class, () -> env.parse("same(1, 2)")).code());
  }

  @Test
  public void strictReportsValidatorFindingOnceInsideConstantAggregate() {
    Environment env = standard(Environment.Validation.STRICT);
    // An invalid literal conversion or constant regex pattern inside an all-constant aggregate
    // is folded on the ancestor, which captures the inner node's fresh exception on its own Fold.
    // The validator finding is reported once, at the inner defect's position, never duplicated at
    // the enclosing list/map/select delimiter, and one finding is emitted per appearance.
    CelException list = rejects(env, "[timestamp('abc')]");
    assertEquals(1, list.issues().size());
    assertEquals(CelException.Code.INVALID_ARGUMENT, list.code());
    assertEquals(1, list.offset());
    assertEquals(2, list.column());
    // A constant regex inside an all-constant list: one finding, at the pattern literal.
    CelException matches = rejects(env, "['abc'.matches('('), true]");
    assertEquals(1, matches.issues().size());
    assertEquals(15, matches.offset());
    // The validator finding keeps its inner position under nested aggregates and selection.
    assertEquals(7, rejects(env, "[{'k': timestamp('abc')}]").offset());
    assertEquals(6, rejects(env, "{'k': timestamp('abc')}.k").offset());
    // Two distinct defects in one aggregate: one finding per appearance, no ancestor duplicate.
    CelException twoDefects = rejects(env, "[timestamp('abc'), timestamp('abd')]");
    assertEquals(2, twoDefects.issues().size());
    assertEquals(1, twoDefects.issues().get(0).offset());
    assertEquals(19, twoDefects.issues().get(1).offset());
    // A non-validator fold failure (division by zero) is still reported once at the aggregate;
    // the duplicate-suppression does not affect fold-only failures.
    CelException divide = rejects(env, "[1 / 0]");
    assertEquals(1, divide.issues().size());
    assertEquals(CelException.Code.DIVIDE_BY_ZERO, divide.code());
    assertEquals(0, divide.offset());
    // A constant matches call whose receiver folds to a failed literal conversion reports the
    // conversion once, at the inner call; the MatchesNode's own error field is null, so only the
    // code/message dedupe recognizes the inner defect.
    CelException receiver = rejects(env, "string(timestamp('abc')).matches('a')");
    assertEquals(1, receiver.issues().size());
    assertEquals(7, receiver.offset());
  }

  @Test
  public void strictRespectsLazinessAndUnknownPrecedence() {
    Environment env = standard(Environment.Validation.STRICT);
    var lazy = new LinkedHashMap<String, Object>();
    lazy.put("x > 0 && 1 / 0 == 0", false);
    lazy.put("!b || 1 / 0 == 0", true);
    lazy.put("b ? 1 / 0 : x", 0L);
    // A sibling that is not constant keeps a failing operand on a lazy path.
    lazy.put("[1, 2][5] + x > 0 || true", true);
    lazy.put("xs.exists(i, 1 / 0 == 0)", false);
    lazy.put("xs.map(i, 1 / 0).size()", 0L);
    lazy.put("optional.of(x).orValue(1 / 0)", 0L);
    lazy.put("optional.of(x).or(optional.of(1 / 0)).value()", 0L);
    lazy.put("cel.block([1 / 0], x)", 0L);
    lazy.put("[1].all(i, 1 / 0 == 0) || true", true);
    lazy.put("has(dyn(x).a) || true", true);
    lazy.put("b && s.matches('^a$')", false);
    // The sibling may be unknown, in which case the unknown wins over the error.
    lazy.put("x + 1 / 0 == 1", Unknown.of("x"));
    lazy.put("pair(x, 1 / 0)", Unknown.of("x"));
    lazy.put("same(x)", Unknown.of("x"));
    lazy.forEach((source, expected) -> {
      Program program = env.compile(source);
      Object value = expected instanceof Unknown ? Unknown.of("x") : 0L;
      Map<String, Object> bindings =
          Map.of("x", value, "b", false, "s", "", "xs", List.of(), "m", Map.of());
      assertEquals(source, expected, program.evaluate(bindings));
    });
    // Deferred failures keep their evaluation category when the lazy path is taken after all.
    assertEquals(
        CelException.Code.DIVIDE_BY_ZERO,
        assertThrows(
                CelException.class,
                () -> env.compile("x > 0 && 1 / 0 == 0").evaluate(Map.of("x", 1L)))
            .code());
    assertEquals(
        CelException.Code.DIVIDE_BY_ZERO,
        assertThrows(
                CelException.class, () -> env.compile("x + 1 / 0 == 1").evaluate(Map.of("x", 1L)))
            .code());
  }

  @Test
  public void deferredPolicyKeepsEvaluationSemantics() {
    Environment env = standard(Environment.Validation.DEFERRED);
    assertEquals(false, env.compile("false && (1 / 0 == 0)").evaluate());
    assertEquals(List.of(2L, 4L, 6L), env.compile("[1, 2, 3].map(i, i * 2)").evaluate());
    assertEquals(Map.of("a", List.of(1L, 2L)), env.compile("{'a': [1, 2]}").evaluate(Map.of()));
    assertEquals(
        Instant.parse("2020-01-01T00:00:00Z"),
        env.compile("timestamp('2020-01-01T00:00:00Z')").evaluate());
    assertEquals(Duration.ofSeconds(90), env.compile("duration('1m30s')").evaluate());
    assertEquals(Instant.ofEpochSecond(1), env.compile("timestamp(1)").evaluate());
    assertEquals(
        Instant.EPOCH, env.compile("timestamp(s)").evaluate(Map.of("s", "1970-01-01T00:00:00Z")));
    // Comprehension sizes over variable ranges keep their counting lowering.
    assertEquals(
        5L,
        env.compile(
                "size(xs.filter(i, i > 1)) + size(xs.transformList(i, v, v)) + size(xs.map(i, i))")
            .evaluate(Map.of("xs", List.of(1L, 2L))));
    assertEquals(2L, env.compile("size(xs.sortBy(i, i))").evaluate(Map.of("xs", List.of(2L, 1L))));
    assertEquals(
        CelException.Code.NO_OVERLOAD,
        assertThrows(CelException.class, () -> env.parse("size(x, 1)").evaluate(Map.of("x", 1L)))
            .code());
    assertEquals(3L, env.compile("size(b'abc' + b'')").evaluate());
    assertEquals(1L, env.compile("optional.of(1).value()").evaluate());
    assertEquals(false, env.compile("optional.none().hasValue()").evaluate());
    assertEquals(CelType.INT, env.compile("type(1)").evaluate());
    var invalidPattern = env.compile("'abc'.matches('(')");
    CelException e = assertThrows(CelException.class, () -> invalidPattern.evaluate());
    assertEquals(CelException.Code.INVALID_ARGUMENT, e.code());
    assertEquals("invalid regular expression", e.issues().get(0).message());
    assertTrue(e.expressionId() > 0);
    assertEquals(1, e.line());
    assertEquals(
        CelException.Code.NO_OVERLOAD,
        assertThrows(CelException.class, () -> env.compile("same(dyn(1u))").evaluate()).code());
    assertEquals(
        CelException.Code.NO_OVERLOAD,
        assertThrows(CelException.class, () -> env.parse("dyn(1).matches('a')").evaluate()).code());
    assertEquals(
        CelException.Code.DIVIDE_BY_ZERO,
        assertThrows(CelException.class, () -> env.compile("[1 / 0]").evaluate()).code());
    // Prepared templates carry folds; every instantiation and evaluation agrees.
    PreparedProgram prepared = env.prepare("[1, 2, 3].map(i, i * 2).size() + x");
    for (int i = 0; i < 2; i++) {
      Program program = prepared.instantiate();
      assertEquals(4L, program.evaluate(Map.of("x", 1L)));
      assertEquals(5L, program.evaluate(Map.of("x", 2L)));
    }
    // Explicit unknown constants and host functions are never folded.
    Environment unknowns =
        Cel.newBuilder()
            .constant("u", Unknown.of("u"))
            .function("same", List.of(CelType.DYN), CelType.DYN, args -> args.get(0))
            .build();
    assertEquals(Unknown.of("u"), unknowns.compile("u + 1").evaluate());
    assertEquals(Unknown.of("u"), unknowns.compile("same(u)").evaluate());
    int[] calls = new int[1];
    Environment host =
        Cel.newBuilder()
            .function(
                "count",
                List.of(CelType.INT),
                CelType.INT,
                args -> {
                  calls[0]++;
                  return args.get(0);
                })
            .function("size", List.of(CelType.INT), CelType.INT, args -> -1L)
            .build();
    Program counted = host.compile("count(1 + 1)");
    assertEquals(0, calls[0]);
    assertEquals(2L, counted.evaluate());
    assertEquals(2L, counted.evaluate());
    assertEquals(2, calls[0]);
    // A host binding named like a standard, time or extension function keeps that dispatch when
    // unchecked, so its declared signature is not checked statically.
    assertEquals(3L, host.parse("size('abc')").evaluate());
    Environment shadowing =
        Cel.newBuilder()
            .validation(Environment.Validation.STRICT)
            .function("getLabel", List.of(CelType.INT), CelType.INT, args -> args.get(0))
            .function("reverse", List.of(CelType.INT), CelType.INT, args -> args.get(0))
            .build();
    for (String source : List.of("getLabel('a')", "reverse(1)"))
      assertEquals(
          source,
          CelException.Code.NO_OVERLOAD,
          assertThrows(CelException.class, () -> shadowing.parse(source).evaluate()).code());
  }

  @Test
  public void ordinaryCallsRetainNestedValidationAndBindingDependencies() {
    var env = Cel.newBuilder().variable("x", CelType.INT).constant("u", Unknown.of("u")).build();
    var program = env.compile("cel.bind(v,x,[1,2].map(i,i+v)).size()");
    assertEquals(2L, program.evaluate(Map.of("x", 1L)));
    assertEquals(
        CelException.Code.OVERFLOW,
        assertThrows(CelException.class, () -> program.evaluate(Map.of("x", Long.MAX_VALUE)))
            .code());
    assertEquals(Unknown.of("u"), env.compile("optional.of(u + 1).hasValue()").evaluate());
    assertEquals(
        CelException.Code.TYPE,
        rejects(Cel.newBuilder().homogeneousLiterals(true).build(), "size([1, 'a'])").code());
  }

  @Test
  public void foldedSubtreesChargeTheOriginalBudget() {
    try (Context context = Context.newBuilder("cel").build()) {
      context.enter();
      try {
        for (String source :
            List.of(
                "1 + 2 + 3",
                "(1 + 2) + x + (3 + 4)",
                "[1, 2, 3].map(i, i * 2).size()",
                "size(xs.map(i, [1, 2][0]))",
                "'abc'.matches('^a') && x > 0",
                "s.matches('(') || b",
                "{'a': [1, 2]}.a[1] + x",
                "[1, 2].exists(i, i == 2) && b",
                "cel.bind(v, 1 + 1, v + x)",
                "x + 1 / 0",
                "x > 0 || 1 / 0 == 0",
                "same(dyn(1u)) + x",
                "[1, 2, 3, 4, 5, 6, 7, 8].map(i, i + 1).size() + x")) {
          var folded = new ArrayList<Object>();
          var instrumented = new ArrayList<Object>();
          for (long budget = 1; budget <= 48; budget++) {
            Environment env =
                Cel.newBuilder()
                    .evaluationBudget(budget)
                    .variable("x", CelType.INT)
                    .variable("b", CelType.BOOL)
                    .variable("s", CelType.STRING)
                    .variable("xs", CelType.list(CelType.INT))
                    .function("same", List.of(CelType.INT), CelType.INT, args -> args.get(0))
                    .build();
            Map<String, Object> bindings =
                Map.of("x", 1L, "b", true, "s", "abc", "xs", List.of(1L, 2L));
            folded.add(outcome(env.compile(source), bindings));
            Source truffleSource = Source.newBuilder("cel", source, "budget.cel").build();
            instrumented.add(outcome(env.compile(truffleSource), bindings));
          }
          assertEquals(source, instrumented, folded);
          assertNotEquals(source, folded.get(0), folded.get(folded.size() - 1));
        }
      } finally {
        context.leave();
      }
    }
  }

  private static @Nullable Object outcome(Program program, Map<String, Object> bindings) {
    try {
      return program.evaluate(bindings);
    } catch (CelException e) {
      return e.code();
    }
  }

  @Test
  public void foldingIsBounded() {
    Environment env = Cel.newBuilder().variable("x", CelType.INT).build();
    // Large results are computed but not embedded; the evaluation still produces them.
    ExprNode large = new Parser("lists.range(5000)", env).parse();
    env.prepare("lists.range(5000)", large, true);
    assertNull(large.fold);
    ExprNode small = new Parser("lists.range(5000).size() + x", env).parse();
    env.prepare("lists.range(5000).size() + x", small, true);
    assertEquals(5000L, requireNonNull(small.children[0].fold).value());
    assertEquals(5000L, env.compile("size(lists.range(5000))").evaluate());
    // Plan-time work is bounded by one evaluation budget in total, after which nothing folds.
    String heavy = "[lists.range(600000), lists.range(600000)].size() + (1 + 1)";
    ExprNode tree = new Parser(heavy, env).parse();
    env.prepare(heavy, tree, true);
    assertNull(tree.fold);
    assertNull(tree.children[1].fold);
    assertEquals(
        CelException.Code.RESOURCE_EXHAUSTED,
        assertThrows(CelException.class, () -> env.compile(heavy).evaluate()).code());
    // Exhausting the budget while folding leaves the subtree to evaluation.
    Environment tiny = Cel.newBuilder().evaluationBudget(4).build();
    assertEquals(
        CelException.Code.RESOURCE_EXHAUSTED,
        assertThrows(CelException.class, () -> tiny.compile("1 + 2 + 3 + 4").evaluate()).code());
    assertEquals(
        10L, Cel.newBuilder().evaluationBudget(7).build().compile("1 + 2 + 3 + 4").evaluate());
  }

  @Test
  public void stringConcatenationChargesProportionallyToResultLength() {
    // The fuzz-harness configuration: untrusted CEL text with a tight evaluation budget.
    Environment env =
        Cel.newBuilder()
            .inferVariables(true)
            .maxSourceLength(4096)
            .maxAstNodes(2048)
            .maxDepth(64)
            .evaluationBudget(10000)
            .build();
    // A nested cel.bind chain that doubles a ~1900-char string at each level. The source
    // is ~2.3 KB (well under maxSourceLength), the AST is ~85 nodes (well under
    // maxAstNodes), and the depth is ~10 (well under maxDepth). Without length-proportional
    // charging, the flat one-tick-per-node charge lets the chain allocate exponentially
    // while consuming only a few dozen ticks, OOMing the JVM at both plan time and
    // evaluation time.
    String seed = "a".repeat(1900);
    var sb = new StringBuilder();
    for (int i = 0; i < 10; i++) {
      sb.append("cel.bind(b").append(i).append(", ");
      if (i == 0) sb.append("'").append(seed).append("'");
      else sb.append("b").append(i - 1).append(" + b").append(i - 1);
      sb.append(", ");
    }
    sb.append("b9 + b9 == \"x\"");
    for (int i = 0; i < 10; i++) sb.append(")");
    String doubling = sb.toString();
    // Compile-time: the fold attempt catches RESOURCE_EXHAUSTED and skips folding, so
    // parse/prepare succeed without OOM. The expression is left to evaluation.
    assertNotNull(env.parse(doubling));
    assertNotNull(env.prepare(doubling));
    // Evaluation-time: the length-proportional charge exhausts the budget before the
    // exponential allocation, so evaluate throws RESOURCE_EXHAUSTED, not OutOfMemoryError.
    assertEquals(
        CelException.Code.RESOURCE_EXHAUSTED,
        assertThrows(CelException.class, () -> env.parse(doubling).evaluate(Map.of())).code());
    // The evaluation-time variant (free identifier prevents folding) also throws
    // RESOURCE_EXHAUSTED, not OutOfMemoryError.
    String evalDoubling = doubling + " && input";
    Program evalProgram = env.parse(evalDoubling);
    assertEquals(
        CelException.Code.RESOURCE_EXHAUSTED,
        assertThrows(CelException.class, () -> evalProgram.evaluate(Map.of("input", true))).code());
    // Normal string and bytes concatenation still works (no regression).
    assertEquals("abcdef", Cel.compile("'abc' + 'def'").evaluate());
    assertEquals(4L, Cel.compile("size(b'ab' + b'cd')").evaluate());
    // A large single concatenation also charges proportionally and exhausts a small budget.
    Environment tiny = Cel.newBuilder().evaluationBudget(20).build();
    String big = "a".repeat(100);
    assertEquals(
        CelException.Code.RESOURCE_EXHAUSTED,
        assertThrows(
                CelException.class, () -> tiny.compile("'" + big + "' + '" + big + "'").evaluate())
            .code());
    // A small concatenation within the budget still succeeds.
    assertEquals("abcdef", tiny.compile("'abc' + 'def'").evaluate());
  }

  @Test
  public void listConcatenationChargesProportionallyToResultLength() {
    // The fuzz-harness configuration: untrusted CEL text with a tight evaluation budget.
    Environment env =
        Cel.newBuilder()
            .inferVariables(true)
            .maxSourceLength(4096)
            .maxAstNodes(2048)
            .maxDepth(64)
            .evaluationBudget(10000)
            .build();
    // A nested cel.bind chain that doubles a 1000-element list at each level. The source
    // is ~2.5 KB (well under maxSourceLength), the AST is ~1300 nodes (well under
    // maxAstNodes), and the depth is ~20 (well under maxDepth). Without a result-size cap,
    // the flat one-tick-per-node charge lets the chain allocate exponentially while
    // consuming only ~1300 ticks — OOMing the JVM at both plan time and evaluation time —
    // the same gap 86fb114 closed for String/Bytes. List `+` allocates a result proportional
    // to the sum of operand sizes via ArrayList(x) + addAll + List.copyOf; the cap mirrors
    // the 1,000,000-element ceiling on Values.listRange/mapRange and lists.range, and fires
    // before the allocation rather than as an OutOfMemoryError that escapes the optimizer's
    // catch-and-skip-fold.
    String seed = "[0" + ", 0".repeat(999) + "]";
    var sb = new StringBuilder();
    for (int i = 0; i < 10; i++) {
      sb.append("cel.bind(b").append(i).append(", ");
      if (i == 0) sb.append(seed);
      else sb.append("b").append(i - 1).append(" + b").append(i - 1);
      sb.append(", ");
    }
    sb.append("size(b9 + b9) > 0");
    for (int i = 0; i < 10; i++) sb.append(")");
    String doubling = sb.toString();
    // The final concat b9 + b9 produces 1,000 * 2^10 = 1,024,000 elements, which crosses
    // the 1,000,000-element cap, so RESOURCE_EXHAUSTED fires before the allocation.
    // Compile-time: the fold attempt catches RESOURCE_EXHAUSTED and skips folding, so
    // parse/prepare succeed without OOM. The expression is left to evaluation.
    assertNotNull(env.parse(doubling));
    assertNotNull(env.prepare(doubling));
    // Evaluation-time: the cap fires before the exponential allocation, so evaluate throws
    // RESOURCE_EXHAUSTED, not OutOfMemoryError.
    assertEquals(
        CelException.Code.RESOURCE_EXHAUSTED,
        assertThrows(CelException.class, () -> env.parse(doubling).evaluate(Map.of())).code());
    // The evaluation-time variant (free identifier prevents folding) also throws
    // RESOURCE_EXHAUSTED, not OutOfMemoryError.
    String evalDoubling = doubling + " && input";
    Program evalProgram = env.parse(evalDoubling);
    assertEquals(
        CelException.Code.RESOURCE_EXHAUSTED,
        assertThrows(CelException.class, () -> evalProgram.evaluate(Map.of("input", true))).code());
    // Normal list concatenation still works (no regression).
    assertEquals(List.of(1L, 2L, 3L, 4L), Cel.compile("[1, 2] + [3, 4]").evaluate());
    // A single concatenation that crosses the 1,000,000-element cap throws
    // RESOURCE_EXHAUSTED before allocating the result, regardless of budget.
    assertEquals(
        CelException.Code.RESOURCE_EXHAUSTED,
        assertThrows(
                CelException.class,
                () -> Cel.compile("lists.range(500000) + lists.range(500000)").evaluate())
            .code());
    // A small concatenation well under the cap still succeeds.
    assertEquals(List.of(1L, 2L, 3L, 4L), Cel.compile("[1, 2] + [3, 4]").evaluate());
  }

  @Test
  public void constantPatternsArePrecompiledAndDynamicPatternsAreCached() {
    Environment env = standard(Environment.Validation.DEFERRED);
    Program program = env.compile("s.matches('^a+$')");
    assertEquals(true, program.evaluate(Map.of("s", "aaa")));
    assertEquals(false, program.evaluate(Map.of("s", "ab")));
    assertEquals(Unknown.of("s"), program.evaluate(Map.of("s", Unknown.of("s"))));
    Program invalid = env.compile("s.matches('(')");
    assertEquals(
        CelException.Code.INVALID_ARGUMENT,
        assertThrows(CelException.class, () -> invalid.evaluate(Map.of("s", "a"))).code());
    assertEquals(Unknown.of("s"), invalid.evaluate(Map.of("s", Unknown.of("s"))));
    // Operand failures win over the pattern, as they are evaluated first.
    assertEquals(
        CelException.Code.NO_SUCH_KEY,
        assertThrows(
                CelException.class,
                () -> env.compile("string(m['k']).matches('(')").evaluate(Map.of("m", Map.of())))
            .code());
    assertEquals(
        CelException.Code.NO_OVERLOAD,
        assertThrows(
                CelException.class, () -> env.parse("x.matches('a')").evaluate(Map.of("x", 1L)))
            .code());
    assertEquals(true, env.compile("matches('abc', 'b')").evaluate());
    assertEquals(true, env.compile("(s + '').matches(s + '$')").evaluate(Map.of("s", "ab")));
    for (String source : List.of("s.matches(1)", "matches('a')", "duration('1s', 2)"))
      assertEquals(
          source,
          CelException.Code.NO_OVERLOAD,
          assertThrows(CelException.class, () -> env.parse(source).evaluate(Map.of("s", "a")))
              .code());
    // Dynamic patterns: bounded cache, oversized keys bypass it, syntax failures are categorized.
    Environment dyn =
        Cel.newBuilder().variable("s", CelType.STRING).variable("p", CelType.STRING).build();
    Program dynamicProgram = dyn.compile("s.matches(p)");
    for (int i = 0; i < 300; i++)
      assertEquals(
          true, dynamicProgram.evaluate(Map.of("s", "a".repeat(i), "p", "^a{" + i + "}$")));
    assertTrue(Regex.cacheSize() <= 256);
    int size = Regex.cacheSize();
    assertEquals(
        true, dynamicProgram.evaluate(Map.of("s", "a", "p", "^a" + "b?".repeat(2500) + "$")));
    assertEquals(size, Regex.cacheSize());
    assertEquals(
        CelException.Code.INVALID_ARGUMENT,
        assertThrows(CelException.class, () -> dynamicProgram.evaluate(Map.of("s", "a", "p", "(")))
            .code());
    // Instrumented programs keep the precompiled pattern under their wrappers.
    try (Context context = Context.newBuilder("cel").build()) {
      context.enter();
      try {
        Source source = Source.newBuilder("cel", "s.matches('^a+$')", "regex.cel").build();
        assertEquals(true, env.compile(source).evaluate(Map.of("s", "aa")));
        assertEquals(
            true, env.prepare("s.matches('^a+$')").instantiate(source).evaluate(Map.of("s", "aa")));
      } finally {
        context.leave();
      }
    }
  }

  @Test
  public void durationAndTimeZoneParsingWithoutRegularExpressions() {
    Environment env = standard(Environment.Validation.DEFERRED);
    var durations = new LinkedHashMap<String, Duration>();
    durations.put("1.5s", Duration.ofMillis(1500));
    durations.put(".5s", Duration.ofMillis(500));
    durations.put("1.s", Duration.ofSeconds(1));
    durations.put(
        "1h2m3s4ms5us6ns",
        Duration.ofHours(1).plusMinutes(2).plusSeconds(3).plusMillis(4).plusNanos(5006));
    durations.put("+1µs", Duration.ofNanos(1000));
    durations.put("-1μs", Duration.ofNanos(-1000));
    durations.put("0", Duration.ZERO);
    durations.forEach((text, expected) ->
        assertEquals(text, expected, env.compile("duration(s)").evaluate(Map.of("s", text))));
    for (String text : List.of("", "s", "1", "1.5", ".s", "1x", "1s2", "1ss", "1 s", "+", "1.5.5s"))
      assertEquals(
          text,
          CelException.Code.INVALID_ARGUMENT,
          assertThrows(
                  CelException.class, () -> env.compile("duration(s)").evaluate(Map.of("s", text)))
              .code());
    Program hours = env.compile("t.getHours(s)");
    Instant noon = Instant.parse("2020-01-01T12:00:00Z");
    assertEquals(17L, hours.evaluate(Map.of("t", noon, "s", "05:30")));
    assertEquals(6L, hours.evaluate(Map.of("t", noon, "s", "-05:30")));
    assertEquals(12L, hours.evaluate(Map.of("t", noon, "s", "UTC")));
    for (String zone : List.of("Not/AZone", "ab:cd", "0a:30", "05:x0", "05:3x", "05-30", "5:30"))
      assertEquals(
          zone,
          CelException.Code.INVALID_ARGUMENT,
          assertThrows(CelException.class, () -> hours.evaluate(Map.of("t", noon, "s", zone)))
              .code());
  }

  @Test
  public void homogeneousLiteralValidator() {
    for (Environment.Validation policy : Environment.Validation.values()) {
      Environment env =
          Cel.newBuilder()
              .validation(policy)
              .homogeneousLiterals(true)
              .variable("x", CelType.INT)
              .build();
      CelException list = rejects(env, "[1, 'a']");
      assertEquals(CelException.Code.TYPE, list.code());
      assertEquals(4, list.offset());
      assertEquals(
          "heterogeneous list element: expected int, found string", list.issues().get(0).message());
      CelException map = rejects(env, "{1: 'a', 'b': 2}");
      assertEquals(2, map.issues().size());
      assertEquals(9, map.issues().get(0).offset());
      assertEquals(14, map.issues().get(1).offset());
      assertEquals(CelException.Code.TYPE, rejects(env, "[[1], ['a']]").code());
      assertEquals(CelException.Code.TYPE, rejects(env, "[?optional.of(1), 'a']").code());
      for (String source :
          List.of(
              "[1, dyn('a'), x]",
              "[?optional.of(1), 2]",
              "{'a': 1, 'b': x}",
              "[]",
              "{}",
              "[[1], [2]]",
              "[1.0, 2.0]")) assertNotNull(source, env.compile(source).evaluate(Map.of("x", 1L)));
    }
    assertEquals(List.of(1L, "a"), Cel.compile("[1, 'a']").evaluate());
  }

  @Test
  // NullAway: deliberately passes null to check that the API rejects it.
  @SuppressWarnings("NullAway")
  public void comprehensionNestingValidator() {
    Environment env =
        Cel.newBuilder().maxComprehensionNesting(1).variable("x", CelType.INT).build();
    CelException nested = rejects(env, "[1].all(i, [2].all(j, j > i))");
    assertEquals(CelException.Code.RESOURCE_EXHAUSTED, nested.code());
    assertEquals(11, nested.offset());
    assertEquals(
        CelException.Code.RESOURCE_EXHAUSTED,
        rejects(env, "cel.bind(v, 1, [1].all(i, i > v))").code());
    assertEquals(
        CelException.Code.RESOURCE_EXHAUSTED,
        rejects(env, "[1].map(i, [2].filter(j, j > i))").code());
    for (String source :
        List.of(
            "[1].all(i, i > 0) && [2].exists(j, j > 1)",
            "optional.of(1).optMap(v, [1].all(i, i > v)).value()",
            "has({'a': 1}.a)",
            "[x].sortBy(i, i)"))
      assertNotNull(source, env.compile(source).evaluate(Map.of("x", 1L)));
    assertEquals(true, Cel.compile("[1].all(i, [2].all(j, [3].all(k, k > j)))").evaluate());
    // More than eight simultaneously bound variables grow the analysis scope.
    String chain = "a + b + c + d + e + f + g + h + i";
    for (String name : List.of("i", "h", "g", "f", "e", "d", "c", "b", "a"))
      chain = "cel.bind(" + name + ", x, " + chain + ")";
    assertEquals(9L, Cel.compile(chain).evaluate(Map.of("x", 1L)));
    assertEquals(9L, Cel.compile(chain.replace("x,", "1,")).evaluate());
    var nesting = Cel.newBuilder();
    assertThrows(IllegalArgumentException.class, () -> nesting.maxComprehensionNesting(0));
    var validationBuilder = Cel.newBuilder();
    assertThrows(NullPointerException.class, () -> validationBuilder.validation(null));
  }

  @Test
  public void conditionAnalysisDistinguishesBooleansFromOtherFoldedValuesAndFailures() {
    Environment env = Cel.newBuilder().variable("x", CelType.INT).build();
    var context = new EvalContext(env, Map.of());
    // Policy analysis inspects prepared subtrees, including already folded expressions.
    // Nonboolean values and certain CEL errors must never become reachability findings.
    for (String source : List.of("42", "1 + 1", "1 / 0 == 0", "x > 0"))
      assertNull(source, Optimizer.constantBoolean(env.prepare(source).expression(), context));
    assertEquals(
        Boolean.TRUE, Optimizer.constantBoolean(env.prepare("1 + 1 == 2").expression(), context));
    assertEquals(
        Boolean.FALSE, Optimizer.constantBoolean(env.prepare("1 + 1 == 3").expression(), context));
  }

  @Test
  // Deliberately pass null to verify rejection by the public API.
  @SuppressWarnings("NullAway")
  public void issuesAndLocations() {
    assertThrows(IllegalArgumentException.class, () -> new CelException(List.of()));
    assertThrows(
        NullPointerException.class, () -> new CelException.Issue(null, "message", 0, -1, -1));
    var issue = new CelException.Issue(CelException.Code.TYPE, "bad", 4, -1, -1);
    assertEquals("bad at offset 4", issue.toString());
    var located = issue.locate("ab\ncd");
    assertEquals(2, located.line());
    assertEquals(2, located.column());
    assertSame(located, located.locate("ab\ncd"));
    assertEquals("bad at offset 4 (line 2, column 2)", located.toString());
    assertSame(issue, issue.locate("ab"));
    var unknown = new CelException.Issue(CelException.Code.TYPE, "bad", -1, -1, -1);
    assertSame(unknown, unknown.locate("ab"));
    assertEquals(
        "bad", new CelException.Issue(CelException.Code.TYPE, "bad", -1, -1, -1).toString());
    CelException runtime = new CelException(CelException.Code.OVERFLOW, "overflow");
    assertSame(runtime, runtime.locate("1 + 1"));
    assertEquals(-1, runtime.line());
    assertEquals(-1, runtime.column());
    assertEquals(-1, runtime.offset());
    assertEquals(
        List.of(new CelException.Issue(CelException.Code.OVERFLOW, "overflow", -1, -1, -1)),
        runtime.issues());
    CelException end = new CelException(CelException.Code.SYNTAX, "unexpected end", 2).locate("1+");
    assertEquals(1, end.line());
    assertEquals(3, end.column());
  }
}
