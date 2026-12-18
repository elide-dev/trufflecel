package dev.trufflecel;

import static java.util.Objects.requireNonNull;
import static org.junit.Assert.*;

import java.util.*;
import java.util.concurrent.*;
import org.junit.Test;

public class PartialEvaluationTest {
  private static final AttributePattern SECRET = AttributePattern.of("data").qualify("secret");

  private static PartialActivation data() {
    return PartialActivation.of(Map.of("data", Map.of("known", 3L)), SECRET);
  }

  @Test
  public void fieldsCanBeResolvedWithoutHidingKnownSiblings() {
    assertEquals(3L, Cel.compile("data.known").partialEvaluate(data()).value());
    var program = Cel.compile("data.known + data.secret");
    var partial = program.partialEvaluate(data());
    assertEquals(Set.of("data.secret"), partial.unknownAttributes());
    assertFalse(partial.isComplete());
    assertTrue(partial.actualCost() > 0);
    var complete = partial.advanceEvaluation(Map.of(Attribute.of("data").qualify("secret"), 4L));
    assertTrue(complete.isComplete());
    assertEquals(7L, complete.value());
    assertEquals(Set.of(), complete.unknownAttributes());
    assertEquals(Set.of("data.secret"), partial.unknownAttributes());
    assertEquals(
        8L,
        program
            .advanceEvaluation(
                partial, Map.of(Attribute.of("data"), Map.of("known", 2L, "secret", 6L)))
            .value());
    var unrelated = Cel.compile("1");
    Map<Attribute, Object> noValues = Map.of();
    assertThrows(
        IllegalArgumentException.class, () -> unrelated.advanceEvaluation(partial, noValues));
    assertEquals(Unknown.of("data"), Cel.compile("data").partialEvaluate(data()).value());
    assertEquals(Unknown.of("data"), Cel.compile("size(data)").partialEvaluate(data()).value());
    assertEquals(3L, Cel.compile("dyn(data).known").partialEvaluate(data()).value());
  }

  @Test
  public void missingParentsPresenceAndOptionalAccessKeepTheirMeaning() {
    var activation = PartialActivation.of(Map.of(), SECRET);
    assertEquals(
        Unknown.of("data.secret"), Cel.compile("data.secret").partialEvaluate(activation).value());
    assertEquals(
        CelException.Code.UNDECLARED,
        requireNonNull(Cel.compile("data.known").partialEvaluate(activation).error()).code());
    assertEquals(
        CelException.Code.UNDECLARED,
        requireNonNull(Cel.compile("other").partialEvaluate(activation).error()).code());
    assertEquals(true, Cel.compile("has(data.known)").partialEvaluate(data()).value());
    assertEquals(false, Cel.compile("has(data.other)").partialEvaluate(data()).value());
    assertEquals(
        Unknown.of("data.secret"), Cel.compile("has(data.secret)").partialEvaluate(data()).value());
    var resolved = data().resolve(Map.of(Attribute.of("data").qualify("secret"), 4L));
    assertEquals(true, Cel.compile("has(data.secret)").partialEvaluate(resolved).value());
    assertEquals(
        OptionalValue.of(4L), Cel.compile("data.?secret").partialEvaluate(resolved).value());
    assertEquals(
        OptionalValue.of(4L), Cel.compile("data[?'secret']").partialEvaluate(resolved).value());
    var root = data().resolve(Map.of(Attribute.of("data"), Map.of()));
    assertEquals(false, Cel.compile("has(data.secret)").partialEvaluate(root).value());
    assertEquals(
        CelException.Code.NO_SUCH_KEY,
        requireNonNull(Cel.compile("data.secret").partialEvaluate(root).error()).code());
  }

  @Test
  public void wildcardPathsTypedKeysAndDynamicIndices() {
    var activation =
        PartialActivation.of(
            Map.of("rows", List.of(Map.of("name", "a"), Map.of("name", "b")), "idx", 1L),
            AttributePattern.of("rows").wildcard().qualify("secret"));
    assertEquals(
        List.of("a", "b"), Cel.compile("rows.map(r, r.name)").partialEvaluate(activation).value());
    assertEquals(
        Set.of("rows[0].secret", "rows[1].secret"),
        Cel.compile("rows.map(r, r.secret)").partialEvaluate(activation).unknownAttributes());
    assertEquals(
        Unknown.of("rows[1].secret"),
        Cel.compile("rows[idx].secret").partialEvaluate(activation).value());
    assertEquals(
        true,
        Cel.compile("rows.exists(r, r.secret == 1 || r.name == 'a')")
            .partialEvaluate(activation)
            .value());
    assertEquals(
        false,
        Cel.compile("rows.all(r, r.secret == 1 && r.name == 'a')")
            .partialEvaluate(activation)
            .value());
    assertEquals(
        new Unknown(Set.of("rows[0]", "rows[1]")),
        Cel.compile("rows.filter(r, true)").partialEvaluate(activation).value());
    var numeric =
        PartialActivation.of(
            Map.of("m", Map.of(1L, 3L), "k", 1L), AttributePattern.of("m").qualify(new UInt(1)));
    assertEquals(Unknown.of("m[1]"), Cel.compile("m[k]").partialEvaluate(numeric).value());
    assertEquals(
        4L,
        Cel.compile("m[1u]")
            .partialEvaluate(numeric.resolve(Map.of(Attribute.of("m").qualify(1), 4L)))
            .value());
    var bool = PartialActivation.of(Map.of("m", Map.of()), AttributePattern.of("m").qualify(true));
    assertEquals(Unknown.of("m[true]"), Cel.compile("m[true]").partialEvaluate(bool).value());
  }

