package dev.trufflecel;

import static org.junit.Assert.*;

import java.util.*;
import java.util.concurrent.*;
import org.junit.Test;

/**
 * Regression coverage for primitive Java array bindings (int[], long[], short[], boolean[],
 * float[], double[]) on the pure-Java {@code Values.in} path used by {@link Activation#snapshot},
 * borrowed-map evaluation, and host-function return values. Before the fix primitive arrays (other
 * than byte[]) fell through {@code Values.in} unchanged, so an {@code Activation} snapshot stored
 * them by reference: later host mutations were visible to re-evaluations, the value behaved as an
 * opaque dyn (size/index/equality failed), and primitive-array elements bypassed the host-data node
 * budget. The polyglot binding path already converted these arrays element-by-element; this suite
 * confirms the Java path now produces the same owned, immutable CEL list with the same element cap
 * and node budget.
 */
public class PrimitiveArraySnapshotTest {

  // The headline repro: mutating a bound int[] after Activation.snapshot changes a later evaluation
  // of the same program (6 -> 105 in the original report). After the fix the snapshot owns an
  // independent copy, and the control case (an ArrayList that was already isolated) keeps working.
  @Test
  public void mutatingAnIntBoundArrayAfterSnapshotIsInvisible() {
    Program sum = Cel.compile("x[0] + x[1] + x[2]");
    int[] arr = {1, 2, 3};
    Activation snapshot = Activation.snapshot(Map.of("x", arr));
    assertEquals(6L, sum.evaluate(snapshot));
    arr[0] = 100;
    assertEquals(6L, sum.evaluate(snapshot));
    // Control: an ArrayList was already isolated; it must remain so alongside the fix.
    var list = new ArrayList<>(List.of(1, 2, 3));
    Activation control = Activation.snapshot(Map.of("x", list));
    assertEquals(6L, sum.evaluate(control));
    list.set(0, 100);
    assertEquals(6L, sum.evaluate(control));
  }

  // A dyn-parameter host function receives the bound value; before the fix the raw int[] was handed
  // to the lambda, so mutating the host array drifted the result (6 -> 105). After the fix the
  // function sees a stable CEL list snapshot across re-evaluations.
  @Test
  public void dynParamHostFunctionSeesAStableSnapshot() {
    var env =
        Cel.newBuilder()
            .variable("x", CelType.DYN)
            .function(
                "sumOf",
                List.of(CelType.DYN),
                CelType.INT,
                a -> {
                  long total = 0;
                  for (Object e : (List<?>) a.get(0)) total += (Long) e;
                  return total;
                })
            .build();
    Program f = env.compile("sumOf(x)");
    int[] arr = {1, 2, 3};
    Activation snapshot = Activation.snapshot(Map.of("x", arr));
    assertEquals(6L, f.evaluate(snapshot));
    arr[0] = 100;
    assertEquals(6L, f.evaluate(snapshot));
  }

  // Isolation must hold for every primitive array type, not just int[]: mutating the first element
  // after snapshotting must not change the value read back at index 0.
  @Test
  public void mutatingEachPrimitiveArrayAfterSnapshotIsInvisible() {
    Program first = Cel.compile("x[0]");
    int[] ints = {7, 8, 9};
    long[] longs = {7L, 8L};
    short[] shorts = {7, 8};
    boolean[] bools = {true, false};
    float[] floats = {1.5f, 2.5f};
    double[] doubles = {1.5, 2.5};

    assertFirstIsolated(first, ints, () -> ints[0] = 100, 7L);
    assertFirstIsolated(first, longs, () -> longs[0] = 100L, 7L);
    assertFirstIsolated(first, shorts, () -> shorts[0] = 100, 7L);
    assertFirstIsolated(first, bools, () -> bools[0] = false, Boolean.TRUE);
    assertFirstIsolated(first, floats, () -> floats[0] = 9.9f, 1.5);
    assertFirstIsolated(first, doubles, () -> doubles[0] = 9.9, 1.5);
  }

  private static void assertFirstIsolated(
      Program first, Object hostArray, Runnable mutateFirst, Object expectedFirst) {
    Activation snapshot = Activation.snapshot(Map.of("x", hostArray));
    assertEquals(expectedFirst, first.evaluate(snapshot));
    mutateFirst.run();
    assertEquals(expectedFirst, first.evaluate(snapshot));
  }

