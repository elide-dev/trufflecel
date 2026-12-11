package dev.trufflecel;

import static org.junit.Assert.*;

import com.oracle.truffle.api.interop.InvalidArrayIndexException;
import com.oracle.truffle.api.interop.InteropLibrary;
import com.oracle.truffle.api.library.ExportLibrary;
import com.oracle.truffle.api.library.ExportMessage;
import dev.elide.truffledata.*;
import java.util.*;
import org.junit.Test;

/**
 * Regression test for CEL evaluation over native ARRAY cells that use a non-{@link DataArray}
 * {@link OwnedArray} (or a {@link BorrowedArray}). TruffleData's row contract accepts any {@link
 * OwnedArray}/{@link BorrowedArray} as a valid ARRAY column cell ({@link DataArray} is merely the
 * built-in {@code OwnedArray}), but {@code DataValues.from} only special-cased {@link DataArray};
 * every other implementation fell through to {@code Values.in} and leaked into CEL as an opaque
 * host object. As a result {@code r.arr[0]}, {@code size(r.arr)} and {@code 1 in r.arr} threw
 * {@code no matching overload} and {@code r.arr == [1, 2]} silently evaluated to {@code false}
 * whenever an embedder supplied a custom array cell, which TruffleData explicitly allows.
 *
 * <p>The fix broadens {@code DataValues.from} to route any {@link OwnedArray}/{@link BorrowedArray}
 * through {@code GuestValue.unwrap}, which now converts via the TruffleData array contracts ({@code
 * size()}/{@code get(int)} and {@code size()}/{@code element(int)}) rather than relying solely on
 * interop array messages, so implementations that export only the contracts convert too.
 */
public class OwnedArrayLeakReproTest {

  /**
   * A minimal {@link OwnedArray} that exports only the {@code size()}/{@code get(int)} contract.
   */
  static final class PlainOwnedArray implements OwnedArray {
    private final Object[] values;

    PlainOwnedArray(Object... values) {
      this.values = values;
    }

    @Override
    public int size() {
      return values.length;
    }

    @Override
    public Object get(int index) {
      return values[index];
    }
  }

  /**
   * An {@link OwnedArray} that also exports the full Truffle interop array protocol (as {@link
   * DataArray} does). Before the fix even this leaked: {@code DataValues.from} never routed
   * non-{@link DataArray} values to the interop conversion, so conformance did not save it.
   */
  @ExportLibrary(InteropLibrary.class)
  static final class InteropOwnedArray implements OwnedArray {
    private final Object[] values;

    InteropOwnedArray(Object... values) {
      this.values = values;
    }

    @Override
    public int size() {
      return values.length;
    }

    @Override
    public Object get(int index) {
      return values[index];
    }

    @ExportMessage
    boolean hasArrayElements() {
      return true;
    }

    @ExportMessage
    long getArraySize() {
      return values.length;
    }

    @ExportMessage
    boolean isArrayElementReadable(long index) {
      return index >= 0 && index < values.length;
    }

    @ExportMessage
    Object readArrayElement(long index) throws InvalidArrayIndexException {
      if (!isArrayElementReadable(index)) throw InvalidArrayIndexException.create(index);
      return values[(int) index];
    }
  }

  /** A minimal {@link BorrowedArray} exporting only {@code size()}/{@code element(int)}. */
  static final class PlainBorrowedArray implements BorrowedArray {
    private final Object[] values;

    PlainBorrowedArray(Object... values) {
      this.values = values;
    }

    @Override
    public int size() {
      return values.length;
    }

    @Override
    public Object element(int index) {
      return values[index];
    }

    @Override
    public DataArray snapshot() {
      return new DataArray(values.clone());
    }
  }

  private static final Schema SCHEMA =
      Schema.of(Field.requiredLong("id"), new Field("arr", Field.Kind.ARRAY, false, false));

  private static Object rowWith(Object array) {
    // Build the row directly through TruffleData's public batch API with a custom array cell,
    // bypassing DataType.construct (which would normalize the cell to a DataArray).
    return Batch.copyOf(SCHEMA, Collections.singletonList(new Object[] {1L, array}), Limits.DEFAULT)
        .row(0);
  }

  private static Environment env() {
    DataType type = new DataType("Native", SCHEMA);
    return Cel.newBuilder().objectType(type).variable("r", CelType.of("Native")).build();
  }

