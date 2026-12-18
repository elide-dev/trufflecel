package dev.trufflecel;

import static java.util.Objects.requireNonNull;
import static org.junit.Assert.*;

import com.oracle.truffle.api.source.Source;
import java.math.BigInteger;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import org.graalvm.polyglot.Context;
import org.jspecify.annotations.Nullable;
import org.junit.Test;

public class RuntimeTest {
  @Test
  public void elideContract() {
    var p = Cel.compile("user.age >= 18 && 'admin' in user.roles");
    assertEquals(Set.of("user"), p.variables());
    assertTrue(p.test(Map.of("user", Map.of("age", 30, "roles", List.of("admin")))));
    assertFalse(p.test(Map.of("user", Map.of("age", 12, "roles", List.of("admin")))));
    assertEquals(7L, Cel.compile("1 + 2 * 3").evaluate());
    assertEquals("1 + 2 * 3", Cel.compile("1 + 2 * 3").source());
    assertNull(Cel.compile("null").evaluate());
    assertArrayEquals(
        new byte[] {1, 2}, (byte[]) Cel.compile("b").evaluate(Map.of("b", new byte[] {1, 2})));
    assertTrue(
        Cel.compile("xs.all(x, type(x) == int)")
            .test(Map.of("xs", List.of(1, (short) 2, (byte) 3))));
    assertEquals(1.5, Cel.compile("x").evaluate(Map.of("x", 1.5f)));
    assertEquals(List.of(1L, 2L), Cel.compile("x").evaluate(Map.of("x", new Object[] {1, 2})));
    assertEquals(
        Arrays.asList(null, Map.of("k", List.of(2L))),
        Cel.compile("[null, {'k': [2]}]").evaluate());
    var notBoolean = Cel.compile("1");
    assertThrows(CelException.class, () -> notBoolean.test());
    var allowed = Set.of("allowed");
    assertThrows(CelException.class, () -> Cel.compile("missing", allowed));
    var unbound = Cel.compile("missing");
    assertThrows(CelException.class, () -> unbound.evaluate());
  }

  @Test
  public void nestedScopesAndConcurrentReuse() throws InterruptedException, ExecutionException {
    var p = Cel.compile("x == 1 && [2].exists(x, x == 2) && ys.map(y, y + x).size() == 1");
    assertEquals(Set.of("x", "ys"), p.variables());
    try (var executor = Executors.newFixedThreadPool(8)) {
      var calls = new ArrayList<Callable<Boolean>>();
      for (int i = 0; i < 200; i++) {
        final int n = i;
        calls.add(() -> p.test(Map.of("x", 1, "ys", List.of(n))));
      }
      for (var result : executor.invokeAll(calls)) assertTrue(result.get());
    }
    assertTrue(Cel.compile("[1,2].all(x, [3,4].all(x, x > 2))").test());
  }

  @Test
  public void localSlotsRespectRangesShadowingAndPreparedSources() throws Exception {
    var environment = Cel.newBuilder().variable("x", CelType.INT).build();
    String expression =
        "[1,2].map(x, [x,x+1].transformList(i,x, optional.of(x).optMap(y,y+i+.x).value()))";
    var prepared = environment.prepare(expression);
    try (Context context = Context.newBuilder("cel").build()) {
      context.enter();
      try {
        Source source = Source.newBuilder("cel", expression, "locals.cel").build();
        for (Program program :
            List.of(
                prepared.instantiate(),
                prepared.instantiate(source),
                environment.compile(source))) {
          assertEquals(
              List.of(List.of(11L, 13L), List.of(12L, 14L)), program.evaluate(Map.of("x", 10L)));
          assertEquals(
              List.of(List.of(21L, 23L), List.of(22L, 24L)), program.evaluate(Map.of("x", 20L)));
        }
      } finally {
        context.leave();
      }
    }
  }

  @Test
  public void reentrantEvaluationsKeepIndependentBindingsAndBudgets() throws Exception {
    try (Context context = Context.newBuilder("cel").build()) {
      context.enter();
      try {
        for (boolean observable : new boolean[] {false, true}) {
          Program[] current = new Program[1];
          var environment =
              Cel.newBuilder()
                  .variable("x", CelType.INT)
                  .evaluationBudget(12)
                  .function(
                      "recur",
                      List.of(CelType.INT),
                      CelType.INT,
                      args -> requireNonNull(current[0].evaluate(Map.of("x", args.get(0)))))
                  .build();
          String expression = "x == 0 ? 0 : recur(x - 1) + x";
          current[0] =
              observable
                  ? environment.compile(
                      Source.newBuilder("cel", expression, "reentrant.cel").build())
                  : environment.compile(expression);
          assertEquals(55L, current[0].evaluate(Map.of("x", 10L)));
          assertEquals(6L, current[0].evaluate(Map.of("x", 3L)));
          String excessive = "x == 0 ? 0 : recur(x - 1) + x + x + x";
          var limited =
              observable
                  ? environment.compile(Source.newBuilder("cel", excessive, "budget.cel").build())
                  : environment.compile(excessive);
          assertEquals(
              CelException.Code.RESOURCE_EXHAUSTED,
              assertThrows(CelException.class, () -> limited.evaluate(Map.of("x", 1L))).code());
          assertEquals(3L, current[0].evaluate(Map.of("x", 2L)));
        }
      } finally {
        context.leave();
      }
    }
  }

  @Test
  public void hostEntryRetainsTruffleFramesAcrossReentryAndFailures() {
    Program[] programs = new Program[2];
    var innerEnvironment =
        Cel.newBuilder()
            .variable("x", CelType.INT)
            .function(
                "inspect",
                List.of(),
                CelType.INT,
                args -> {
                  var frames = new ArrayList<com.oracle.truffle.api.CallTarget>();
                  com.oracle.truffle.api.Truffle.getRuntime()
                      .iterateFrames(frame -> {
                        var target = frame.getCallTarget();
                        if (target.equals(programs[0].callTarget())
                            || target.equals(programs[1].callTarget())) frames.add(target);
                        return null;
                      });
                  assertEquals(List.of(programs[0].callTarget(), programs[1].callTarget()), frames);
                  return 10L;
                })
            .build();
    programs[0] = innerEnvironment.compile("inspect() / x");
    programs[1] =
        Cel.newBuilder()
            .variable("x", CelType.INT)
            .function(
                "nested",
                List.of(CelType.INT),
                CelType.INT,
                args -> requireNonNull(programs[0].evaluate(Map.of("x", args.get(0)))))
            .build()
            .compile("nested(x)");
    for (long x : new long[] {2, 0, 5}) {
      if (x == 0)
        assertEquals(
            CelException.Code.DIVIDE_BY_ZERO,
            assertThrows(CelException.class, () -> programs[1].evaluate(Map.of("x", x))).code());
      else assertEquals(10L / x, programs[1].evaluate(Map.of("x", x)));
      assertNull(
          com.oracle.truffle.api.Truffle.getRuntime()
              .iterateFrames(frame ->
                  frame.getCallTarget().equals(programs[0].callTarget())
                          || frame.getCallTarget().equals(programs[1].callTarget())
                      ? frame
                      : null));
    }
  }

  @Test
  public void frameLocalsSurviveReentrantEvaluationAndNestedRanges() {
    Program[] current = new Program[1];
    var environment =
        Cel.newBuilder()
            .variable("n", CelType.INT)
            .evaluationBudget(20)
            .function(
                "recur",
                List.of(CelType.INT),
                CelType.INT,
                args -> requireNonNull(current[0].evaluate(Map.of("n", args.get(0)))))
            .build();
    var prepared = environment.prepare("n == 0 ? 0 : [n].map(x, recur(x - 1) + x)[0]");
    current[0] = prepared.instantiate();
    assertEquals(55L, current[0].evaluate(Map.of("n", 10L)));
    assertEquals(6L, current[0].evaluate(Map.of("n", 3L)));
    assertEquals(
        List.of(List.of(2L, 3L), List.of(4L, 5L)),
        Cel.compile("[1,2].map(x, [x,x+1].map(y,y+x))").evaluate());
    assertEquals(
        List.of(List.of(10L, 20L), List.of(10L, 20L)),
        Cel.compile("[1,2].map(x, [10,20].map(x,x))").evaluate());
  }

