package dev.trufflecel;

import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.AbstractMap;
import java.util.AbstractSet;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.graalvm.polyglot.Context;
import org.graalvm.polyglot.HostAccess;
import org.graalvm.polyglot.PolyglotException;
import org.junit.Test;

/**
 * Regression coverage for {@code Scope.writeMember} leaking host iterator {@link RuntimeException}s
 * past the interop boundary as CEL guest internal errors.
 *
 * <p>{@link dev.trufflecel.GuestValue#unwrap} structurally snapshots raw host containers ({@link
 * Map}, {@link Iterable}, arrays) by plain Java iteration under the exported {@code writeMember}
 * message. Before the fix, {@code writeMember} only caught {@code InteropException | CelException},
 * so a {@link RuntimeException} thrown while iterating a host container (a {@code
 * ConcurrentModificationException} on a live map, or a failing custom {@link Iterable}) escaped the
 * language boundary uncaught and the polyglot engine classified it as a {@link
 * PolyglotException#isGuestException() guest} {@link PolyglotException#isInternalError() internal
 * error} of the {@code cel} language, instead of the documented rejection contract ({@link
 * IllegalArgumentException} from {@code bindings.putMember}, with the write not applied). {@link
 * IllegalArgumentException} and {@link PolyglotException} are sibling {@link RuntimeException}
 * types, so asserting that {@code putMember} throws {@link IllegalArgumentException} also proves it
 * is not a misclassified guest-internal {@link PolyglotException}.
 */
public class WriteMemberLeakReproTest {

  /**
   * A raw host {@link Map} whose {@code entrySet()} iterator throws the supplied exception when the
   * entries are iterated (mirroring a {@code ConcurrentModificationException} or failing custom
   * map). {@code toString()} is overridden so the polyglot error-message rendering does not trigger
   * a second failure of its own.
   */
  private static Map<Object, Object> mapWithThrowingIteration(RuntimeException toThrow) {
    return new AbstractMap<>() {
      @Override
      public Set<Entry<Object, Object>> entrySet() {
        return new AbstractSet<>() {
          @Override
          public Iterator<Entry<Object, Object>> iterator() {
            throw toThrow;
          }

          @Override
          public int size() {
            return 1;
          }
        };
      }

      @Override
      public String toString() {
        return "[throwing map]";
      }
    };
  }

  /** A raw host {@link Iterable} whose {@code iterator()} throws the supplied exception. */
  private static Iterable<Object> iterableWithThrowingIterator(RuntimeException toThrow) {
    return () -> {
      throw toThrow;
    };
  }

  private static Context.Builder builder(boolean allAccess) {
    var builder = Context.newBuilder("cel").option("engine.WarnInterpreterOnly", "false");
    if (allAccess) builder.allowHostAccess(HostAccess.ALL);
    return builder;
  }

  /**
   * A raw host Map whose entry iteration throws must surface from {@code bindings.putMember} as an
   * {@link IllegalArgumentException} (the documented rejection contract), not a misclassified guest
   * internal-error {@link PolyglotException}, and must not be stored. The context remains usable
   * afterwards. Exercised under both default and unrestricted host access.
   */
  @Test
  public void throwingHostMapIsRejectedAsIllegalArgumentException() {
    for (boolean allAccess : List.of(true, false)) {
      try (Context context = builder(allAccess).build()) {
        var bindings = context.getBindings("cel");
        assertThrows(
            IllegalArgumentException.class,
            () ->
                bindings.putMember(
                    "x", mapWithThrowingIteration(new IllegalStateException("boom entrySet"))));
        assertFalse(bindings.hasMember("x"));
        // The context remains usable after a rejected binding.
        bindings.putMember("ok", 1);
        assertEquals(2, context.eval("cel", "ok+1").asInt());
      }
    }
  }

  /**
   * A raw host Iterable whose {@code iterator()} throws must surface from {@code
   * bindings.putMember} as an {@link IllegalArgumentException}, not a guest internal-error {@link
   * PolyglotException}, and must not be stored. Exercised under both access modes.
   */
  @Test
  public void throwingHostIterableIsRejectedAsIllegalArgumentException() {
    for (boolean allAccess : List.of(true, false)) {
      try (Context context = builder(allAccess).build()) {
        var bindings = context.getBindings("cel");
        assertThrows(
            IllegalArgumentException.class,
            () ->
                bindings.putMember(
                    "x", iterableWithThrowingIterator(new IllegalStateException("boom iterable"))));
        assertFalse(bindings.hasMember("x"));
        bindings.putMember("ok", new ArrayList<>(List.of("a", "b")));
        assertEquals(2, context.eval("cel", "size(ok)").asInt());
      }
    }
  }