  @Test
  public void aliasesAndCollectionBindersPreserveQualifiedPaths() {
    assertEquals(3L, Cel.compile("cel.bind(x, data, x.known)").partialEvaluate(data()).value());
    assertEquals(
        6L, Cel.compile("cel.bind(x, data, x.known + x.known)").partialEvaluate(data()).value());
    assertEquals(
        Unknown.of("data.secret"),
        Cel.compile("cel.bind(x, data, x.secret)").partialEvaluate(data()).value());
    var captured =
        Cel.compile("cel.bind(a, cel.bind(tmp, data, tmp), cel.bind(data, {}, a.secret))")
            .partialEvaluate(data());
    assertEquals(Unknown.of("data.secret"), captured.value());
    assertEquals(
        4L, captured.advanceEvaluation(Map.of(Attribute.of("data").qualify("secret"), 4L)).value());
    assertEquals(
        6L,
        Cel.compile("cel.block([data], cel.index(0).known + cel.index(0).known)")
            .partialEvaluate(data())
            .value());
    assertEquals(3L, Cel.compile("(true ? data : {}).known").partialEvaluate(data()).value());
    var maps =
        PartialActivation.of(
            Map.of("m", Map.of("a", Map.of("known", 3L))),
            AttributePattern.of("m").wildcard().qualify("secret"));
    assertEquals(
        List.of(3L), Cel.compile("m.transformList(k, v, v.known)").partialEvaluate(maps).value());
    assertEquals(
        Unknown.of("m.a.secret"),
        Cel.compile("m.transformList(k, v, v.secret)").partialEvaluate(maps).value());
    assertEquals(List.of("a"), Cel.compile("m.map(k, k)").partialEvaluate(maps).value());
  }

  @Test
  public void partialEvaluationPreservesUnknownErrorPriorityAndBounds() {
    assertEquals(true, Cel.compile("data.secret == 1 || true").partialEvaluate(data()).value());
    assertEquals(false, Cel.compile("data.secret == 1 && false").partialEvaluate(data()).value());
    assertEquals(
        Unknown.of("data.secret"),
        Cel.compile("1/0 == data.secret").partialEvaluate(data()).value());
    var error = Cel.compile("1/0").partialEvaluate(data());
    assertFalse(error.isComplete());
    assertEquals(Set.of(), error.unknownAttributes());
    assertThrows(CelException.class, error::value);
    assertEquals(
        CelException.Code.RESOURCE_EXHAUSTED,
        requireNonNull(
                Cel.compile("data.secret")
                    .partialEvaluate(data(), EvaluationOptions.newBuilder().budget(1).build())
                    .error())
            .code());
    assertEquals(
        CelException.Code.RESOURCE_EXHAUSTED,
        requireNonNull(
                Cel.compile("data.secret")
                    .partialEvaluate(
                        data(), EvaluationOptions.newBuilder().cancelled(() -> true).build())
                    .error())
            .code());
  }