  @Test
  public void deepScopesRestoreShadowedAndAbsoluteBindings() {
    String nested = "x == 6 && .x == 99";
    for (int i = 6; i >= 1; i--) nested = "[" + i + "].all(x, " + nested + ") && x == " + (i - 1);
    var p = Cel.compile("[0].all(x, " + nested + ") && x == 99");
    assertTrue(p.test(Map.of("x", 99L)));
    assertFalse(p.test(Map.of("x", 98L)));
    assertTrue(Cel.compile("[null].all(x, x == null)").test());
    assertNull(Cel.compile("x").evaluate(Collections.singletonMap("x", null)));
    // Inference declares the absolute reference under its stripped name, so it compiles.
    assertEquals(99L, Cel.compile(".x").evaluate(Map.of("x", 99L)));
    // Without inference, the undeclared absolute reference is still rejected before evaluation.
    var noInference = Cel.newBuilder().inferVariables(false).build();
    assertThrows(CelException.class, () -> noInference.compile(".x"));
  }

  @Test
  public void numericEqualityPreservesSpecialValuesAndMixedPrecision() {
    var equal = Cel.compile("x == y");
    for (Object[] pair :
        List.of(
            new Object[] {Long.MIN_VALUE, Long.MIN_VALUE},
            new Object[] {new UInt(-1L), new UInt(-1L)},
            new Object[] {-0.0, 0.0},
            new Object[] {Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY},
            new Object[] {42L, new UInt(42L)},
            // 2^53 + 1 rounds to 2^53 as a double, so mixed equality (lossy, like ordering) is
            // true.
            new Object[] {9007199254740993L, 9007199254740992.0}))
      assertTrue(equal.test(Map.of("x", pair[0], "y", pair[1])));
    for (Object[] pair :
        List.of(
            new Object[] {Long.MAX_VALUE, Long.MAX_VALUE - 1},
            new Object[] {new UInt(-1L), new UInt(-2L)},
            new Object[] {Double.NaN, Double.NaN},
            new Object[] {Double.NEGATIVE_INFINITY, Double.POSITIVE_INFINITY},
            new Object[] {-1L, new UInt(-1L)}))
      assertFalse(equal.test(Map.of("x", pair[0], "y", pair[1])));
  }

  @Test
  public void mixedNumericEqualityMatchesOrderingAtLossyBoundaries() {
    // At magnitudes where IEEE-754 rounding collapses distinct integers onto the same double,
    // `x == y` must agree with `x <= y && x >= y` (CEL spec: e1 <= e2 == (e1 < e2) || (e1 == e2)).
    for (Object[] c :
        new Object[][] {
          // MaxUint64 (2^64 - 1) vs 2^64 as double: both round to 2^64.
          {"18446744073709551615u == 18446744073709551616.0", true},
          {"18446744073709551615u != 18446744073709551616.0", false},
          {"18446744073709551615u <= 18446744073709551616.0", true},
          {"18446744073709551615u >= 18446744073709551616.0", true},
          {"18446744073709551615u < 18446744073709551616.0", false},
          {"18446744073709551615u > 18446744073709551616.0", false},
          // MaxInt64 (2^63 - 1) vs 2^63 as double: both round to 2^63.
          {"9223372036854775807 == 9223372036854775808.0", true},
          {"9223372036854775807 != 9223372036854775808.0", false},
          {"9223372036854775807 <= 9223372036854775808.0", true},
          {"9223372036854775807 >= 9223372036854775808.0", true},
          {"9223372036854775807 < 9223372036854775808.0", false},
          {"9223372036854775807 > 9223372036854775808.0", false},
          // dyn-wrapped MaxUint64 vs 2^64 as double (1.8446744073709552e19 == 2^64).
          {"dyn(18446744073709551615u) == 1.8446744073709552e19", true},
          {"dyn(18446744073709551615u) <= 1.8446744073709552e19", true},
          {"dyn(18446744073709551615u) >= 1.8446744073709552e19", true},
          // dyn-wrapped MaxInt64 vs 2^63 as double.
          {"dyn(9223372036854775807) == 9223372036854775808.0", true},
          {"dyn(9223372036854775807) <= 9223372036854775808.0", true},
          {"dyn(9223372036854775807) >= 9223372036854775808.0", true},
        }) {
      String expr = (String) c[0];
      boolean result = Cel.compile(expr).test();
      if ((boolean) c[1]) assertTrue(expr, result);
      else assertFalse(expr, result);
    }
  }

  @Test
  public void customEqualityCanOverridePrimitivesAndWellKnownConstructors() {
    var builder = Cel.newBuilder().variable("a", CelType.INT).variable("b", CelType.INT);
    var standard = builder.build();
    var calls = new java.util.concurrent.atomic.AtomicInteger();
    builder.objectType(
        new ObjectType() {
          @Override
          public String name() {
            return "google.protobuf.Int64Value";
          }

          @Override
          public Map<String, CelType> fields() {
            return Map.of("value", CelType.INT);
          }

          @Override
          public Object construct(Map<String, Object> fields) {
            return fields.getOrDefault("value", 0L);
          }

          @Override
          public Object get(Object value, String field) {
            return value;
          }

          @Override
          public boolean has(Object value, String field) {
            return field.equals("value");
          }

          @Override
          public boolean accepts(Object value) {
            return value instanceof Long;
          }

          @Override
          public boolean equal(Object a, Object b) {
            calls.incrementAndGet();
            return (Long) a % 10 == (Long) b % 10;
          }
        });
    var custom = builder.build();
    var input = Map.of("a", 1001L, "b", 2001L);
    assertFalse(standard.compile("a == b").test(input));
    assertTrue(standard.compile("a != b").test(input));
    assertTrue(custom.compile("a == b").test(input));
    assertFalse(custom.compile("a != b").test(input));
    assertFalse(custom.compile("a == b").test(Map.of("a", 1001L, "b", 1002L)));
    assertTrue(custom.compile("a != b").test(Map.of("a", 1001L, "b", 1002L)));
    assertTrue(custom.compile("google.protobuf.Int64Value{value: 11} == 21").test());
    assertEquals(5, calls.get());
    assertFalse(standard.compile("google.protobuf.Int64Value{value: 11} == 21").test());
    assertEquals(5, calls.get());
  }

  @Test
  public void inferredDeclarationsDoNotMutateSharedCompilerConfiguration() {
    var builder = Cel.newBuilder().variable("base", CelType.INT).inferVariables(true);
    var environment = builder.build();
    builder.variable("later", CelType.STRING);
    var declared = environment.prepare("base + 1").instantiate();
    var first = environment.compile("base + first");
    var second = environment.prepare("base + second").instantiate();
    assertEquals(Set.of("base"), declared.variables());
    assertEquals(Set.of("base", "first"), first.variables());
    assertEquals(Set.of("base", "second"), second.variables());
    assertEquals(Set.of("base"), environment.compile("base").variables());
    assertEquals(3L, first.evaluate(Map.of("base", 1L, "first", 2L)));
    assertEquals(4L, second.evaluate(Map.of("base", 1L, "second", 3L)));
    var declaredVariables = declared.variables();
    assertThrows(UnsupportedOperationException.class, () -> declaredVariables.add("extra"));
  }

  @Test
  public void singleEntryInputsWorkWithLargerDeclarationEnvironments() {
    var environment =
        Cel.newBuilder()
            .variable("unused", CelType.DYN)
            .variable("x", CelType.DYN)
            .variable("y", CelType.DYN)
            .build();
    for (Program program :
        List.of(environment.compile("x"), environment.prepare("x").instantiate())) {
      assertEquals(Set.of("unused", "x", "y"), program.variables());
      assertEquals(3L, program.evaluate(Map.of("x", 3)));
      assertNull(program.evaluate(Collections.singletonMap("x", null)));
      assertEquals(
          CelException.Code.UNDECLARED,
          assertThrows(CelException.class, () -> program.evaluate(Map.of("y", 3))).code());
    }
    assertEquals(4L, environment.compile(".x + 1").evaluate(Map.of("x", 3)));
    // The first syntactic identifier can be local; the input must still bind the global y.
    assertEquals(
        List.of(4L, 5L), environment.compile("[1,2].map(x, x + y)").evaluate(Map.of("y", 3)));
  }