  // Before the fix a bound int[] was opaque dyn: x == [1,2,3] was false (reference identity), and
  // size(x)/type(x) failed or reported dyn. After the fix it is a real CEL list.
  @Test
  public void primitiveArraysAreCelListsNotOpaqueDyn() {
    Activation x = Activation.snapshot(Map.of("x", new int[] {1, 2, 3}));
    assertTrue(Cel.compile("x == [1, 2, 3]").test(x));
    assertTrue(Cel.compile("[1, 2, 3] == x").test(x));
    assertEquals(3L, Cel.compile("size(x)").evaluate(x));
    assertEquals(1L, Cel.compile("x[0]").evaluate(x));
    assertEquals(3L, Cel.compile("x[size(x) - 1]").evaluate(x));

    var env = Cel.newBuilder().variable("xs", CelType.list(CelType.INT)).build();
    Program program = env.compile("xs.map(v, v * 2)");
    assertEquals(
        List.of(2L, 4L, 6L),
        program.evaluate(Activation.snapshot(Map.of("xs", new int[] {1, 2, 3}))));

    // The structural type is a list, matching the polyglot path's "type(ints) == list".
    assertEquals(CelType.of("list"), Values.type(Values.in(new int[] {1, 2, 3})));
  }

  // Elements convert to the same canonical scalar types as the polyglot path and Values.in's List
  // branch: int/long/short -> Long, boolean -> Boolean, float/double -> Double.
  @Test
  public void primitiveArrayElementsAreCanonicalScalarTypes() {
    assertEquals(List.of(1L, 2L, 3L), Values.in(new int[] {1, 2, 3}));
    assertEquals(List.of(1L, 2L), Values.in(new long[] {1L, 2L}));
    assertEquals(List.of(7L, 9L), Values.in(new short[] {7, 9}));
    assertEquals(List.of(true, false), Values.in(new boolean[] {true, false}));
    assertEquals(List.of(1.5, 2.5), Values.in(new float[] {1.5f, 2.5f}));
    assertEquals(List.of(1.5, 2.5), Values.in(new double[] {1.5, 2.5}));
    assertEquals(List.of(), Values.in(new int[0]));

    List<?> ints = (List<?>) Values.in(new int[] {1, 2});
    assertEquals(Long.class, ints.get(0).getClass());
    assertEquals(Boolean.class, ((List<?>) Values.in(new boolean[] {true})).get(0).getClass());
    assertEquals(Double.class, ((List<?>) Values.in(new double[] {1.5})).get(0).getClass());
  }

  // Values.in owns its own copy of the primitive array: the result is not the host array, and host
  // mutations after conversion are invisible. The owned result is immutable.
  @Test
  public void valuesInOwnsPrimitiveArraysSoHostMutationIsInvisible() {
    int[] arr = {1, 2, 3};
    Object snapshot = Values.in(arr);
    arr[0] = 100;
    arr[1] = 200;
    assertEquals(List.of(1L, 2L, 3L), snapshot);
    assertNotSame(arr, snapshot);
    assertFalse(snapshot instanceof int[]);
    List<?> list = (List<?>) snapshot;
    assertThrows(UnsupportedOperationException.class, list::clear);
    assertThrows(UnsupportedOperationException.class, () -> list.remove(0));
  }

  // Empty primitive arrays convert to empty lists, not opaque dyn.
  @Test
  public void emptyPrimitiveArraysAreEmptyLists() {
    for (Object empty :
        List.of(new int[0], new long[0], new boolean[0], new float[0], new double[0])) {
      assertEquals(List.of(), Values.in(empty));
      assertEquals(CelType.of("list"), Values.type(Values.in(empty)));
    }
    Activation snapshot = Activation.snapshot(Map.of("x", new int[0]));
    assertEquals(0L, Cel.compile("size(x)").evaluate(snapshot));
    assertTrue(Cel.compile("x == []").test(snapshot));
  }

  // Primitive arrays nested in List/Map/Object[] are converted recursively and isolated.
  @Test
  public void nestedPrimitiveArraysAreIsolatedAndConvertRecursively() {
    var env = Cel.newBuilder().variable("x", CelType.list(CelType.list(CelType.INT))).build();
    Program sum = env.compile("x[0][0] + x[0][1] + x[0][2]");

    int[] inner = {1, 2, 3};
    Activation nested = Activation.snapshot(Map.of("x", List.of(inner)));
    assertEquals(6L, sum.evaluate(nested));
    inner[0] = 100;
    assertEquals(6L, sum.evaluate(nested));

    // Object[] -> List -> int[] all flow through Values.in.
    int[] obj = {4, 5};
    Activation objs = Activation.snapshot(Map.of("x", new Object[] {obj}));
    Program objSum = env.compile("x[0][0] + x[0][1]");
    assertEquals(9L, objSum.evaluate(objs));
    obj[0] = 100;
    assertEquals(9L, objSum.evaluate(objs));

    // Map-valued primitive arrays convert structurally too.
    Object converted = Values.in(Map.of("items", new int[] {1, 2}));
    assertEquals(List.of(1L, 2L), ((Map<?, ?>) converted).get("items"));
  }