  @Test
  public void activationAndResolutionSnapshotsAreIndependent()
      throws InterruptedException, ExecutionException {
    var bindings = new HashMap<String, Object>();
    bindings.put("data", new HashMap<>(Map.of("known", 3L)));
    var activation = PartialActivation.of(bindings, SECRET);
    bindings.clear();
    assertEquals(3L, Cel.compile("data.known").partialEvaluate(activation).value());
    var program = Cel.compile("data.secret");
    try (var executor = Executors.newFixedThreadPool(4)) {
      var work = new ArrayList<Callable<Object>>();
      for (long i = 0; i < 30; i++) {
        long n = i;
        work.add(() ->
            program
                .partialEvaluate(activation)
                .advanceEvaluation(Map.of(Attribute.of("data").qualify("secret"), n))
                .value());
      }
      var results = executor.invokeAll(work);
      for (int i = 0; i < results.size(); i++) assertEquals((long) i, results.get(i).get());
    }
    Map<Attribute, Object> undeclared = Map.of(Attribute.of("other"), 1L);
    assertThrows(IllegalArgumentException.class, () -> activation.resolve(undeclared));
    Map<Attribute, Object> unknownValue = Map.of(Attribute.of("data"), Unknown.of("x"));
    assertThrows(IllegalArgumentException.class, () -> activation.resolve(unknownValue));
    for (Object value :
        List.of(
            List.of(Unknown.of("nested")),
            Map.of("x", Unknown.of("nested")),
            OptionalValue.of(Unknown.of("nested")))) {
      Map<Attribute, Object> nestedUnknown = Map.of(Attribute.of("data"), value);
      assertThrows(IllegalArgumentException.class, () -> activation.resolve(nestedUnknown));
    }
    for (Object value : List.of(List.of(1L), OptionalValue.of(1L), OptionalValue.none()))
      assertEquals(
          value,
          program
              .partialEvaluate(activation)
              .advanceEvaluation(Map.of(Attribute.of("data").qualify("secret"), value))
              .value());
    assertEquals(List.of(SECRET), activation.unknownPatterns());
    var patterns = activation.unknownPatterns();
    assertThrows(UnsupportedOperationException.class, patterns::clear);
  }

  @Test
  public void repeatedAdvancesRefreshCallbacksAndCanResolveSeveralAttributes() {
    var calls = new java.util.concurrent.atomic.AtomicInteger();
    var env =
        Cel.newBuilder()
            .variable("x", CelType.INT)
            .variable("y", CelType.INT)
            .function("count", List.of(), CelType.INT, args -> (long) calls.incrementAndGet())
            .build();
    var activation =
        PartialActivation.of(Map.of(), AttributePattern.of("x"), AttributePattern.of("y"));
    var result = env.compile("count() + x + y").partialEvaluate(activation);
    assertEquals(Set.of("x", "y"), result.unknownAttributes());
    result = result.advanceEvaluation(Map.of(Attribute.of("x"), 10L));
    assertEquals(Set.of("y"), result.unknownAttributes());
    result = result.advanceEvaluation(Map.of(Attribute.of("y"), 20L));
    assertEquals(33L, result.value());
    assertEquals(3, calls.get());
    var parent =
        data()
            .resolve(
                Map.of(Attribute.of("data"), Map.of("known", 2L, "secret", Map.of("deep", 1L))));
    var child = parent.resolve(Map.of(Attribute.of("data").qualify("secret").qualify("deep"), 4L));
    assertEquals(4L, Cel.compile("data.secret.deep").partialEvaluate(child).value());
    assertEquals(2L, Cel.compile("data.known").partialEvaluate(child).value());
    assertEquals(
        5L,
        Cel.compile("data.secret")
            .partialEvaluate(child.resolve(Map.of(Attribute.of("data").qualify("secret"), 5L)))
            .value());
    assertEquals(
        Unknown.of("data.secret"), Cel.compile("data['secret']").partialEvaluate(data()).value());
    assertEquals(
        Unknown.of("data.secret"),
        Cel.compile("has(data.secret)")
            .partialEvaluate(PartialActivation.of(Map.of(), SECRET))
            .value());
    var events = new ArrayList<TraceEvent>();
    assertEquals(
        Unknown.of("data.secret"),
        Cel.compile("data.secret")
            .partialEvaluate(
                PartialActivation.of(Map.of(), SECRET),
                EvaluationOptions.newBuilder().trace(events::add).build())
            .value());
    assertEquals(Unknown.of("data"), events.getFirst().value());
  }