  @Test
  public void explicitSingletonSnapshotsIsolateMutationDuringEvaluation() {
    var values = new ArrayList<>(List.of(1L));
    var input = new HashMap<String, Object>();
    input.put("xs", values);
    var env =
        Cel.newBuilder()
            .variable("xs", CelType.list(CelType.INT))
            .function(
                "mutate",
                List.of(),
                CelType.BOOL,
                ignored -> {
                  values.set(0, 2L);
                  input.put("xs", List.of(3L));
                  return true;
                })
            .build();
    var program = env.compile("mutate() && xs[0] == 1");
    assertTrue(program.test(Activation.snapshot(input)));
    assertFalse(program.test(Activation.snapshot(input)));
    assertEquals(Set.of("one"), Cel.compile("one").variables());
    assertEquals(Set.of("two"), Cel.compile("two").variables());
  }

  @Test
  public void borrowedBindingsDoNotTraverseUnmatchedInputs() {
    var environment =
        Cel.newBuilder()
            .variable("a", CelType.DYN)
            .variable("b", CelType.DYN)
            .variable("c", CelType.DYN)
            .variable("d", CelType.DYN)
            .build();
    var recursive = new ArrayList<Object>();
    recursive.add(recursive);
    for (Program program :
        List.of(environment.compile("a + b"), environment.prepare("a + b").instantiate())) {
      assertEquals(3L, program.evaluate(Map.of("a", 1L, "b", 2L)));
      assertEquals(3L, program.evaluate(Map.of("a", 1, "b", 2)));
      assertEquals(3L, program.evaluate(Map.of("a", 1L, "b", 2L, "extra", true)));
      for (String key : List.of("c", "extra")) {
        var inputs = Map.of("a", 1L, "b", 2L, key, recursive);
        assertEquals(3L, program.evaluate(inputs));
        assertEquals(
            CelException.Code.RESOURCE_EXHAUSTED,
            assertThrows(CelException.class, () -> Activation.snapshot(inputs)).code());
      }
      assertEquals(
          CelException.Code.UNDECLARED,
          assertThrows(CelException.class, () -> program.evaluate(Map.of("a", 1L, "extra", 2L)))
              .code());
    }
  }

  @Test
  public void scalarActivationSnapshotsSurviveMutationDuringEvaluation() {
    var input = new HashMap<String, Object>();
    input.put("a", 1L);
    input.put("b", 2L);
    var environment =
        Cel.newBuilder()
            .inferVariables(true)
            .function(
                "mutate",
                List.of(),
                CelType.BOOL,
                ignored -> {
                  input.put("a", 11L);
                  input.put("b", 12L);
                  return true;
                })
            .build();
    var program = environment.compile("mutate() && a == 1 && b == 2");
    assertTrue(program.test(Activation.snapshot(input)));
    assertFalse(program.test(Activation.snapshot(input)));
    assertTrue(
        environment
            .compile("a == 1.5 && b == 'x' && enabled")
            .test(Map.of("a", 1.5, "b", "x", "enabled", true)));
    assertEquals(
        15L,
        environment
            .compile("a + b + c + d + e")
            .evaluate(Map.of("a", 1L, "b", 2L, "c", 3L, "d", 4L, "e", 5L)));
  }

  @Test
  public void activationsPreserveMissingBindingsNullsAndSnapshots() {
    var values = new ArrayList<>(List.of(1L));
    var env =
        Cel.newBuilder()
            .inferVariables(true)
            .function(
                "mutate",
                List.of(),
                CelType.BOOL,
                ignored -> {
                  values.set(0, 2L);
                  return true;
                })
            .build();
    var prepared = env.prepare("mutate() && xs[0] == expected");
    var first = prepared.instantiate();
    var second = prepared.instantiate();
    assertTrue(first.test(Activation.snapshot(Map.of("xs", values, "expected", 1L))));
    assertTrue(second.test(Activation.snapshot(Map.of("xs", values, "expected", 2L))));
    assertFalse(first.test(Activation.snapshot(Map.of("xs", values, "expected", 1L))));
    var input = new LinkedHashMap<String, Object>();
    input.put("a", null);
    input.put("b", 1L);
    var nullCheck = Cel.compile("a == null && b == 1");
    assertTrue(nullCheck.test(input));
    input.put("unused", 4L);
    assertTrue(nullCheck.test(input));
    input.remove("b");
    assertEquals(
        CelException.Code.UNDECLARED,
        assertThrows(CelException.class, () -> nullCheck.evaluate(input)).code());
    assertEquals(
        CelException.Code.UNDECLARED,
        assertThrows(CelException.class, () -> Cel.compile("a + b").evaluate(Map.of("a", 1L)))
            .code());
    assertTrue(
        Cel.compile("[1].all(x, x == 1 && .x == y) && x == y").test(Map.of("x", 9L, "y", 9L)));
    assertEquals(
        10L, Cel.compile("a + b + c + d").evaluate(Map.of("a", 1, "b", 2, "c", 3, "d", 4)));
  }

  @Test
  public void normalizedListSnapshotsAreIndependentImmutableAndBounded() {
    byte[] bytes = {1, 2};
    var nested = new ArrayList<>(List.of(3));
    var input = new ArrayList<Object>(Arrays.asList(null, 1, 2.5f, bytes, nested));
    var snapshot = (List<?>) Values.in(input);
    input.clear();
    bytes[0] = 9;
    nested.set(0, 4);
    assertEquals(CelNull.INSTANCE, snapshot.get(0));
    assertEquals(1L, snapshot.get(1));
    Object[] copy = snapshot.toArray();
    copy[1] = 99L;
    assertEquals(1L, snapshot.get(1));
    assertEquals(2.5, snapshot.get(2));
    assertArrayEquals(new byte[] {1, 2}, (byte[]) Values.out(snapshot.get(3)));
    assertEquals(List.of(3L), snapshot.get(4));
    assertThrows(UnsupportedOperationException.class, () -> snapshot.clear());
    assertThrows(UnsupportedOperationException.class, () -> snapshot.remove(0));
    assertThrows(IndexOutOfBoundsException.class, () -> snapshot.get(-1));
    assertThrows(IndexOutOfBoundsException.class, () -> snapshot.get(5));
    assertEquals(List.of(), Values.in(List.of()));
    Iterable<Integer> iterable = () -> List.of(1, 2).iterator();
    assertEquals(List.of(1L, 2L), Values.in(iterable));
    assertEquals(
        CelException.Code.RESOURCE_EXHAUSTED,
        assertThrows(CelException.class, () -> Values.in(Collections.nCopies(1_000_001, 1L)))
            .code());
  }

  @Test
  public void comprehensionRangesKeepSnapshotsAcrossHostMutation() {
    var input = new ArrayList<>(List.of(1L, 2L, 3L));
    var environment =
        Cel.newBuilder()
            .variable("xs", CelType.list(CelType.INT))
            .function(
                "edit",
                List.of(CelType.INT),
                CelType.INT,
                args -> {
                  input.clear();
                  return args.get(0);
                })
            .build();
    var program = environment.compile("xs.map(x, edit(x))");
    assertEquals(List.of(1L, 2L, 3L), program.evaluate(Map.of("xs", input)));
    assertTrue(input.isEmpty());
    input.addAll(List.of(4L, 5L));
    assertEquals(List.of(4L, 5L), program.evaluate(Map.of("xs", input)));
    assertTrue(input.isEmpty());
    assertEquals(List.of(), program.evaluate(Map.of("xs", input)));
  }

  @Test
  public void arithmeticLoweringPreservesSourceResultsErrorsAndBudgets() {
    try (var context = Context.newBuilder("cel").build()) {
      context.enter();
      try {
        for (String expression :
            List.of(
                "x * 2 + 1",
                "(x - 4) * 3 + 7",
                "x * 2 - 1",
                "x + 2 - 3",
                "1 + 2 + 3",
                "(x * 2 + 1) + (y * 3 + 2)",
                "1 / x * 2 + 1",
                "missing * 2 + 1")) {
          var source = Source.newBuilder("cel", expression, "arithmetic.cel").build();
          for (int budget = 1; budget <= 16; budget++) {
            var template =
                Cel.newBuilder()
                    .inferVariables(true)
                    .evaluationBudget(budget)
                    .build()
                    .prepare(expression);
            var lowered = template.instantiate();
            var original = template.instantiate(source);
            for (Object value :
                Arrays.asList(
                    Long.MIN_VALUE,
                    Long.MAX_VALUE,
                    Long.MAX_VALUE / 2 + 1,
                    -1L,
                    0L,
                    42L,
                    3.5,
                    "text",
                    new UInt(1),
                    null,
                    Unknown.of("x"))) {
              var input = new HashMap<String, Object>();
              input.put("x", value);
              input.put("y", 3L);
              assertEquals(
                  expression + " budget=" + budget + " x=" + value,
                  evaluationOutcome(original, input),
                  evaluationOutcome(lowered, input));
            }
          }
        }
      } finally {
        context.leave();
      }
    }
  }

