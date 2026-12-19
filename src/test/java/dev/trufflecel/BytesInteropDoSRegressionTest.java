package dev.trufflecel;

import static org.junit.Assert.*;
import com.oracle.truffle.api.interop.*;
import org.junit.Test;

/**
 * Regression tests for the quadratic interop element-read path on CEL {@code bytes} values.
 *
 * <p>{@link GuestValue} is the interop adapter that advertises a CEL {@code bytes} value ({@link
 * Bytes}) as an interop array, so a host iterates it element-by-element through {@link
 * InteropLibrary#readArrayElement(Object, long)}. Pre-fix, every element read called {@link
 * Bytes#toByteArray()}, which defensively clones the entire backing {@code byte[]} on each call, so
 * an element-wise pass over an n-byte value performed n full-array clones: O(n²) time and O(n)
 * full-size allocations, with no size limit or evaluation-budget charge (interop element reads run
 * outside CEL evaluation). A host iterating a few-MiB {@code bytes} value could pin the embedding
 * thread for minutes-to-hours per pass and churn gigabytes of garbage per read.
 *
 * <p>Post-fix, the read uses the existing package-private zero-copy accessor {@link
 * Bytes#arrayForRead()} and returns a single {@code long}; the backing array is never exposed
 * across the interop boundary, preserving {@link Bytes}'s copy-in/copy-out immutability contract.
 * Each element read is now O(1).
 *
 * <p>The quadratic cost is only reliably observable with the JIT disabled ({@code -Xint}): under
 * default JIT flags C2 escape analysis may speculatively eliminate the per-read clone (the bug
 * report measured bimodal results), but this is not a sound defense — the call crosses the
 * polyglot/interop boundary ({@code @TruffleBoundary}) and each read semantically performs an O(n)
 * allocation and copy. This test target therefore runs under {@code -Xint}, where pre-fix a full
 * element-wise pass over a 512 KiB value takes on the order of a minute (n full-array clones) while
 * post-fix it completes in a few seconds (O(1) per read).
 */
// jspecify is not yet a dependency (dev.trufflecel is not @NullMarked package-by-package;
// see docs/TRUFFLECHECK_BASELINE.md), so this top-level test class is not @NullMarked.
@SuppressWarnings("RequireExplicitNullMarking")
public class BytesInteropDoSRegressionTest {

  /**
   * A full element-wise interop read of a large {@code bytes} value must be O(n), not O(n²).
   *
   * <p>Pre-fix (with {@code -Xint}, which prevents JIT elimination of the per-read clone), a 512
   * KiB pass takes on the order of a minute (n full-array clones); post-fix it completes in
   * seconds. The bound below is chosen with generous headroom on both sides: post-fix the pass is
   * far below it (O(1) per read), while pre-fix the quadratic pass is far above it. The returned
   * unsigned byte values are also summed and checked against the source array, so this test also
   * guards correctness of the whole pass.
   */
  @Test
  public void readArrayElementIsLinearNotQuadratic() throws Exception {
    int n = 1 << 19; // 512 KiB
    byte[] data = new byte[n];
    for (int i = 0; i < n; i++) data[i] = (byte) i;
    Object bytes = GuestValue.wrap(new Bytes(data));
    InteropLibrary lib = InteropLibrary.getUncached();
    assertTrue(lib.hasArrayElements(bytes));
    assertEquals(n, lib.getArraySize(bytes));
    long start = System.currentTimeMillis();
    long sum = 0;
    for (int i = 0; i < n; i++) sum += (Long) lib.readArrayElement(bytes, i);
    long elapsed = System.currentTimeMillis() - start;
    // Correctness: readArrayElement returns (data_internal[i] & 0xff); the constructor cloned
    // data, so each returned value equals (data[i] & 0xff).
    long expected = 0;
    for (int i = 0; i < n; i++) expected += data[i] & 255;
    assertEquals(expected, sum);
    assertTrue("Expected linear-time element read pass; was " + elapsed + "ms", elapsed < 20_000);
  }

  /**
   * Each interop element read of a {@code bytes} value returns the unsigned byte value (0–255) as a
   * {@code long}, including the boundary values 0 and 255, and agrees with the public {@link
   * Bytes#toByteArray()} defensive-copy API. Index bounds are enforced on the read path.
   */
  @Test
  public void readArrayElementReturnsUnsignedBytesAndEnforcesBounds() throws Exception {
    var src = new byte[] {0, (byte) 255, 1, (byte) 128};
    Object bytes = GuestValue.wrap(new Bytes(src));
    InteropLibrary lib = InteropLibrary.getUncached();
    assertEquals(0L, lib.readArrayElement(bytes, 0));
    assertEquals(255L, lib.readArrayElement(bytes, 1));
    assertEquals(1L, lib.readArrayElement(bytes, 2));
    assertEquals(128L, lib.readArrayElement(bytes, 3));
    // The interop read path agrees with the public defensive-copy view.
    byte[] viaPublic = new Bytes(src).toByteArray();
    for (int i = 0; i < src.length; i++)
      assertEquals((long) (viaPublic[i] & 255), lib.readArrayElement(bytes, i));
    assertFalse(lib.isArrayElementReadable(bytes, 4));
    assertFalse(lib.isArrayElementReadable(bytes, -1));
    assertThrows(InvalidArrayIndexException.class, () -> lib.readArrayElement(bytes, 4));
    assertThrows(InvalidArrayIndexException.class, () -> lib.readArrayElement(bytes, -1));
  }

  /**
   * The interop element-read path must not expose the backing array: values returned are
   * independent {@code long} scalars, and mutating the source {@code byte[]} after constructing
   * {@link Bytes} does not change subsequent reads. The constructor's defensive copy and the
   * read-only use of {@code arrayForRead()} both preserve {@link Bytes}'s immutability contract.
   */
  @Test
  public void readArrayElementDoesNotExposeMutableBackingArray() throws Exception {
    byte[] data = {1, 2, 3};
    Object bytes = GuestValue.wrap(new Bytes(data));
    InteropLibrary lib = InteropLibrary.getUncached();
    // Mutate the source array after construction; reads must be unaffected (defensive copy).
    data[0] = 99;
    data[1] = 100;
    data[2] = 101;
    assertEquals(1L, lib.readArrayElement(bytes, 0));
    assertEquals(2L, lib.readArrayElement(bytes, 1));
    assertEquals(3L, lib.readArrayElement(bytes, 2));
    long sum = 0;
    for (int i = 0; i < 3; i++) sum += (Long) lib.readArrayElement(bytes, i);
    assertEquals(6L, sum);
  }

  /**
   * An empty {@code bytes} value advertises zero array elements and rejects every index, matching
   * the sibling {@code hasArrayElements}/{@code getArraySize} messages.
   */
  @Test
  public void emptyBytesHasNoReadableElements() throws Exception {
    Object bytes = GuestValue.wrap(new Bytes(new byte[0]));
    InteropLibrary lib = InteropLibrary.getUncached();
    assertTrue(lib.hasArrayElements(bytes));
    assertEquals(0L, lib.getArraySize(bytes));
    assertFalse(lib.isArrayElementReadable(bytes, 0));
    assertThrows(InvalidArrayIndexException.class, () -> lib.readArrayElement(bytes, 0));
  }
}
