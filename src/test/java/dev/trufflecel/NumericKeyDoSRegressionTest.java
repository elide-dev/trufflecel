package dev.trufflecel;

import static java.util.Objects.requireNonNull;
import static org.junit.Assert.*;

import java.util.*;
import org.junit.Test;

/**
 * Regression tests for the numeric-key map construction budget bypass (quadratic CPU / DoS).
 *
 * <p>Pre-fix, {@code Values.key} linearly scanned the accumulated key set on every numeric-key
 * insert, making {@code transformMapEntry} and {@code cel.@mapInsert} build n-entry maps with ~n²/2
 * uncharged comparisons while {@code actualCost()} grew only linearly. Post-fix, an O(1) {@code
 * BigInteger}-indexed set in {@link HostCollections.NumericKeyMap} detects cross-type {@code
 * Long}/{@code UInt} duplicates, and {@code mergeEntries} charges one {@code ctx.tick()} per merged
 * entry so the budget observes the per-entry work.
 */
// jspecify is not yet a dependency (dev.trufflecel is not @NullMarked package-by-package;
// see docs/TRUFFLECHECK_BASELINE.md), so this top-level test class is not @NullMarked.
@SuppressWarnings("RequireExplicitNullMarking")
public class NumericKeyDoSRegressionTest {

  @Test
  public void exploitScenarioFromBugReportAborts() {
    var env = Cel.newBuilder().build(); // default 1,000,000-op budget
    var program = env.compile("lists.range(160000).transformMapEntry(i, v, {i: v})");
    var start = System.currentTimeMillis();
    var ex = assertThrows(CelException.class, program::evaluate);
    var elapsed = System.currentTimeMillis() - start;
    assertEquals(CelException.Code.RESOURCE_EXHAUSTED, ex.code());
    assertTrue("Expected sub-second abort; was " + elapsed + "ms", elapsed < 5_000);
  }

  @Test
  public void largeTransformMapEntryWithNumericKeysIsLinearAndFast() {
    var env = Cel.newBuilder().evaluationBudget(10_000_000L).build();
    int n = 80_000;
    var program = env.compile("lists.range(" + n + ").transformMapEntry(i, v, {i: v})");
    var start = System.currentTimeMillis();
    var result = program.evaluateWithDetails(Map.of(), EvaluationOptions.newBuilder().build());
    var elapsed = System.currentTimeMillis() - start;
    assertEquals(n, requireNonNull(((Map<?, ?>) result.value())).size());
    assertTrue("Expected sub-second; was " + elapsed + "ms", elapsed < 5_000);
    assertTrue(
        "Expected linear charged cost (~7n); was " + result.actualCost(),
        result.actualCost() < 10L * n);
  }

  @Test
  public void smallBudgetAbortsTransformMapEntryWithNumericKeys() {
    var env = Cel.newBuilder().evaluationBudget(1).build();
    var program = env.compile("lists.range(20).transformMapEntry(i, v, {i: v})");
    assertEquals(
        CelException.Code.RESOURCE_EXHAUSTED,
        assertThrows(CelException.class, program::evaluate).code());
  }

  @Test
  public void crossTypeNumericDuplicateKeysRejectedInMapLiteral() {
    var env = Cel.newBuilder().build();
    for (String expr :
        List.of(
            "{1: 'a', 1u: 'b'}",
            "{1u: 'a', 1: 'b'}",
            "{'a': 1, 'a': 2}",
            "{0: 'a', 0u: 'b'}",
            "{0u: 'a', 0: 'b'}",
            "{9223372036854775807: 'a', 9223372036854775807u: 'b'}"))
      assertEquals(
          "Expected INVALID_ARGUMENT for: " + expr,
          CelException.Code.INVALID_ARGUMENT,
          assertThrows(CelException.class, () -> env.compile(expr).evaluate()).code());
    // Negative Long and bit-identical UInt do NOT collide (signed vs unsigned BigInteger).
    assertEquals(
        2,
        requireNonNull(
                ((Map<?, ?>) env.compile("{-1: 'a', 18446744073709551615u: 'b'}").evaluate()))
            .size());
  }