  private static @Nullable Object evaluationOutcome(Program program, Map<String, ?> input) {
    try {
      return program.evaluate(input);
    } catch (CelException e) {
      return List.of(e.code(), e.getMessage());
    }
  }

  @Test
  public void comprehensionSizePreservesVisitsErrorsUnknownsAndBudgets() {
    var calls = new ArrayList<Object>();
    try (var context = Context.newBuilder("cel").build()) {
      context.enter();
      try {
        for (String expression :
            List.of(
                "xs.map(x, observe(x)).size()",
                "size(xs.filter(x, observe(x) > 0))",
                "xs.map(x, observe(x) > 0, 12 / x).size()",
                "xs.filter(x, observe(x) > 0).map(x, observe(12 / x)).size()",
                "xs.map(x, [x,x].map(y, observe(y)).size()).size()",
                "xs.transformList(i, x, observe(i + x)).size()",
                "xs.transformList(i, x, observe(x) > 0, 12 / x).size()",
                "{'a':1,'b':2}.map(k, observe(k)).size()",
                "{'a':1,'b':2}.filter(k, observe(k) == 'a').size()",
                "{'a':1,'b':2}.transformList(k, v, observe(v)).size()",
                "xs.map(x, x / 0).size()",
                "xs.filter(x, dyn(x)).size()")) {
          for (int budget = 1; budget <= 64; budget++) {
            var template =
                Cel.newBuilder()
                    .inferVariables(true)
                    .evaluationBudget(budget)
                    .function(
                        "observe",
                        List.of(CelType.DYN),
                        CelType.DYN,
                        args -> {
                          calls.add(args.get(0));
                          return args.get(0);
                        })
                    .build()
                    .prepare(expression);
            var lowered = template.instantiate();
            var original =
                template.instantiate(Source.newBuilder("cel", expression, "count.cel").build());
            for (Object xs :
                List.of(
                    List.of(),
                    List.of(0L, 2L, -1L),
                    List.of(2L, 0L),
                    List.of(Unknown.of("a"), Unknown.of("b")),
                    List.of(Unknown.of("a"), 0L),
                    List.of(true, false),
                    Unknown.of("xs"),
                    7L)) {
              var input = Map.of("xs", xs);
              calls.clear();
              Object expected = evaluationOutcome(original, input);
              var expectedCalls = List.copyOf(calls);
              calls.clear();
              String diagnostic = expression + " budget=" + budget + " xs=" + xs;
              assertEquals(diagnostic, expected, evaluationOutcome(lowered, input));
              assertEquals(diagnostic, expectedCalls, calls);
            }
          }
        }
      } finally {
        context.leave();
      }
    }
    var custom =
        Cel.newBuilder()
            .container("custom")
            .function("custom.size", List.of(CelType.list(CelType.INT)), CelType.INT, args -> 99L)
            .build();
    assertEquals(99L, custom.compile("size([1,2].map(x, x))").evaluate());
    assertEquals(99L, custom.compile("custom.size([1,2].map(x, x))").evaluate());
  }

  @Test
  public void arithmeticLoweringDoesNotMoveHostCallsAcrossBudgetFailures() {
    var calls = new java.util.concurrent.atomic.AtomicInteger();
    try (var context = Context.newBuilder("cel").build()) {
      context.enter();
      try {
        for (int budget = 1; budget <= 10; budget++) {
          String expression = "step() * 2 + 1";
          var template =
              Cel.newBuilder()
                  .evaluationBudget(budget)
                  .function(
                      "step", List.of(), CelType.INT, ignored -> (long) calls.incrementAndGet())
                  .build()
                  .prepare(expression);
          var lowered = template.instantiate();
          var original =
              template.instantiate(Source.newBuilder("cel", expression, "host-call.cel").build());
          calls.set(0);
          Object expected = evaluationOutcome(original, Map.of());
          int expectedCalls = calls.get();
          calls.set(0);
          assertEquals(expected, evaluationOutcome(lowered, Map.of()));
          assertEquals(expectedCalls, calls.get());
        }
      } finally {
        context.leave();
      }
    }
  }

  @Test
  public void arithmeticAgainstIndependentIntegerOracle() {
    var random = new Random(0xCE1);
    for (String op : List.of("+", "-", "*", "/", "%")) {
      var p =
          Cel.newBuilder()
              .variable("a", CelType.INT)
              .variable("b", CelType.INT)
              .build()
              .compile("a " + op + " b");
      for (int i = 0; i < 250; i++) {
        long a = random.nextLong(), b = random.nextLong();
        var x = BigInteger.valueOf(a);
        var y = BigInteger.valueOf(b);
        BigInteger expected =
            switch (op) {
              case "+" -> x.add(y);
              case "-" -> x.subtract(y);
              case "*" -> x.multiply(y);
              case "/" -> x.divide(y);
              default -> x.remainder(y);
            };
        Map<String, Object> operands = Map.of("a", a, "b", b);
        if (expected.bitLength() > 63) assertThrows(CelException.class, () -> p.evaluate(operands));
        else assertEquals(expected.longValueExact(), p.evaluate(operands));
      }
    }
  }

  @Test
  public void budgetsArePerEvaluationAndNotSuppressible() {
    var p =
        Cel.newBuilder()
            .evaluationBudget(25)
            .variable("xs", CelType.list(CelType.INT))
            .build()
            .compile("xs.all(x, x > 0)");
    assertTrue(p.test(Map.of("xs", List.of(1, 2))));
    assertEquals(
        CelException.Code.RESOURCE_EXHAUSTED,
        assertThrows(CelException.class, () -> p.evaluate(Map.of("xs", Collections.nCopies(50, 1))))
            .code());
    assertTrue(p.test(Map.of("xs", List.of(3))));
    var q = Cel.newBuilder().evaluationBudget(5).build().compile("[1,2,3].all(x, x > 0) || true");
    assertEquals(
        CelException.Code.RESOURCE_EXHAUSTED, assertThrows(CelException.class, q::evaluate).code());
    var cycle = new ArrayList<Object>();
    cycle.add(cycle);
    assertEquals(
        CelException.Code.RESOURCE_EXHAUSTED,
        assertThrows(CelException.class, () -> Cel.compile("x").evaluate(Map.of("x", cycle)))
            .code());
  }

  @Test
  public void stringPredicatesPreserveUnknownsErrorsAndBudgets() {
    for (String name : List.of("contains", "startsWith", "endsWith")) {
      var environment =
          Cel.newBuilder().variable("x", CelType.DYN).variable("y", CelType.DYN).build();
      String expression = "x." + name + "(y)";
      Program program = environment.compile(expression);
      assertTrue(program.test(Map.of("x", "λ🙂", "y", "")));
      assertFalse(program.test(Map.of("x", "λ🙂", "y", "missing")));
      assertEquals(
          new Unknown(Set.of("x", "y")),
          program.evaluate(Map.of("x", Unknown.of("x"), "y", Unknown.of("y"))));
      assertEquals(
          Unknown.of("x"),
          environment.compile("x." + name + "(dyn(1 / 0))").evaluate(Map.of("x", Unknown.of("x"))));
      assertEquals(
          Unknown.of("y"),
          environment.compile("dyn(1 / 0)." + name + "(y)").evaluate(Map.of("y", Unknown.of("y"))));
      assertEquals(
          CelException.Code.NO_OVERLOAD,
          assertThrows(CelException.class, () -> program.evaluate(Map.of("x", 1L, "y", 2L)))
              .code());
      var custom =
          Cel.newBuilder()
              .container("custom")
              .function(
                  "custom." + name,
                  List.of(CelType.INT, CelType.INT),
                  CelType.INT,
                  args -> (Long) args.get(0) + (Long) args.get(1))
              .build();
      assertEquals(3L, custom.compile(name + "(1,2)").evaluate());
      assertEquals(3L, custom.compile("custom." + name + "(1,2)").evaluate());
      var limited =
          Cel.newBuilder().inferVariables(true).evaluationBudget(2).build().compile(expression);
      assertEquals(
          CelException.Code.RESOURCE_EXHAUSTED,
          assertThrows(
                  CelException.class,
                  () -> limited.evaluate(Map.of("x", Unknown.of("x"), "y", Unknown.of("y"))))
              .code());
    }
  }