  /** Before the fix these expressions threw {@code no matching overload} or returned false. */
  private static void assertEvaluatesAsCelList(Object row) {
    Environment env = env();
    assertTrue(env.compile("r.arr[0] == 1").test(Map.of("r", row)));
    assertTrue(env.compile("r.arr[1] == 2").test(Map.of("r", row)));
    assertTrue(env.compile("size(r.arr) == 2").test(Map.of("r", row)));
    assertTrue(env.compile("1 in r.arr").test(Map.of("r", row)));
    assertTrue(env.compile("2 in r.arr").test(Map.of("r", row)));
    assertFalse(env.compile("3 in r.arr").test(Map.of("r", row)));
    assertTrue(env.compile("r.arr == [1, 2]").test(Map.of("r", row)));
    assertTrue(env.compile("[1, 2] == r.arr").test(Map.of("r", row)));
    assertFalse(env.compile("r.arr == [1]").test(Map.of("r", row)));
    assertFalse(env.compile("r.arr == [1, 3]").test(Map.of("r", row)));
    assertFalse(env.compile("r.arr != [1, 2]").test(Map.of("r", row)));

    // The read path returns a real CEL list, not the raw array object.
    DataType type = new DataType("Native", SCHEMA);
    Object read = type.get(row, "arr");
    assertTrue(read instanceof List);
    assertEquals(List.of(1L, 2L), read);
  }

  @Test
  public void customOwnedArraysConvertAtIngestionBoundaryNotLeakRaw() throws Exception {
    Object plainOwned = new PlainOwnedArray(1L, 2L);
    Object interopOwned = new InteropOwnedArray(1L, 2L);
    Object borrowed = new PlainBorrowedArray(1L, 2L);
    Object dataArray = new DataArray(new Object[] {1L, 2L});

    // Each native array becomes an immutable CEL list, never the raw array object.
    assertEquals(List.of(1L, 2L), DataValues.from(dataArray));
    assertEquals(List.of(1L, 2L), DataValues.from(plainOwned));
    assertEquals(List.of(1L, 2L), DataValues.from(interopOwned));
    assertEquals(List.of(1L, 2L), DataValues.from(borrowed));

    assertNotSame(plainOwned, DataValues.from(plainOwned));
    assertNotSame(interopOwned, DataValues.from(interopOwned));
    assertNotSame(borrowed, DataValues.from(borrowed));

    // The value is reported as a CEL list, not opaque dyn.
    assertEquals(CelType.of("list"), Values.type(DataValues.from(plainOwned)));
    assertEquals(CelType.of("list"), Values.type(DataValues.from(interopOwned)));
    assertEquals(CelType.of("list"), Values.type(DataValues.from(borrowed)));
    assertEquals(CelType.of("list"), Values.type(DataValues.from(dataArray)));

    // The same conversion runs through GuestValue.unwrap (the polyglot/host path).
    assertEquals(List.of(1L, 2L), GuestValue.unwrap(plainOwned, 0));
    assertEquals(List.of(1L, 2L), GuestValue.unwrap(interopOwned, 0));
    assertEquals(List.of(1L, 2L), GuestValue.unwrap(borrowed, 0));
    assertEquals(List.of(1L, 2L), GuestValue.unwrap(dataArray, 0));

    // Converted lists are immutable.
    assertThrows(
        UnsupportedOperationException.class, ((List<?>) DataValues.from(plainOwned))::clear);
    assertThrows(UnsupportedOperationException.class, ((List<?>) DataValues.from(borrowed))::clear);
  }

  @Test
  public void customArrayCellsAreContractValidNativeRows() {
    // Batch.copyOf accepts custom OwnedArray cells (validated via size()/get()) in an ARRAY column
    // without ContractViolation, proving the inputs are contract-valid and reach evaluation.
    DataType type = new DataType("Native", SCHEMA);
    assertTrue(type.accepts(rowWith(new PlainOwnedArray(1L, 2L))));
    assertTrue(type.accepts(rowWith(new InteropOwnedArray(1L, 2L))));
    assertTrue(type.accepts(rowWith(new DataArray(new Object[] {1L, 2L}))));
  }

  @Test
  public void plainOwnedArrayCellEvaluatesAsCelList() {
    assertEvaluatesAsCelList(rowWith(new PlainOwnedArray(1L, 2L)));
  }

  @Test
  public void interopOwnedArrayCellEvaluatesAsCelList() {
    assertEvaluatesAsCelList(rowWith(new InteropOwnedArray(1L, 2L)));
  }