  @Test
  public void sameCallParentAndChildRefinementIsOrderIndependent() {
    var activation = PartialActivation.of(Map.of(), AttributePattern.of("data").wildcard());
    var program = Cel.compile("data.child.y");
    var partial = program.partialEvaluate(activation);
    assertFalse(partial.isComplete());
    var child = Attribute.of("data").qualify("child");
    var parent = Attribute.of("data");
    var parentValue = Map.of("x", 1L, "child", Map.of("y", 2L));
    var childValue = Map.of("y", 9L);
    var childFirst = new LinkedHashMap<Attribute, Object>();
    childFirst.put(child, childValue);
    childFirst.put(parent, parentValue);
    var parentFirst = new LinkedHashMap<Attribute, Object>();
    parentFirst.put(parent, parentValue);
    parentFirst.put(child, childValue);
    var childResult = partial.advanceEvaluation(childFirst);
    var parentResult = partial.advanceEvaluation(parentFirst);
    assertTrue(childResult.isComplete());
    assertTrue(parentResult.isComplete());
    assertEquals(9L, childResult.value());
    assertEquals(9L, parentResult.value());
    assertEquals(Set.of(), childResult.unknownAttributes());
    // A plain HashMap has arbitrary iteration order; the outcome must not depend on it.
    var hashed = new HashMap<Attribute, Object>();
    hashed.put(child, childValue);
    hashed.put(parent, parentValue);
    assertEquals(9L, partial.advanceEvaluation(hashed).value());
    // The public resolve API is order-independent too, and the child refines the parent.
    assertEquals(9L, program.partialEvaluate(activation.resolve(childFirst)).value());
    assertEquals(9L, program.partialEvaluate(activation.resolve(parentFirst)).value());
    assertEquals(1L, Cel.compile("data.x").partialEvaluate(activation.resolve(childFirst)).value());
    // A deeper same-call chain keeps the most specific refinement regardless of order.
    var grandchild = Attribute.of("data").qualify("child").qualify("deep");
    var grandchildFirst = new LinkedHashMap<Attribute, Object>();
    grandchildFirst.put(grandchild, 5L);
    grandchildFirst.put(child, Map.of("y", 9L, "deep", 1L));
    grandchildFirst.put(parent, parentValue);
    var parentFirstDeep = new LinkedHashMap<Attribute, Object>();
    parentFirstDeep.put(parent, parentValue);
    parentFirstDeep.put(child, Map.of("y", 9L, "deep", 1L));
    parentFirstDeep.put(grandchild, 5L);
    var deep = Cel.compile("data.child.deep");
    assertEquals(5L, deep.partialEvaluate(activation.resolve(grandchildFirst)).value());
    assertEquals(5L, deep.partialEvaluate(activation.resolve(parentFirstDeep)).value());
    assertEquals(
        9L,
        Cel.compile("data.child.y").partialEvaluate(activation.resolve(grandchildFirst)).value());
  }

  @Test
  public void resolvedParentsPreserveOptionalReadsAndIteratorOverrides() {
    var missing = data().resolve(Map.of(Attribute.of("data"), Map.of()));
    assertEquals(
        OptionalValue.none(), Cel.compile("data.?secret").partialEvaluate(missing).value());
    assertEquals(
        OptionalValue.none(), Cel.compile("data[?'secret']").partialEvaluate(missing).value());
    var rows =
        PartialActivation.of(
            Map.of("rows", List.of(Map.of("known", 1L))), AttributePattern.of("rows").wildcard());
    var resolved = rows.resolve(Map.of(Attribute.of("rows").qualify(0), Map.of("known", 4L)));
    assertEquals(
        List.of(4L), Cel.compile("rows.map(r, r.known)").partialEvaluate(resolved).value());
    assertEquals(
        List.of(Map.of("known", 4L)),
        Cel.compile("rows.filter(r, true)").partialEvaluate(resolved).value());
    var env = Cel.newBuilder().variable("rows", CelType.DYN).build();
    var canonical =
        CanonicalAst.program(
            env, CanonicalAst.check(env, CanonicalAst.parse(env, "rows.map(r, r.known)")));
    assertEquals(List.of(4L), canonical.partialEvaluate(resolved).value());
    var fields =
        PartialActivation.of(
            Map.of("rows", List.of(Map.of("known", 1L))),
            AttributePattern.of("rows").wildcard().qualify("secret"));
    assertEquals(List.of(1L), canonical.partialEvaluate(fields).value());
    assertEquals(
        Unknown.of("rows[0].secret"),
        CanonicalAst.program(
                env, CanonicalAst.check(env, CanonicalAst.parse(env, "rows.map(r, r.secret)")))
            .partialEvaluate(fields)
            .value());
  }