  @Test
  public void errorAndUnknownTruthTables() {
    assertEquals(Unknown.of("x"), Cel.compile("(1/0) + x").evaluate(Map.of("x", Unknown.of("x"))));
    for (int budget : new int[] {1, 2}) {
      var limited =
          Cel.newBuilder().inferVariables(true).evaluationBudget(budget).build().compile("x + y");
      assertEquals(
          CelException.Code.RESOURCE_EXHAUSTED,
          assertThrows(
                  CelException.class,
                  () -> limited.evaluate(Map.of("x", Unknown.of("x"), "y", Unknown.of("y"))))
              .code());
    }

    assertFalse(Cel.compile("(1/0 == 0) && false").test());
    assertTrue(Cel.compile("(1/0 == 0) || true").test());
    assertEquals(2L, Cel.compile("false ? 1/0 : 2").evaluate());
    assertEquals(Unknown.of("x"), Cel.compile("x + (1/0)").evaluate(Map.of("x", Unknown.of("x"))));
    assertEquals(
        new Unknown(Set.of("x", "y")),
        Cel.compile("x + y").evaluate(Map.of("x", Unknown.of("x"), "y", Unknown.of("y"))));
    // INDEX follows the same unknown/error discipline as scalarBinary, call, and logical:
    // evaluate all operands, merge unknowns, and let unknowns beat deferred errors.
    assertEquals(
        new Unknown(Set.of("x", "y")),
        Cel.compile("x[y]").evaluate(Map.of("x", Unknown.of("x"), "y", Unknown.of("y"))));
    assertEquals(Unknown.of("x"), Cel.compile("x[1/0]").evaluate(Map.of("x", Unknown.of("x"))));
    assertEquals(
        Unknown.of("y"), Cel.compile("dyn(1/0)[y]").evaluate(Map.of("y", Unknown.of("y"))));
    // Errors still propagate when no operand is unknown.
    assertEquals(
        CelException.Code.DIVIDE_BY_ZERO,
        assertThrows(CelException.class, () -> Cel.compile("[1, 2][1/0]").evaluate()).code());
    for (String expr :
        List.of(
            "x",
            "x.foo",
            "x[0]",
            "[1][x]",
            "[x]",
            "{x: 1}",
            "{'a': x}",
            "x ? 1 : 2",
            "x.all(v, true)",
            "[1].all(v, x)",
            "has(x.f)",
            "x && true",
            "false || x")) {
      assertEquals(expr, Unknown.of("x"), Cel.compile(expr).evaluate(Map.of("x", Unknown.of("x"))));
    }
    assertFalse(Cel.compile("x && false").test(Map.of("x", Unknown.of("x"))));
    assertTrue(Cel.compile("x || true").test(Map.of("x", Unknown.of("x"))));
    assertTrue(Cel.compile("[0,1].exists(x, 1/x == 1)").test());
    assertFalse(Cel.compile("[0,1].all(x, 1/x == 0)").test());
    for (String expr :
        List.of(
            "1/0",
            "1%0",
            "1u/0u",
            "1u%0u",
            "[0].all(x, 1/x == 1)",
            "[0].exists(x, 1/x == 1)",
            "[0].exists_one(x, 1/x == 1)",
            "[0].map(x, 1/x)"))
      assertThrows(expr, CelException.class, () -> Cel.compile(expr).evaluate());
  }

  @Test
  public void explicitObjectAdapterAndFunctionBindings() {
    record Item(long id, boolean present) {}
    ObjectType adapter =
        new ObjectType() {
          @Override
          public String name() {
            return "app.Item";
          }

          @Override
          public Map<String, CelType> fields() {
            return Map.of("id", CelType.INT);
          }

          @Override
          public Object construct(Map<String, Object> fields) {
            return new Item((long) fields.getOrDefault("id", 0L), fields.containsKey("id"));
          }

          @Override
          public Object get(Object value, String field) {
            return ((Item) value).id;
          }

          @Override
          public boolean has(Object value, String field) {
            return ((Item) value).present;
          }

          @Override
          public boolean accepts(Object value) {
            return value instanceof Item;
          }
        };
    var env =
        Cel.newBuilder()
            .objectType(adapter)
            .container("app")
            .variable("item", CelType.of("app.Item"))
            .function(
                "app.twice", List.of(CelType.INT), CelType.INT, args -> (long) args.get(0) * 2)
            .function("app.none", List.of(), CelType.BOOL, args -> true)
            .function(
                "app.sum",
                List.of(CelType.INT, CelType.INT, CelType.INT),
                CelType.INT,
                args -> (long) args.get(0) + (long) args.get(1) + (long) args.get(2))
            .function(
                "app.plus",
                List.of(CelType.INT, CelType.INT),
                CelType.INT,
                args -> (long) args.get(0) + (long) args.get(1))
            .build();
    assertTrue(
        env.compile("has(item.id) && twice(item.id) == 8").test(Map.of("item", new Item(4, true))));
    assertFalse(env.compile("has(Item{}.id)").test());
    assertEquals(6L, env.compile("app.sum(1, 2, 3)").evaluate());
    assertEquals(3L, env.compile("app.plus(1, 2)").evaluate());
    assertTrue(env.compile("none()").test());
    assertEquals(CelType.of("app.Item"), env.compile("type(Item{})").evaluate());
    assertEquals(9L, env.compile("Item{id: 9}.id").evaluate());
    assertThrows(CelException.class, () -> env.compile("Item{missing: 1}"));
    assertThrows(CelException.class, () -> env.compile("Item{id: 'x'}"));
    var missingField = env.parse("item.missing");
    Map<String, Object> absentItem = Map.of("item", new Item(1, false));
    assertThrows(CelException.class, () -> missingField.evaluate(absentItem));
    assertThrows(CelException.class, () -> env.compile("twice('a')"));
    var emptyWire = new Bytes(new byte[0]);
    assertThrows(CelException.class, () -> adapter.decode(emptyWire));
    assertTrue(adapter.equal(new Item(1, true), new Item(1, true)));
  }

  @Test
  public void conversionAndTimeBoundaries() {
    assertTrue(Cel.compile("x", Set.of("x")).test(Map.of("x", true)));
    assertEquals("42", Cel.compile("string(42.0)").evaluate());
    assertEquals(Double.POSITIVE_INFINITY, Cel.compile("double('Infinity')").evaluate());
    assertEquals(Double.POSITIVE_INFINITY, Cel.compile("double('+Infinity')").evaluate());
    assertEquals(Double.NEGATIVE_INFINITY, Cel.compile("double('-Infinity')").evaluate());
    assertTrue(Cel.compile("double('Infinity') > 1 && double('-Infinity') < 1").test());
    assertTrue(Cel.compile("double('Infinity') >= double('Infinity')").test());
    assertEquals(Duration.ofMinutes(90), Cel.compile("duration('1h30m')").evaluate());
    assertEquals(Duration.ofNanos(1_001_000), Cel.compile("duration('1ms1us')").evaluate());
    assertEquals(Duration.ofNanos(2_000), Cel.compile("duration('1µs1μs')").evaluate());
    var unknownGetter = Cel.newBuilder().build().parse("timestamp(0).getUnknown()");
    assertThrows(CelException.class, () -> unknownGetter.evaluate());
    var ambiguousValue = Cel.compile("google.protobuf.Value{bool_value:true, string_value:'x'}");
    assertThrows(CelException.class, () -> ambiguousValue.evaluate());
    var unboundAbsolute = Cel.newBuilder().variable("x", CelType.INT).build().compile(".x");
    assertThrows(CelException.class, () -> unboundAbsolute.evaluate());
    assertEquals(CelType.DYN, Cel.compile("type(x)").evaluate(Map.of("x", new Object())));
  }