  /**
   * A {@link java.util.ConcurrentModificationException} &mdash; the realistic trigger when binding
   * a map mutated by another thread during the snapshot &mdash; is normalized to the rejection
   * contract rather than a guest internal error.
   */
  @Test
  public void concurrentModificationDuringMapSnapshotIsRejected() {
    try (Context context = builder(false).build()) {
      var bindings = context.getBindings("cel");
      assertThrows(
          IllegalArgumentException.class,
          () ->
              bindings.putMember(
                  "x",
                  mapWithThrowingIteration(
                      new java.util.ConcurrentModificationException("cme entrySet"))));
      assertFalse(bindings.hasMember("x"));
      bindings.putMember("ok", 5);
      assertEquals(6, context.eval("cel", "ok+1").asInt());
    }
  }

  /**
   * A throwing container nested inside an otherwise valid map is rejected the same way: the whole
   * binding is rejected and not stored.
   */
  @Test
  public void nestedThrowingContainerIsRejected() {
    try (Context context = builder(false).build()) {
      var bindings = context.getBindings("cel");
      var outer = new LinkedHashMap<Object, Object>();
      outer.put("good", 1L);
      outer.put("bad", iterableWithThrowingIterator(new IllegalStateException("boom nested")));
      assertThrows(IllegalArgumentException.class, () -> bindings.putMember("x", outer));
      assertFalse(bindings.hasMember("x"));
    }
  }

  /**
   * Confirms the happy path still works after the fix: well-formed raw host Map/Iterable bind as
   * proper CEL values with their elements intact, under both default and unrestricted host access.
   */
  @Test
  public void wellFormedContainersStillBind() {
    for (boolean allAccess : List.of(true, false)) {
      try (Context context = builder(allAccess).build()) {
        var bindings = context.getBindings("cel");
        var map = new LinkedHashMap<Object, Object>();
        map.put("a", "b");
        map.put("n", 42L);
        bindings.putMember("m", map);
        assertTrue(context.eval("cel", "type(m) == map").asBoolean());
        assertEquals("b", context.eval("cel", "m.a").asString());
        assertEquals(42L, context.eval("cel", "m.n").asLong());
        bindings.putMember("lst", new ArrayList<>(List.of("a", "bb")));
        assertTrue(context.eval("cel", "type(lst) == list").asBoolean());
        assertEquals(2, context.eval("cel", "size(lst)").asInt());
      }
    }
  }

  /** Control: a known unsupported type (BigDecimal) is rejected as IllegalArgumentException. */
  @Test
  public void unsupportedTypeControlStillRejected() {
    try (Context context = builder(false).build()) {
      var bindings = context.getBindings("cel");
      assertThrows(
          IllegalArgumentException.class,
          () -> bindings.putMember("x", new java.math.BigDecimal("1.5")));
      assertFalse(bindings.hasMember("x"));
    }
  }

  /**
   * Before the fix, a leaking {@link RuntimeException} was classified as a guest internal error. A
   * genuine guest exception (division by zero) is a guest exception but never an internal error; a
   * binding rejection surfaces as {@link IllegalArgumentException} (a sibling of {@link
   * PolyglotException}, not a guest internal error), re-asserting that an internal-error
   * classification is anomalous for a binding write.
   */
  @Test
  public void bindingRejectionIsNotAGuestInternalError() {
    try (Context context = builder(false).build()) {
      var bindings = context.getBindings("cel");
      assertThrows(
          IllegalArgumentException.class,
          () ->
              bindings.putMember(
                  "x", mapWithThrowingIteration(new IllegalStateException("boom entrySet"))));
      assertFalse(bindings.hasMember("x"));
      var divideByZero = assertThrows(PolyglotException.class, () -> context.eval("cel", "1/0"));
      assertTrue(divideByZero.isGuestException());
      assertFalse(divideByZero.isInternalError());
    }
  }
}