  @Test
  public void partialCollectionShapesRemainBoundedAndDynamicKeysRetainTypes() {
    var rows =
        PartialActivation.of(
            Map.of("rows", List.of(Map.of("known", 2L), Map.of("known", 1L))),
            AttributePattern.of("rows").wildcard().qualify("secret"));
    assertEquals(
        new Unknown(Set.of("rows[0]", "rows[1]")),
        Cel.compile("rows.sortBy(r, r.known)").partialEvaluate(rows).value());
    assertEquals(
        6L,
        Cel.compile("cel.block([data, data], cel.index(0).known + cel.index(1).known)")
            .partialEvaluate(data())
            .value());
    var missing =
        PartialActivation.of(Map.of(), AttributePattern.of("rows").wildcard().qualify("secret"));
    assertEquals(
        Unknown.of("rows"), Cel.compile("rows.map(r, r.known)").partialEvaluate(missing).value());
    var env = Cel.newBuilder().variable("rows", CelType.DYN).build();
    assertEquals(
        Unknown.of("rows"),
        CanonicalAst.program(
                env, CanonicalAst.check(env, CanonicalAst.parse(env, "rows.map(r, r.known)")))
            .partialEvaluate(missing)
            .value());
    assertEquals(
        CelException.Code.UNDECLARED,
        requireNonNull(
                Cel.compile("rows[1]")
                    .partialEvaluate(
                        PartialActivation.of(Map.of(), AttributePattern.of("rows").qualify(0)))
                    .error())
            .code());
    var overlap = PartialActivation.of(Map.of(), SECRET, SECRET.qualify("deep"));
    assertEquals(
        new Unknown(Set.of("data.secret", "data.secret.deep")),
        Cel.compile("data.secret.deep").partialEvaluate(overlap).value());
    for (Object key : List.of(1.0, 1.5, Double.POSITIVE_INFINITY, CelNull.INSTANCE)) {
      var input =
          PartialActivation.of(
              Map.of("xs", List.of(1L, 2L), "key", key), AttributePattern.of("xs").qualify(1));
      var result = Cel.compile("xs[key]").partialEvaluate(input);
      if (key.equals(1.0)) assertEquals(Unknown.of("xs[1]"), result.value());
      else assertNotNull(result.error());
    }
    var optional =
        PartialActivation.of(Map.of("data", OptionalValue.of(Map.of())), SECRET)
            .resolve(Map.of(Attribute.of("data").qualify("secret"), 8L));
    assertEquals(
        OptionalValue.of(8L), Cel.compile("data.secret").partialEvaluate(optional).value());
    assertEquals(
        OptionalValue.of(8L), Cel.compile("data['secret']").partialEvaluate(optional).value());
    var unresolved = data();
    Map<Attribute, Object> errorValue =
        Map.of(Attribute.of("data"), new CelException(CelException.Code.TYPE, "bad"));
    assertThrows(IllegalArgumentException.class, () -> unresolved.resolve(errorValue));
    var context = new EvalContext.Scoped(Cel.newBuilder().build(), Map.of());
    context.configure(EvaluationOptions.newBuilder().build().withPartial(data()));
    context.attribute(Attribute.of("data"));
    context.push("local", context.store(Map.of("known", 3L)));
    assertEquals(Map.of("known", 3L), context.visibleBindings().get("local"));
    context.pop();
    assertTrue(context.visibleBindings().isEmpty());
  }

  @Test
  public void overriddenDynIsAnOrdinaryCallbackAndCannotCarryInputAttributes() {
    var env =
        Cel.newBuilder()
            .variable("data", CelType.DYN)
            .nonStrictFunction(
                "dyn",
                "custom_dyn",
                false,
                List.of(CelType.DYN),
                CelType.DYN,
                args -> Map.of("secret", 8L))
            .build();
    assertEquals(8L, env.compile("dyn(data).secret").partialEvaluate(data()).value());
  }

  @Test
  // NullAway: deliberately passes null to check that the API rejects it.
  @SuppressWarnings("NullAway")
  public void attributePatternsAreTypedImmutableAndValidated() {
    assertEquals(
        "v.a['x.y'][1][2u][false]",
        Attribute.of("v")
            .qualify("a")
            .qualify("x.y")
            .qualify(1)
            .qualify(new UInt(2))
            .qualify(false)
            .toString());
    assertEquals("v['a\\'b\\\\c\\n\\r\\t']", Attribute.of("v").qualify("a'b\\c\n\r\t").toString());
    assertThrows(IllegalArgumentException.class, () -> Attribute.of(""));
    assertThrows(IllegalArgumentException.class, () -> AttributePattern.of(""));
    var root = Attribute.of("v");
    assertThrows(IllegalArgumentException.class, () -> root.qualify(1.5));
    var rootPattern = AttributePattern.of("v");
    assertThrows(IllegalArgumentException.class, () -> rootPattern.qualify(null));
    assertFalse(SECRET.matches(Attribute.of("data")));
    assertTrue(SECRET.intersects(Attribute.of("data")));
    assertFalse(SECRET.intersects(Attribute.of("data").qualify("known")));
    assertFalse(SECRET.intersects(Attribute.of("other")));
    assertEquals(
        List.of(1L, 2L, 3L), new Attribute("v", List.of((byte) 1, (short) 2, 3)).qualifiers());
    for (Object left : List.of(-1L, 0L, new UInt(-1), new UInt(0), true, "x"))
      for (Object right : List.of(-1L, 0L, new UInt(-1), new UInt(0), false, "y")) {
        boolean expected =
            Objects.equals(left, right)
                || (left.equals(0L) && right.equals(new UInt(0)))
                || (left.equals(new UInt(0)) && right.equals(0L));
        assertEquals(
            expected,
            AttributePattern.of("v").qualify(left).matches(Attribute.of("v").qualify(right)));
      }
  }