  @Test
  public void valueObjectsAreImmutableAndPrecise() {
    byte[] data = {1, 2};
    Bytes b = new Bytes(data);
    data[0] = 4;
    b.toByteArray()[0] = 9;
    assertEquals(new Bytes(new byte[] {1, 2}), b);
    assertEquals(b.hashCode(), new Bytes(new byte[] {1, 2}).hashCode());
    assertFalse(b.equals("x"));
    assertEquals(2, b.size());
    assertTrue(b.compareTo(new Bytes(new byte[] {(byte) 255})) < 0);
    assertEquals(
        new BigInteger("18446744073709551615"), UInt.parse("18446744073709551615").toBigInteger());
    assertTrue(new UInt(-1).compareTo(new UInt(1)) > 0);
    assertEquals("map[string, int]", CelType.map(CelType.STRING, CelType.INT).toString());
    assertEquals("int", CelType.INT.toString());
    assertTrue(CelType.INT.isNumeric());
    assertFalse(CelType.STRING.isNumeric());
    assertEquals(OptionalValue.none(), Cel.compile("optional.none()").evaluate());
    assertEquals(OptionalValue.of(1L), Cel.compile("optional.of(1)").evaluate());
    assertEquals(OptionalValue.none(), Cel.compile("optional.ofNonZeroValue(0)").evaluate());
    assertEquals(OptionalValue.of(1L), Cel.compile("optional.ofNonZeroValue(1)").evaluate());
  }

  @org.junit.Test
  public void preparedExpressionsInstantiateIndependentPrograms() {
    var env = Cel.newBuilder().variable("x", CelType.INT).build();
    var prepared = env.prepare("[x, x + 1].map(v, v * 2)[1]");
    var first = prepared.instantiate();
    var second = prepared.instantiate();
    assertEquals(8L, first.evaluate(Map.of("x", 3L)));
    assertEquals(22L, second.evaluate(Map.of("x", 10L)));
    assertEquals(4L, first.evaluate(Map.of("x", 1L)));
    assertEquals(-2L, prepared.instantiate().evaluate(Map.of("x", -2L)));
    assertEquals(CelType.INT, first.resultType());
    assertEquals(Set.of("x"), first.variables());
    assertThrows(CelException.class, () -> env.prepare("x + true"));
  }

  @Test
  public void unknownsMergeAcrossGenericCallsAndOptionalEntries() {
    var x = Unknown.of("x");
    var y = Unknown.of("y");
    var both = new Unknown(Set.of("x", "y"));
    for (String source :
        List.of(
            "'%s%s'.format([x,y])",
            "[x,y]", "{x:1,y:2}", "{'a':x,'b':y}", "[1,2].all(i, i == 1 ? x : y)"))
      assertEquals(source, both, Cel.compile(source).evaluate(Map.of("x", x, "y", y)));
    for (String source :
        List.of(
            "optional.none().or(x)",
            "[?x]",
            "{?'a':x}",
            "google.protobuf.Int64Value{?value:x}",
            "google.protobuf.Int64Value{value:x}"))
      assertEquals(source, x, Cel.compile(source).evaluate(Map.of("x", x)));
    for (String source : List.of("1 != 2", "1 != 1", "1 == 1", "1 == 2"))
      assertEquals(source.contains("!=") != source.endsWith("1"), Cel.compile(source).evaluate());
    var divide = Cel.compile("x / y");
    Map<String, Object> overflowingOperands = Map.of("x", Long.MIN_VALUE, "y", -1L);
    assertEquals(
        CelException.Code.OVERFLOW,
        assertThrows(CelException.class, () -> divide.evaluate(overflowingOperands)).code());
    assertEquals(
        1L, Cel.compile("x / y").evaluate(Map.of("x", Long.MIN_VALUE, "y", Long.MIN_VALUE)));
    var nonBooleanFilter = Cel.compile("[1].filter(i, dyn(1))");
    assertThrows(CelException.class, () -> nonBooleanFilter.evaluate());
    var doubleKey = Cel.compile("[1].transformMapEntry(i,v,{dyn(1.0):v})");
    assertThrows(CelException.class, () -> doubleKey.evaluate());
    assertEquals(
        OptionalValue.of(1L), Cel.compile("optional.none().or(optional.of(1))").evaluate());
  }

  @Test
  public void unknownsInMultiArgumentCallsAndFilteredMappers() {
    var x = Unknown.of("x");
    var y = Unknown.of("y");
    var both = new Unknown(Set.of("x", "y"));
    for (String source :
        List.of("x.matches(y)", "x && y", "x || y", "[1,2].map(i,true,i == 1 ? x : y)"))
      assertEquals(source, both, Cel.compile(source).evaluate(Map.of("x", x, "y", y)));
    var nonBooleanMapFilter = Cel.compile("[1].map(i,dyn(1),i)");
    assertThrows(CelException.class, () -> nonBooleanMapFilter.evaluate());
    assertEquals(List.of(1L), Cel.compile("[1].map(int,int)").evaluate());
    assertEquals(1L, Cel.compile("size([1].transformList(i,v,v))").evaluate());
    assertEquals(0L, Cel.compile("size([1].filter(i,false))").evaluate());
    assertEquals(2L, Cel.compile("size([1,2].sortBy(i,-i))").evaluate());
    var unchecked = Cel.newBuilder().build();
    var noArgumentSize = unchecked.parse("size()");
    assertThrows(CelException.class, () -> noArgumentSize.evaluate());
    var noArgumentOr = unchecked.parse("optional.none().or()");
    assertThrows(CelException.class, () -> noArgumentOr.evaluate());
  }

  @Test
  public void nestedUnknownsPropagateThroughEqualityMembershipAndSets() {
    var a = Unknown.of("a");
    var b = Unknown.of("b");
    var both = new Unknown(Set.of("a", "b"));
    // An Unknown nested inside a host-supplied list/map/optional must propagate through strict
    // operators instead of collapsing to a definite boolean via record equals. See
    // Values.equalDeep.
    var nested = List.of(a);
    assertEquals(a, Cel.compile("v == [1]").evaluate(Map.of("v", nested)));
    assertEquals(a, Cel.compile("v != [1]").evaluate(Map.of("v", nested)));
    assertEquals(a, Cel.compile("[1] == v").evaluate(Map.of("v", nested)));
    assertEquals(both, Cel.compile("v == w").evaluate(Map.of("v", nested, "w", List.of(b))));
    assertEquals(a, Cel.compile("v == w").evaluate(Map.of("v", nested, "w", List.of(a))));
    // Membership: a definite hit short-circuits; otherwise an unknown element is indeterminate.
    assertEquals(a, Cel.compile("3 in v").evaluate(Map.of("v", List.of(2L, a))));
    assertTrue(Cel.compile("2 in v").test(Map.of("v", List.of(2L, a))));
    // Nested unknowns inside map values surface just like list elements.
    assertEquals(a, Cel.compile("v == {'k': 1}").evaluate(Map.of("v", Map.of("k", a))));
    // Unknowns nest arbitrarily deep.
    assertEquals(a, Cel.compile("v == [[1]]").evaluate(Map.of("v", List.of(nested))));
    // Optional values participate in the same propagation.
    assertEquals(
        a, Cel.compile("optional.of(v) == optional.of([1])").evaluate(Map.of("v", nested)));
    // Top-level operands are still merged before reaching equality (regression guard).
    assertEquals(both, Cel.compile("x == y").evaluate(Map.of("x", a, "y", b)));
    assertEquals(a, Cel.compile("x == 1").evaluate(Map.of("x", a)));
    // Definite equality is unaffected by the change.
    assertTrue(Cel.compile("[1, 2] == [1, 2]").test());
    assertFalse(Cel.compile("[1, 2] == [1, 3]").test());
    // The sets extension dispatches through equality; sentinels must not collapse to false.
    assertEquals(a, Cel.compile("sets.contains(v, [1])").evaluate(Map.of("v", nested)));
    assertTrue(Cel.compile("sets.contains(v, [1])").test(Map.of("v", List.of(a, 1L))));
    assertEquals(a, Cel.compile("sets.intersects(v, [1])").evaluate(Map.of("v", nested)));
    assertEquals(a, Cel.compile("sets.equivalent(v, [1])").evaluate(Map.of("v", nested)));
    // A definite element mismatch short-circuits to false even when a later element is unknown.
    assertFalse(Cel.compile("[1] == [2]").test());
    assertFalse(Cel.compile("[1, 2] == [1, 3]").test());
    assertFalse(Cel.compile("v == [2]").test(Map.of("v", List.of(1L, a))));
    // Multiple unknown elements merge across positions; size mismatch is still a definite false.
    assertEquals(both, Cel.compile("v == [1, 2]").evaluate(Map.of("v", List.of(a, b))));
    assertFalse(Cel.compile("v == [1, 2, 3]").test(Map.of("v", List.of(a, b))));
    // Map values with a definite mismatch short-circuit; nested unknowns still surface.
    assertFalse(Cel.compile("{'k': 1} == {'k': 2}").test());
    assertEquals(
        both, Cel.compile("v == w").evaluate(Map.of("v", Map.of("k", a), "w", Map.of("k", b))));
    assertFalse(Cel.compile("v == {'k': 1, 'z': 2}").test(Map.of("v", Map.of("k", a))));
    // Optional present/absent mismatch short-circuits to false (independent of unknown).
    assertFalse(Cel.compile("optional.of(1) == optional.none()").test());
    assertEquals(
        a, Cel.compile("optional.of(v) == optional.of([1])").evaluate(Map.of("v", nested)));
    // `in` over a map tests key membership (boolean), unaffected by nested unknown values.
    assertTrue(Cel.compile("'k' in v").test(Map.of("v", Map.of("k", a))));
    assertFalse(Cel.compile("'z' in v").test(Map.of("v", Map.of("k", a))));
    // A definite map value mismatch short-circuits to false through equalDeep.
    assertFalse(Cel.compile("v == {'k': 1, 'z': 2}").test(Map.of("v", Map.of("k", 1L, "z", 3L))));
    // A list compared against a scalar is definitely unequal.
    assertFalse(Cel.compile("v == 1").test(Map.of("v", nested)));
    var twoUnknownMap = Map.of("k1", a, "k2", b);
    assertEquals(both, Cel.compile("3 in v").evaluate(Map.of("v", List.of(a, b))));
    assertEquals(
        both, Cel.compile("v == w").evaluate(Map.of("v", twoUnknownMap, "w", twoUnknownMap)));
    assertEquals(
        both, Cel.compile("sets.contains(v, [3, 4])").evaluate(Map.of("v", List.of(a, b))));
    assertEquals(
        both, Cel.compile("sets.intersects(v, [3, 4])").evaluate(Map.of("v", List.of(a, b))));
    assertEquals(a, Cel.compile("sets.equivalent([1], v)").evaluate(Map.of("v", List.of(1L, a))));
  }