  @Test
  public void crossTypeNumericDuplicateKeysRejectedInTransformMapEntry() {
    var env = Cel.newBuilder().build();
    for (String expr :
        List.of(
            "[0, 1].transformMapEntry(i, v, i == 0 ? {0u: 'x'} : {0: 'y'})",
            "[0, 1].transformMapEntry(i, v, i == 0 ? {0: 'x'} : {0u: 'y'})"))
      assertEquals(
          CelException.Code.INVALID_ARGUMENT,
          assertThrows(CelException.class, () -> env.compile(expr).evaluate()).code());
  }

  @Test
  public void mapInsertCanonicalPathBoundsAtSmallN() {
    var env = Cel.newBuilder().build();
    var parsed = CanonicalAst.parse(env, "lists.range(4000).transformMapEntry(i, v, {i: v})");
    var program = CanonicalAst.program(env, parsed);
    var budget = EvaluationOptions.newBuilder().budget(50_000).build();
    var start = System.currentTimeMillis();
    var result = program.evaluateWithDetails(Map.of(), budget);
    var elapsed = System.currentTimeMillis() - start;
    assertEquals(CelException.Code.RESOURCE_EXHAUSTED, requireNonNull(result.error()).code());
    assertTrue("Expected sub-second abort; was " + elapsed + "ms", elapsed < 5_000);
  }

  @Test
  public void transformMapAndMapLiteralsWithMixedNumericKeysStillWork() {
    var env = Cel.newBuilder().build();
    assertEquals(
        Map.of(0L, "a", 1L, "b"), env.compile("{0: 'a', 1: 'b'}.transformMap(k, v, v)").evaluate());
    assertEquals(
        CelException.Code.INVALID_ARGUMENT,
        assertThrows(CelException.class, () -> env.compile("{'a': 1, 'a': 2}").evaluate()).code());
    assertEquals(
        2, requireNonNull(((Map<?, ?>) env.compile("{1: 'a', 2: 'b'}").evaluate())).size());
  }

  @Test
  public void transformMapEntryWithLargeNStillProducesCorrectResult() {
    var env = Cel.newBuilder().evaluationBudget(10_000_000L).build();
    int n = 5_000;
    var result =
        (Map<?, ?>)
            env.compile("lists.range(" + n + ").transformMapEntry(i, v, {i: v})").evaluate();
    assertEquals(n, requireNonNull(result).size());
    assertEquals(0L, result.get(0L));
    assertEquals((long) (n - 1), result.get((long) (n - 1)));
    assertEquals((long) (n / 2), result.get((long) (n / 2)));
  }

  @Test
  public void mapInsertDirectRejectsCrossTypeNumericDuplicates() {
    // `cel.@mapInsert` is a canonical-internal function (not reachable from CEL source, which
    // rejects `@` with SYNTAX). Dispatch it directly via ExtensionFunctions.apply — the same
    // dispatch the canonical-AST path uses when transformMapEntry desugars to cel.@mapInsert.
    var env = Cel.newBuilder().build();
    var ctx = new EvalContext(env, Map.of());
    assertEquals(
        CelException.Code.INVALID_ARGUMENT,
        assertThrows(
                CelException.class,
                () ->
                    ExtensionFunctions.apply(
                        "cel.@mapInsert",
                        new Object[] {Map.of(1L, "a"), Map.of(new UInt(1L), "b")},
                        ctx))
            .code());
    // Distinct cross-type keys merge fine.
    var ctx2 = new EvalContext(env, Map.of());
    Object merged =
        ExtensionFunctions.apply(
            "cel.@mapInsert", new Object[] {Map.of(1L, "a"), Map.of(2L, "b")}, ctx2);
    assertEquals(Map.of(1L, "a", 2L, "b"), merged);
  }

  @Test
  public void stringKeyedTransformMapEntryStillAbortsUnderBudget() {
    var env = Cel.newBuilder().evaluationBudget(1).build();
    var program = env.compile("lists.range(20).transformMapEntry(i, v, {'k' + string(i): v})");
    assertEquals(
        CelException.Code.RESOURCE_EXHAUSTED,
        assertThrows(CelException.class, program::evaluate).code());
  }