  @Test
  public void objectListAndMapLiteralsPreferUnknownOverErrorRegardlessOfOrder() {
    ObjectType adapter =
        new ObjectType() {
          @Override
          public String name() {
            return "app.Msg";
          }

          @Override
          public Map<String, CelType> fields() {
            return Map.of("a", CelType.DYN, "b", CelType.DYN, "c", CelType.DYN);
          }

          @Override
          public Object construct(Map<String, Object> fields) {
            return Map.of(
                "a", fields.getOrDefault("a", 0L),
                "b", fields.getOrDefault("b", 0L),
                "c", fields.getOrDefault("c", 0L));
          }

          @Override
          public Object get(Object value, String field) {
            return requireNonNull(((Map<?, ?>) value).get(field));
          }

          @Override
          public boolean has(Object value, String field) {
            return ((Map<?, ?>) value).containsKey(field);
          }

          @Override
          public boolean accepts(Object value) {
            return value instanceof Map<?, ?>;
          }
        };
    var env =
        Cel.newBuilder().objectType(adapter).container("app").variable("data", CelType.DYN).build();
    var activation = data();

    // Control: scalar error-vs-unknown precedence (existing behavior).
    assertEquals(
        Unknown.of("data.secret"),
        env.compile("1/0 == data.secret").partialEvaluate(activation).value());

    // Object literal: both field orders yield Unknown, not DIVIDE_BY_ZERO.
    for (String expr :
        List.of(
            "Msg{a: 1/0, b: data.secret}",
            "Msg{b: data.secret, a: 1/0}",
            "Msg{a: data.secret, b: 1/0}",
            "Msg{a: 1/0, b: data.secret, c: 2}")) {
      var partial = env.compile(expr).partialEvaluate(activation);
      assertEquals(expr, Unknown.of("data.secret"), partial.value());
      assertEquals(expr, Set.of("data.secret"), partial.unknownAttributes());
      assertFalse(expr, partial.isComplete());
    }

    // List literal: both element orders yield Unknown, not DIVIDE_BY_ZERO.
    for (String expr : List.of("[data.secret, 1/0]", "[1/0, data.secret]")) {
      var partial = env.compile(expr).partialEvaluate(activation);
      assertEquals(expr, Unknown.of("data.secret"), partial.value());
      assertEquals(expr, Set.of("data.secret"), partial.unknownAttributes());
    }

    // Map literal: both value orders yield Unknown, not DIVIDE_BY_ZERO.
    for (String expr : List.of("{'a': data.secret, 'b': 1/0}", "{'a': 1/0, 'b': data.secret}")) {
      var partial = env.compile(expr).partialEvaluate(activation);
      assertEquals(expr, Unknown.of("data.secret"), partial.value());
      assertEquals(expr, Set.of("data.secret"), partial.unknownAttributes());
    }

    // Advancing the unknown resolves it; the error surfaces when no unknown remains.
    var resolved = activation.resolve(Map.of(Attribute.of("data").qualify("secret"), 42L));
    for (String expr :
        List.of(
            "Msg{a: 1/0, b: data.secret}", "[1/0, data.secret]", "{'a': 1/0, 'b': data.secret}")) {
      var advanced = env.compile(expr).partialEvaluate(resolved);
      assertThrows(expr, CelException.class, advanced::value);
    }

    // Without the error, advancing produces a complete value.
    var msgPartial = env.compile("Msg{a: data.known, b: data.secret}").partialEvaluate(activation);
    assertEquals(Unknown.of("data.secret"), msgPartial.value());
    var msgAdvanced =
        msgPartial.advanceEvaluation(Map.of(Attribute.of("data").qualify("secret"), 42L));
    assertTrue(msgAdvanced.isComplete());
    assertEquals(Set.of(), msgAdvanced.unknownAttributes());

    var listPartial = env.compile("[data.secret, data.known]").partialEvaluate(activation);
    assertEquals(Unknown.of("data.secret"), listPartial.value());
    var listAdvanced =
        listPartial.advanceEvaluation(Map.of(Attribute.of("data").qualify("secret"), 42L));
    assertTrue(listAdvanced.isComplete());
    assertEquals(List.of(42L, 3L), listAdvanced.value());

    var mapPartial = env.compile("{'a': data.known, 'b': data.secret}").partialEvaluate(activation);
    assertEquals(Unknown.of("data.secret"), mapPartial.value());
    var mapAdvanced =
        mapPartial.advanceEvaluation(Map.of(Attribute.of("data").qualify("secret"), 42L));
    assertTrue(mapAdvanced.isComplete());

    // Error-only (no unknown) still throws.
    var msgError = env.compile("Msg{a: 1/0, b: 2}").partialEvaluate(activation);
    assertThrows(CelException.class, msgError::value);
    var listError = env.compile("[1/0, 2]").partialEvaluate(activation);
    assertThrows(CelException.class, listError::value);
    var mapError = env.compile("{'a': 1/0, 'b': 2}").partialEvaluate(activation);
    assertThrows(CelException.class, mapError::value);

    // Normal (no error, no unknown) constructs successfully.
    assertTrue(env.compile("Msg{a: 1, b: 2}").partialEvaluate(activation).isComplete());
    assertEquals(List.of(1L, 2L), env.compile("[1, 2]").partialEvaluate(activation).value());

    // A non-budget error in a map key is captured and rethrown after the literal.
    var keyError = env.compile("{(1/0): 1}").partialEvaluate(activation);
    assertThrows(CelException.class, keyError::value);

    // Multiple unknowns in an object literal merge into a single unknown result.
    assertEquals(
        Unknown.of("data.secret"),
        env.compile("Msg{a: data.secret, b: data.secret}").partialEvaluate(activation).value());

    // RESOURCE_EXHAUSTED from a child propagates immediately rather than being deferred.
    for (String expr : List.of("[data.secret, 1]", "Msg{a: data.secret}", "{'a': data.secret}")) {
      assertEquals(
          CelException.Code.RESOURCE_EXHAUSTED,
          requireNonNull(
                  env.compile(expr)
                      .partialEvaluate(activation, EvaluationOptions.newBuilder().budget(1).build())
                      .error())
              .code());
    }
  }