  @Test
  public void distinctPropagatesNestedUnknowns() {
    var a = Unknown.of("a");
    var b = Unknown.of("b");
    var both = new Unknown(Set.of("a", "b"));
    // Identical Unknown sentinels must not collapse via record equals: the pairwise comparison
    // is indeterminate, so distinct() surfaces a merged Unknown instead of a definite list.
    assertEquals(a, Cel.compile("myList.distinct()").evaluate(Map.of("myList", List.of(a, a, 1L))));
    // Distinct sentinels merge across the pairwise comparisons that touched each.
    assertEquals(
        both, Cel.compile("myList.distinct()").evaluate(Map.of("myList", List.of(a, b, 1L))));
    // The sentinel may nest inside a host-supplied list element (arbitrary depth).
    assertEquals(
        a,
        Cel.compile("myList.distinct()")
            .evaluate(Map.of("myList", List.of(List.of(a), List.of(a), 1L))));
    // Consistent with == / in / sets.*: a list compared against its own distinct() is
    // indeterminate, not a definite false from a size mismatch (the original bug).
    assertEquals(a, Cel.compile("myList == myList").evaluate(Map.of("myList", List.of(a, a, 1L))));
    assertEquals(
        a,
        Cel.compile("myList.distinct() == myList").evaluate(Map.of("myList", List.of(a, a, 1L))));
    // A definite duplicate alongside an unknown still propagates the sentinel.
    assertEquals(
        a, Cel.compile("myList.distinct()").evaluate(Map.of("myList", List.of(1L, a, 1L))));
    // distinct() agrees with sets.equivalent over the same nested-unknown list.
    assertEquals(
        a,
        Cel.compile("sets.equivalent(myList.distinct(), myList)")
            .evaluate(Map.of("myList", List.of(a, a, 1L))));
    // Definite deduplication is unaffected when no sentinel is present.
    assertEquals(
        List.of(1L, 2L),
        Cel.compile("myList.distinct()").evaluate(Map.of("myList", List.of(1L, 1L, 2L))));
    assertTrue(
        Cel.compile("myList.distinct() == [1, 2]").test(Map.of("myList", List.of(1L, 1L, 2L))));
    assertFalse(
        Cel.compile("myList.distinct() == [1]").test(Map.of("myList", List.of(1L, 1L, 2L))));
    // A single sentinel element has no duplicate to compare, so the list is returned as-is;
    // downstream equality still propagates the nested sentinel through equalDeep.
    assertEquals(
        List.of(a), Cel.compile("myList.distinct()").evaluate(Map.of("myList", List.of(a))));
    assertEquals(
        a, Cel.compile("myList.distinct() == myList").evaluate(Map.of("myList", List.of(a))));
    // PartialResult contract: the merged Unknown surfaces the unresolved attribute, so the
    // retry-with-resolved-unknowns loop is driven (not a silent definite value).
    var activation = PartialActivation.of(Map.of("myList", List.of(a, a, 1L)));
    var partial = Cel.compile("myList.distinct()").partialEvaluate(activation);
    assertNull(partial.error());
    assertEquals(a, partial.value());
    assertFalse(partial.isComplete());
    assertEquals(Set.of("a"), partial.unknownAttributes());
  }

  @Test
  public void unknownMapKeysPropagateThroughEqualityMembershipAndSets() {
    var a = Unknown.of("a");
    var b = Unknown.of("b");
    var both = new Unknown(Set.of("a", "b"));
    // An Unknown sentinel in a host map's KEY position must surface as indeterminate through
    // every operator routed through Values.equalDeep, and through `in` over a map, instead of
    // collapsing to a definite boolean via record equals/hashCode. See Values.equalDeep.
    var oneUnknownKey = Map.of(a, 1L);
    // v == w with identical sentinel keys (values equal): indeterminate, not definite true.
    assertEquals(a, Cel.compile("v == w").evaluate(Map.of("v", oneUnknownKey, "w", oneUnknownKey)));
    // Operand order is irrelevant: equalDeep is symmetric for map keys.
    assertEquals(a, Cel.compile("w == v").evaluate(Map.of("v", oneUnknownKey, "w", oneUnknownKey)));
    // Distinct sentinel keys merge across both maps.
    assertEquals(
        both, Cel.compile("v == w").evaluate(Map.of("v", Map.of(a, 1L), "w", Map.of(b, 1L))));
    // Each map snapshots the union of its unknown key attributes.
    assertEquals(
        both,
        Cel.compile("v == w")
            .evaluate(Map.of("v", Map.of(a, 1L, b, 2L), "w", Map.of(a, 1L, b, 2L))));
    // Sentinel key vs literal key: indeterminate in both operand orders.
    assertEquals(a, Cel.compile("v == {'k': 1}").evaluate(Map.of("v", oneUnknownKey)));
    assertEquals(a, Cel.compile("{'k': 1} == v").evaluate(Map.of("v", oneUnknownKey)));
    // != is the boolean negation path; an indeterminate == stays indeterminate under !=.
    assertEquals(a, Cel.compile("v != {'k': 1}").evaluate(Map.of("v", oneUnknownKey)));
    // `in` over a map: a sentinel key makes membership indeterminate on a miss.
    assertEquals(a, Cel.compile("'k' in v").evaluate(Map.of("v", oneUnknownKey)));
    assertEquals(a, Cel.compile("x in v").evaluate(Map.of("v", oneUnknownKey, "x", "k")));
    // A definite hit on a literal key present alongside a sentinel key is still true.
    var mixedKeys = Map.of(a, 1L, "k", 2L);
    assertTrue(Cel.compile("'k' in v").test(Map.of("v", mixedKeys)));
    assertEquals(a, Cel.compile("'z' in v").evaluate(Map.of("v", mixedKeys)));
    // A map carrying multiple sentinel keys merges every sentinel into `in`'s indeterminate result.
    assertEquals(both, Cel.compile("'k' in v").evaluate(Map.of("v", Map.of(a, 1L, b, 2L))));
    // sets.* dispatch equality through equalDeep; sentinel-keyed maps are list elements here.
    var nestedMapList = List.of(oneUnknownKey);
    assertEquals(
        a, Cel.compile("sets.contains(v, [{'k': 1}])").evaluate(Map.of("v", nestedMapList)));
    assertEquals(
        a, Cel.compile("sets.equivalent(v, [{'k': 1}])").evaluate(Map.of("v", nestedMapList)));
    assertEquals(
        a, Cel.compile("sets.intersects(v, [{'k': 1}])").evaluate(Map.of("v", nestedMapList)));
    // distinct() over a list whose elements are maps with sentinel keys is indeterminate.
    assertEquals(
        a,
        Cel.compile("v.distinct()").evaluate(Map.of("v", List.of(Map.of("k", 1L), oneUnknownKey))));
    // A definite value mismatch on a paired literal key still short-circuits to false even
    // when another key position carries a sentinel (the unknown key is merged, not compared).
    assertFalse(
        Cel.compile("v == w")
            .test(Map.of("v", Map.of(a, 1L, "k", 2L), "w", Map.of("k", 3L, "q", 4L))));
    // Size mismatch is still a definite false, independent of any sentinel key.
    assertFalse(Cel.compile("v == {'k': 1, 'z': 2}").test(Map.of("v", oneUnknownKey)));
    // A sentinel key surfaces even when the value is also a sentinel; an unknown key cannot be
    // paired with a counterpart, so its value surfaces on retry once the key resolves.
    assertEquals(a, Cel.compile("v == {'k': 2}").evaluate(Map.of("v", Map.of(a, b))));
    // Unknowns nest beyond the map level: a sentinel-keyed map inside a list still surfaces.
    assertEquals(a, Cel.compile("v == [{'k': 1}]").evaluate(Map.of("v", nestedMapList)));
    // Definite map equality is unaffected when no sentinel is present.
    assertTrue(Cel.compile("{'k': 1} == {'k': 1}").test());
    assertFalse(Cel.compile("{'k': 1} == {'k': 2}").test());
    assertFalse(Cel.compile("{'k': 1} == {'q': 1}").test());
    // PartialResult contract: the merged Unknown surfaces the unresolved attribute so the
    // resolve-and-retry loop is driven (not a silent definite value). Mirrors the distinct()
    // contract test above; same result-derived mechanism for sentinel keys.
    var equalityPartial =
        Cel.compile("v == {'k': 1}")
            .partialEvaluate(PartialActivation.of(Map.of("v", oneUnknownKey)));
    assertNull(equalityPartial.error());
    assertEquals(a, equalityPartial.value());
    assertFalse(equalityPartial.isComplete());
    assertEquals(Set.of("a"), equalityPartial.unknownAttributes());
    var inPartial =
        Cel.compile("'k' in v").partialEvaluate(PartialActivation.of(Map.of("v", oneUnknownKey)));
    assertNull(inPartial.error());
    assertEquals(a, inPartial.value());
    assertFalse(inPartial.isComplete());
    assertEquals(Set.of("a"), inPartial.unknownAttributes());
  }