  // The borrowed-map path shares Values.in: it now binds int[] as a list, and the returned value is
  // owned (host mutation after evaluate does not change the returned list).
  @Test
  public void borrowedBindingsConvertPrimitiveArraysToOwnedLists() {
    int[] arr = {1, 2, 3};
    List<?> result = (List<?>) Cel.compile("x").evaluate(Map.of("x", arr));
    assertEquals(List.of(1L, 2L, 3L), result);
    assertTrue(Cel.compile("size(x) == 3").test(Map.of("x", arr)));
    assertTrue(Cel.compile("x == [1, 2, 3]").test(Map.of("x", arr)));
    assertEquals(1L, Cel.compile("x[0]").evaluate(Map.of("x", arr)));
    arr[0] = 100;
    assertEquals(List.of(1L, 2L, 3L), result);
    assertNotNull(result);
    assertThrows(UnsupportedOperationException.class, result::clear);
  }

  // Host-function return values are normalized through Values.in: a function returning int[]
  // binds its result as a CEL list, not an opaque dyn.
  @Test
  public void hostFunctionReturningPrimitiveArrayBindsResultAsACelList() {
    var env =
        Cel.newBuilder()
            .variable("n", CelType.INT)
            .function(
                "makeArr",
                List.of(CelType.INT),
                CelType.list(CelType.INT),
                a -> {
                  long n = (Long) a.get(0);
                  return new int[] {(int) n, (int) n + 1, (int) n + 2};
                })
            .build();
    var bindings = Map.of("n", 1L);
    assertEquals(List.of(1L, 2L, 3L), env.compile("makeArr(n)").evaluate(bindings));
    assertEquals(3L, env.compile("size(makeArr(n))").evaluate(bindings));
    assertEquals(1L, env.compile("makeArr(n)[0]").evaluate(bindings));
    assertTrue(env.compile("makeArr(n) == [1, 2, 3]").test(bindings));
  }

  // Oversized arrays are rejected with the same element cap and node budget as the polyglot path
  // (see InteropTest.hostPrimitiveArraySizeLimits), so primitive arrays no longer bypass limits.
  @Test
  public void oversizedPrimitiveArraysExhaustHostDataBudget() {
    // Above the per-array element cap.
    assertEquals(
        CelException.Code.RESOURCE_EXHAUSTED,
        assertThrows(CelException.class, () -> Values.in(new int[1_000_001])).code());
    // At the cap but exceeding the remaining budget after the entry decrement.
    assertEquals(
        CelException.Code.RESOURCE_EXHAUSTED,
        assertThrows(CelException.class, () -> Values.in(new int[1_000_000])).code());
    assertEquals(
        CelException.Code.RESOURCE_EXHAUSTED,
        assertThrows(CelException.class, () -> Activation.snapshot(Map.of("x", new int[1_000_001])))
            .code());
    // Elements count toward the shared node budget (not a single unconverted node).
    assertEquals(
        CelException.Code.RESOURCE_EXHAUSTED,
        assertThrows(
                CelException.class, () -> Values.in(List.of(new int[600_000], new int[600_000])))
            .code());
  }

  // A snapshot with a primitive array is immutable and safe to reuse across many threads.
  @Test
  public void snapshotHoldsUpUnderConcurrentReuse()
      throws InterruptedException, ExecutionException {
    var env = Cel.newBuilder().variable("xs", CelType.list(CelType.INT)).build();
    Program program = env.compile("xs.map(v, v * 2)");
    Activation snapshot = Activation.snapshot(Map.of("xs", new int[] {1, 2, 3}));
    assertEquals(List.of(2L, 4L, 6L), program.evaluate(snapshot));
    try (var executor = Executors.newFixedThreadPool(4)) {
      var calls = new ArrayList<Callable<Object>>();
      for (int i = 0; i < 200; i++) calls.add(() -> program.evaluate(snapshot));
      for (var result : executor.invokeAll(calls)) assertEquals(List.of(2L, 4L, 6L), result.get());
    }
  }

  // The pure-Java path now agrees with the polyglot GuestValue.unwrap path for primitive arrays,
  // closing the documented polyglot-vs-Java divergence.
  @Test
  public void javaPathMatchesPolyglotPathForPrimitiveArrays() throws Exception {
    assertEquals(GuestValue.unwrap(new int[] {1, 2, 3}, 0), Values.in(new int[] {1, 2, 3}));
    assertEquals(GuestValue.unwrap(new long[] {1L, 2L}, 0), Values.in(new long[] {1L, 2L}));
    assertEquals(GuestValue.unwrap(new short[] {7, 9}, 0), Values.in(new short[] {7, 9}));
    assertEquals(
        GuestValue.unwrap(new boolean[] {true, false}, 0), Values.in(new boolean[] {true, false}));
    assertEquals(
        GuestValue.unwrap(new float[] {1.5f, 2.5f}, 0), Values.in(new float[] {1.5f, 2.5f}));
    assertEquals(GuestValue.unwrap(new double[] {1.5, 2.5}, 0), Values.in(new double[] {1.5, 2.5}));
  }
}