  @Test
  public void mixedLongUIntQualifierKeysAreOrderIndependent() {
    // A non-negative Long qualifier and a UInt with equal bits are semantically the same qualifier
    // (Attribute.same/prefixOf). Attribute's record equality uses List.equals, which disagrees and
    // lets the two typings coexist as distinct map keys in a single resolve() call. resolve() must
    // collapse the duplicate deterministically so the caller's iteration order cannot silently
    // pick a winner.
    var activation = PartialActivation.of(Map.of(), AttributePattern.of("data").wildcard());
    var longKey = Attribute.of("data").qualify(1L);
    var uintKey = Attribute.of("data").qualify(new UInt(1));

    // Record equality still treats the two typings as distinct keys in a caller's outer map (this
    // is exactly what lets both keys reach resolve() in one call), even though same()/prefixOf()
    // treat them as the same qualifier.
    assertNotEquals(longKey, uintKey);
    assertTrue(longKey.prefixOf(uintKey));
    assertTrue(uintKey.prefixOf(longKey));
    // A negative Long and a UInt with the same low bits stay distinct: same() requires the Long to
    // be non-negative, so neither covers the other.
    var negLong = Attribute.of("data").qualify(-1L);
    var maxUint = Attribute.of("data").qualify(new UInt(-1));
    assertFalse(negLong.prefixOf(maxUint));
    assertFalse(maxUint.prefixOf(negLong));
    // Distinct qualifier values or variables are never equivalent under same().
    assertFalse(longKey.prefixOf(Attribute.of("data").qualify(2L)));
    assertFalse(longKey.prefixOf(Attribute.of("data").qualify(new UInt(2))));
    assertFalse(longKey.prefixOf(Attribute.of("other").qualify(new UInt(1))));

    var program = Cel.compile("data[1]");
    // Equivalent keys with the same value collapse into one resolution regardless of caller order.
    var longFirst = new LinkedHashMap<Attribute, Object>();
    longFirst.put(longKey, "A");
    longFirst.put(uintKey, "A");
    var uintFirst = new LinkedHashMap<Attribute, Object>();
    uintFirst.put(uintKey, "A");
    uintFirst.put(longKey, "A");
    assertEquals("A", program.partialEvaluate(activation.resolve(longFirst)).value());
    assertEquals("A", program.partialEvaluate(activation.resolve(uintFirst)).value());
    // A plain HashMap has arbitrary iteration order; the outcome must still collapse identically.
    assertEquals(
        "A", program.partialEvaluate(activation.resolve(new HashMap<>(longFirst))).value());

    // Equivalent keys with conflicting values must not silently let caller order pick a winner:
    // both call orders fail identically (and a plain HashMap with arbitrary order fails too).
    var longFirstConflict = new LinkedHashMap<Attribute, Object>();
    longFirstConflict.put(longKey, "A");
    longFirstConflict.put(uintKey, "B");
    var uintFirstConflict = new LinkedHashMap<Attribute, Object>();
    uintFirstConflict.put(uintKey, "B");
    uintFirstConflict.put(longKey, "A");
    assertThrows(IllegalArgumentException.class, () -> activation.resolve(longFirstConflict));
    assertThrows(IllegalArgumentException.class, () -> activation.resolve(uintFirstConflict));
    var conflictHashOrder = new HashMap<Attribute, Object>(longFirstConflict);
    assertThrows(IllegalArgumentException.class, () -> activation.resolve(conflictHashOrder));

    // A rejected resolve leaves the original activation usable for the documented single-key path.
    assertEquals("A", program.partialEvaluate(activation.resolve(Map.of(longKey, "A"))).value());
    assertEquals("A", program.partialEvaluate(activation.resolve(Map.of(uintKey, "A"))).value());
  }