  @Test
  public void knownMapKeyMismatchRemainsDefiniteBesideUnknowns() {
    var equality = Cel.compile("x == y");
    var unknown = Unknown.of("value");
    var left = new LinkedHashMap<String, Object>();
    left.put("paired", unknown);
    left.put("onlyLeft", 1L);
    var right = Map.of("paired", 2L, "onlyRight", 1L);
    assertFalse(equality.test(Map.of("x", left, "y", right)));
    assertFalse(equality.test(Map.of("y", left, "x", right)));
    var unknownKey = Map.of(Unknown.of("key"), 2L, "onlyRight", 1L);
    assertFalse(equality.test(Map.of("x", left, "y", unknownKey)));
    assertFalse(equality.test(Map.of("y", left, "x", unknownKey)));
    assertFalse(Cel.compile("'missing' in x").test(Map.of("x", left)));

    var unresolvedKey = Unknown.of("key");
    var complete = Map.of("shared", 1L, "other", 2L);
    var partial = Map.of("shared", 1L, unresolvedKey, 2L);
    assertEquals(unresolvedKey, equality.evaluate(Map.of("x", complete, "y", partial)));
    assertEquals(unresolvedKey, equality.evaluate(Map.of("x", partial, "y", complete)));
  }

  @Test
  public void extensionCallsInsideLocalsAndInvalidUncheckedDispatch() {
    assertEquals(List.of(1L), Cel.compile("[-1].map(x, math.abs(x))").evaluate());
    // Compilation rejects the undeclared function before evaluation.
    assertThrows(CelException.class, () -> Cel.compile("optional.missing()"));
    var uncheckedContains = Cel.newBuilder().build().parse("contains('x')");
    assertThrows(CelException.class, () -> uncheckedContains.evaluate());
  }

  @Test
  public void invalidRegularExpressionsAreInvalidArguments() {
    var env = Cel.newBuilder().variable("s", CelType.STRING).build();
    for (String source : List.of("s.matches('(')", "'abc'.matches(s)"))
      assertEquals(
          source,
          CelException.Code.INVALID_ARGUMENT,
          assertThrows(CelException.class, () -> env.compile(source).evaluate(Map.of("s", "(")))
              .code());
  }

  @Test
  public void evaluationErrorsStayOutsideCompilerSlowPathHierarchies() {
    // The Truffle partial evaluator compiles a handler for any of these types as a deoptimization
    // that recurs on every throw, so an error that is a CEL value must not belong to them (#29).
    for (Class<?> slowPath :
        List.of(
            IllegalArgumentException.class,
            IllegalStateException.class,
            ArithmeticException.class,
            IndexOutOfBoundsException.class,
            ClassCastException.class))
      assertFalse(slowPath.getName(), slowPath.isAssignableFrom(CelException.class));
    assertTrue(RuntimeException.class.isAssignableFrom(CelException.class));
  }

  @Test
  public void explicitOverflowChecksMatchExactArithmetic() {
    long[] samples = {
      Long.MIN_VALUE,
      Long.MIN_VALUE + 1,
      -3037000500L,
      -3037000499L,
      -2,
      -1,
      0,
      1,
      2,
      3037000499L,
      3037000500L,
      Long.MAX_VALUE - 1,
      Long.MAX_VALUE
    };
    for (long x : samples) {
      assertArithmetic(x + " neg", () -> Math.negateExact(x), () -> Functions.negate(x));
      for (long y : samples) {
        assertArithmetic(x + " + " + y, () -> Math.addExact(x, y), () -> Functions.add(x, y));
        assertArithmetic(
            x + " - " + y, () -> Math.subtractExact(x, y), () -> Functions.subtract(x, y));
        assertArithmetic(
            x + " * " + y, () -> Math.multiplyExact(x, y), () -> Functions.multiply(x, y));
        assertArithmetic(x + " / " + y, () -> Math.divideExact(x, y), () -> Functions.divide(x, y));
        assertArithmetic(x + " % " + y, () -> x % y, () -> Functions.remainder(x, y));
      }
    }
    assertEquals(
        CelException.Code.DIVIDE_BY_ZERO,
        assertThrows(CelException.class, () -> Functions.divide(1, 0)).code());
    assertEquals(
        CelException.Code.DIVIDE_BY_ZERO,
        assertThrows(CelException.class, () -> Functions.remainder(1, 0)).code());
  }

  private static void assertArithmetic(
      String operation,
      java.util.function.LongSupplier exact,
      java.util.function.LongSupplier checked) {
    long reference;
    try {
      reference = exact.getAsLong();
    } catch (ArithmeticException e) {
      CelException error = assertThrows(operation, CelException.class, checked::getAsLong);
      assertEquals(
          operation,
          operation.endsWith(" 0") ? CelException.Code.DIVIDE_BY_ZERO : CelException.Code.OVERFLOW,
          error.code());
      return;
    }
    assertEquals(operation, reference, checked.getAsLong());
  }

  @Test
  public void uncheckedHostDispatchMatchesDeclaredOverloads() {
    var env =
        Cel.newBuilder()
            .function("same", List.of(CelType.INT), CelType.INT, args -> args.get(0))
            .build();
    assertEquals(1L, env.parse("same(1)").evaluate());
    for (String source : List.of("same('a')", "same(1, 2)", "same(dyn(1u))", "same()"))
      assertEquals(
          source,
          CelException.Code.NO_OVERLOAD,
          assertThrows(CelException.class, () -> env.parse(source).evaluate()).code());
  }
}