  @Test
  public void borrowedArrayConvertsViaContractAtBoundary() throws Exception {
    // A BorrowedArray is not accepted as a native-row cell by Batch.copyOf (it must be snapshot()
    // to a DataArray before ownership transfer), so it cannot reach CEL through DataType.get.
    // It can still reach the converter directly (e.g. as a polyglot host binding), where the
    // BorrowedArray contract branch (size()/element()) must convert it instead of leaking raw.
    Object borrowed = new PlainBorrowedArray(1L, 2L);
    assertEquals(List.of(1L, 2L), DataValues.from(borrowed));
    assertEquals(List.of(1L, 2L), GuestValue.unwrap(borrowed, 0));
    assertNotSame(borrowed, DataValues.from(borrowed));
    assertEquals(CelType.of("list"), Values.type(DataValues.from(borrowed)));
    assertTrue(((List<?>) DataValues.from(borrowed)) instanceof List);
  }

  @Test
  public void dataArrayBaselineStillEvaluatesAsCelList() {
    assertEvaluatesAsCelList(rowWith(new DataArray(new Object[] {1L, 2L})));
  }

  @Test
  public void emptyCustomArraysConvertToEmptyLists() {
    assertEquals(List.of(), DataValues.from(new PlainOwnedArray()));
    assertEquals(List.of(), DataValues.from(new InteropOwnedArray()));
    assertEquals(List.of(), DataValues.from(new PlainBorrowedArray()));
    assertEquals(CelType.of("list"), Values.type(DataValues.from(new PlainOwnedArray())));

    Environment env = env();
    Object row = rowWith(new PlainOwnedArray());
    assertTrue(env.compile("size(r.arr) == 0").test(Map.of("r", row)));
    assertTrue(env.compile("r.arr == []").test(Map.of("r", row)));
    assertFalse(env.compile("1 in r.arr").test(Map.of("r", row)));
  }

  @Test
  public void dataNullElementsInCustomArrayConvertToCelNull() throws Exception {
    Object plain = new PlainOwnedArray(1L, DataNull.INSTANCE, 3L);
    Object borrowed = new PlainBorrowedArray(1L, DataNull.INSTANCE, 3L);
    assertEquals(List.of(1L, CelNull.INSTANCE, 3L), DataValues.from(plain));
    assertEquals(List.of(1L, CelNull.INSTANCE, 3L), DataValues.from(borrowed));
    assertEquals(List.of(1L, CelNull.INSTANCE, 3L), GuestValue.unwrap(plain, 0));
    assertEquals(List.of(1L, CelNull.INSTANCE, 3L), GuestValue.unwrap(borrowed, 0));

    Environment env = env();
    Object row = rowWith(new PlainOwnedArray(1L, DataNull.INSTANCE, 3L));
    assertTrue(env.compile("r.arr[0] == 1").test(Map.of("r", row)));
    assertTrue(env.compile("r.arr[1] == null").test(Map.of("r", row)));
    assertTrue(env.compile("r.arr[2] == 3").test(Map.of("r", row)));
    assertTrue(env.compile("r.arr == [1, null, 3]").test(Map.of("r", row)));
    assertTrue(env.compile("null in r.arr").test(Map.of("r", row)));
    assertTrue(env.compile("size(r.arr) == 3").test(Map.of("r", row)));
  }

  @Test
  public void nestedCustomArraysConvertRecursively() throws Exception {
    // A custom array whose elements are themselves native arrays converts element-by-element,
    // recursing through the same contract path (one element is a DataArray, one a custom array).
    Object nestedOwned =
        new PlainOwnedArray(new DataArray(new Object[] {1L, 2L}), new PlainOwnedArray(3L, 4L));
    Object nestedBorrowed =
        new PlainBorrowedArray(new PlainOwnedArray(5L), new DataArray(new Object[] {6L, 7L}));
    assertEquals(List.of(List.of(1L, 2L), List.of(3L, 4L)), DataValues.from(nestedOwned));
    assertEquals(List.of(List.of(5L), List.of(6L, 7L)), DataValues.from(nestedBorrowed));
    assertEquals(List.of(List.of(1L, 2L), List.of(3L, 4L)), GuestValue.unwrap(nestedOwned, 0));
    assertEquals(CelType.of("list"), Values.type(DataValues.from(nestedOwned)));
  }

  @Test
  public void oversizedCustomArrayExhaustsHostDataBudget() {
    // Above the per-array element cap the contract path rejects with the same code as DataArray.
    var oversized = new PlainOwnedArray(new Object[1_000_001]);
    assertEquals(
        CelException.Code.RESOURCE_EXHAUSTED,
        assertThrows(CelException.class, () -> DataValues.from(oversized)).code());
    var oversizedBorrowed = new PlainBorrowedArray(new Object[1_000_001]);
    assertEquals(
        CelException.Code.RESOURCE_EXHAUSTED,
        assertThrows(CelException.class, () -> DataValues.from(oversizedBorrowed)).code());
  }
}