  @Test
  public void crossTypeNumericDuplicateKeysRejectedInTransformMap() {
    var env = Cel.newBuilder().inferVariables(true).build();
    var receiver = new LinkedHashMap<Object, String>();
    receiver.put(1L, "a");
    receiver.put(new UInt(1), "b");
    var program = env.compile("m.transformMap(k, v, v)");
    var args = Map.of("m", receiver);
    var ex = assertThrows(CelException.class, () -> program.evaluate(args));
    assertEquals(CelException.Code.INVALID_ARGUMENT, ex.code());
    String message = ex.getMessage();
    assertNotNull(message);
    assertTrue(message.contains("transformed key"));
  }

  @Test
  public void invalidDoubleKeyRejectedInTransformMap() {
    var env = Cel.newBuilder().inferVariables(true).build();
    var receiver = new LinkedHashMap<Object, String>();
    receiver.put(1.0, "x");
    var doubleProgram = env.compile("m.transformMap(k, v, v)");
    var doubleArgs = Map.of("m", receiver);
    var ex = assertThrows(CelException.class, () -> doubleProgram.evaluate(doubleArgs));
    assertEquals(CelException.Code.INVALID_ARGUMENT, ex.code());
    String message = ex.getMessage();
    assertNotNull(message);
    assertTrue(message.contains("transformed key"));
  }

  @Test
  public void chainedTransformMapRejectsDuplicatesInFastPath() {
    var env = Cel.newBuilder().inferVariables(true).build();
    var receiver = new LinkedHashMap<Object, String>();
    receiver.put(1L, "a");
    receiver.put(new UInt(1), "b");
    var chainedProgram = env.compile("m.transformMap(k, v, v).transformMap(k, v, v)");
    var chainedArgs = Map.of("m", receiver);
    var ex = assertThrows(CelException.class, () -> chainedProgram.evaluate(chainedArgs));
    assertEquals(CelException.Code.INVALID_ARGUMENT, ex.code());
  }

  @Test
  public void transformMapKeyValidationMatchesCanonicalPath() {
    // Cross-type numeric duplicates and Double keys are only reachable via host bindings; CEL map
    // literals and transformMapEntry already reject them on both paths, so the divergent inputs
    // here
    // pin fast-path/canonical-path parity for transformMap itself.
    var env = Cel.newBuilder().inferVariables(true).build();
    String source = "m.transformMap(k, v, v)";
    var crossType = new LinkedHashMap<Object, String>();
    crossType.put(1L, "a");
    crossType.put(new UInt(1), "b");
    var doubleKey = new LinkedHashMap<Object, String>();
    doubleKey.put(1.0, "x");
    for (var receiver : List.of(crossType, doubleKey)) {
      var fastArgs = Map.of("m", receiver);
      var fastProgram = env.compile(source);
      var fast = assertThrows(CelException.class, () -> fastProgram.evaluate(fastArgs));
      var canonicalProgram = CanonicalAst.program(env, CanonicalAst.parse(env, source));
      var canonical = assertThrows(CelException.class, () -> canonicalProgram.evaluate(fastArgs));
      assertEquals(
          "fast and canonical paths reject " + receiver + " identically",
          fast.code(),
          canonical.code());
      assertEquals(CelException.Code.INVALID_ARGUMENT, fast.code());
      String canonicalMessage = canonical.getMessage();
      assertNotNull(canonicalMessage);
      assertTrue(canonicalMessage.contains("transformed key"));
    }
    // Control: valid Long+UInt host keys succeed with identical results on both paths.
    var valid = new LinkedHashMap<Object, String>();
    valid.put(1L, "a");
    valid.put(new UInt(2), "b");
    assertEquals(
        env.compile(source).evaluate(Map.of("m", valid)),
        CanonicalAst.program(env, CanonicalAst.parse(env, source)).evaluate(Map.of("m", valid)));
  }
}