  @Test
  public void equivalentQualifierKeysAcrossSuccessiveCallsCollapseDeterministically() {
    // Cross-call same-equivalent keys still replace via prefixOf removal (the documented
    // incremental pattern); the in-call conflict check now applies symmetrically within each call.
    var activation = PartialActivation.of(Map.of(), AttributePattern.of("data").wildcard());
    var longKey = Attribute.of("data").qualify(1L);
    var uintKey = Attribute.of("data").qualify(new UInt(1));
    var program = Cel.compile("data[1]");

    // Each later call supersedes the prior equivalent entry: the final value is the last call's
    // value, regardless of which caller order was used to supply the first and second keys.
    var longThenUint = activation.resolve(Map.of(longKey, "A")).resolve(Map.of(uintKey, "B"));
    var uintThenLong = activation.resolve(Map.of(uintKey, "B")).resolve(Map.of(longKey, "A"));
    assertEquals("B", program.partialEvaluate(longThenUint).value());
    assertEquals("A", program.partialEvaluate(uintThenLong).value());

    // A sibling key with a different qualifier value stays independent of the equivalent-key
    // collapse and is reachable through its own expression.
    var withSibling =
        activation
            .resolve(Map.of(longKey, "P"))
            .resolve(Map.of(Attribute.of("data").qualify(2L), "Q"));
    assertEquals("P", Cel.compile("data[1]").partialEvaluate(withSibling).value());
    assertEquals("Q", Cel.compile("data[2]").partialEvaluate(withSibling).value());
    // The UInt-typed supply still resolves a Long-typed index expression through same().
    assertEquals(
        "P",
        Cel.compile("data[1]").partialEvaluate(activation.resolve(Map.of(uintKey, "P"))).value());
  }

  @Test
  public void equivalentQualifierKeysRejectNonInterchangeableValues() {
    // Values.equal treats 1 == 1u, -0.0 == 0.0 and [1] == [1u] as equal, but type(), overload
    // dispatch and map iteration observe the difference. Collapsing such duplicates would keep
    // whichever entry the caller's map happened to list first, so both orders must be rejected.
    var activation = PartialActivation.of(Map.of(), AttributePattern.of("data").wildcard());
    var longKey = Attribute.of("data").qualify(1L);
    var uintKey = Attribute.of("data").qualify(new UInt(1));
    Object[][] conflicts = {
      {1L, new UInt(1)},
      {-0.0, 0.0},
      {List.of(1L), List.of(new UInt(1))},
      {List.of(1L), List.of(1L, 2L)},
      {orderedMap(1L, "a", 2L, "b"), orderedMap(2L, "b", 1L, "a")},
      {Map.of(1L, "a"), Map.of(new UInt(1), "a")},
      {OptionalValue.of(1L), OptionalValue.of(new UInt(1))},
      {OptionalValue.of(1L), OptionalValue.none()},
      // Different kinds never stand in for each other.
      {orderedMap(1L, "a"), List.of(1L, "a")},
      {OptionalValue.of(1L), 1L},
      {List.of(1L), 1L},
    };
    for (Object[] pair : conflicts) {
      var first = new LinkedHashMap<Attribute, Object>();
      first.put(longKey, pair[0]);
      first.put(uintKey, pair[1]);
      var reversed = new LinkedHashMap<Attribute, Object>();
      reversed.put(uintKey, pair[1]);
      reversed.put(longKey, pair[0]);
      assertThrows(IllegalArgumentException.class, () -> activation.resolve(first));
      assertThrows(IllegalArgumentException.class, () -> activation.resolve(reversed));
    }

    // Representation-identical values still collapse, whatever container implementations hold them.
    var program = Cel.compile("type(data[1]) == list && data[1][0] == 1 && data[1][1].x == 2u");
    var same = new LinkedHashMap<Attribute, Object>();
    same.put(longKey, List.of(1L, orderedMap("x", new UInt(2))));
    same.put(uintKey, new ArrayList<>(List.of(1L, new HashMap<>(Map.of("x", new UInt(2))))));
    assertEquals(true, program.partialEvaluate(activation.resolve(same)).value());
    var empty = new LinkedHashMap<Attribute, Object>();
    empty.put(longKey, OptionalValue.none());
    empty.put(uintKey, OptionalValue.none());
    assertEquals(
        false,
        Cel.compile("data[1].hasValue()").partialEvaluate(activation.resolve(empty)).value());
  }

  private static Map<Object, Object> orderedMap(Object... entries) {
    var map = new LinkedHashMap<Object, Object>();
    for (int i = 0; i < entries.length; i += 2) map.put(entries[i], entries[i + 1]);
    return map;
  }
}
