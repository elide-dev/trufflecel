package dev.trufflecel;

import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.List;
import java.util.Map;
import org.graalvm.polyglot.Context;
import org.graalvm.polyglot.HostAccess;
import org.junit.Test;

/**
 * Regression coverage for polyglot binding of engine output records. Before the fix, {@code
 * GuestValue.unwrap} recognized host data containers ({@link Map}, {@link Iterable}, arrays, {@code
 * byte[]}) but not the engine's own output records ({@link OptionalValue}, {@link Unknown}, {@link
 * UInt}), so binding a {@code Program.evaluate} result via {@code
 * context.getBindings("cel").putMember(...)} threw an undiagnostic {@code IllegalArgumentException}
 * &mdash; the same record that round-trips fine through {@code Program.evaluate(Map)}.
 *
 * <p>The fix extends {@code GuestValue.unwrap} to recognize these types and convert them through
 * {@code Values.in}, mirroring the Map-based binding path. These tests confirm both surfaces accept
 * the engine's own result type equivalently, under default (restrictive) and {@code
 * allowAllAccess(true)} host access, and that genuinely unsupported host types are still rejected.
 */
public class EngineResultPolyglotBindingTest {

  private static Context.Builder builder(boolean allAccess) {
    var builder = Context.newBuilder("cel").option("engine.WarnInterpreterOnly", "false");
    if (allAccess) builder.allowHostAccess(HostAccess.ALL);
    return builder;
  }

  @Test
  public void optionalValueScalarBindsViaPutMember() {
    for (boolean allAccess : List.of(true, false)) {
      try (Context context = builder(allAccess).build()) {
        Object result = Cel.compile("optional.of(1)").evaluate();
        assertTrue(result instanceof OptionalValue);
        var bindings = context.getBindings("cel");
        bindings.putMember("x", result);
        assertTrue(context.eval("cel", "x == optional.of(1)").asBoolean());
        assertTrue(context.eval("cel", "x.hasValue()").asBoolean());
        assertEquals(1L, context.eval("cel", "x.value()").asLong());
      }
    }
  }

  @Test
  public void optionalValueOfNullPayloadBindsViaPutMember() {
    for (boolean allAccess : List.of(true, false)) {
      try (Context context = builder(allAccess).build()) {
        Object result = Cel.compile("optional.of(null)").evaluate();
        assertTrue(result instanceof OptionalValue);
        assertNotNull(result);
        assertNull(((OptionalValue) result).value());
        var bindings = context.getBindings("cel");
        bindings.putMember("x", result);
        assertTrue(context.eval("cel", "x == optional.of(null)").asBoolean());
        assertTrue(context.eval("cel", "x.hasValue()").asBoolean());
        assertTrue(context.eval("cel", "x.value() == null").asBoolean());
      }
    }
  }

  @Test
  public void optionalValueOfBytesPayloadBindsViaPutMember() {
    for (boolean allAccess : List.of(true, false)) {
      try (Context context = builder(allAccess).build()) {
        Object result = Cel.compile("optional.of(b'abc')").evaluate();
        assertTrue(result instanceof OptionalValue);
        assertNotNull(result);
        assertTrue(((OptionalValue) result).value() instanceof byte[]);
        var bindings = context.getBindings("cel");
        bindings.putMember("x", result);
        assertTrue(context.eval("cel", "x == optional.of(b'abc')").asBoolean());
      }
    }
  }

  @Test
  public void absentOptionalBindsViaPutMember() {
    for (boolean allAccess : List.of(true, false)) {
      try (Context context = builder(allAccess).build()) {
        Object result = Cel.compile("optional.none()").evaluate();
        assertTrue(result instanceof OptionalValue);
        assertNotNull(result);
        assertFalse(((OptionalValue) result).present());
        var bindings = context.getBindings("cel");
        bindings.putMember("x", result);
        assertTrue(context.eval("cel", "x == optional.none()").asBoolean());
        assertFalse(context.eval("cel", "x.hasValue()").asBoolean());
      }
    }
  }

  @Test
  public void optionalValueNestedInMapBindsViaPutMember() {
    for (boolean allAccess : List.of(true, false)) {
      try (Context context = builder(allAccess).build()) {
        Object result = Cel.compile("optional.of(1)").evaluate();
        var bindings = context.getBindings("cel");
        bindings.putMember("m", Map.of("o", result));
        assertTrue(context.eval("cel", "m.o == optional.of(1)").asBoolean());
      }
    }
  }

  @Test
  public void uintResultBindsViaPutMember() {
    for (boolean allAccess : List.of(true, false)) {
      try (Context context = builder(allAccess).build()) {
        Object result = Cel.compile("42u").evaluate();
        assertTrue(result instanceof UInt);
        var bindings = context.getBindings("cel");
        bindings.putMember("x", result);
        assertTrue(context.eval("cel", "x == 42u").asBoolean());
        assertTrue(context.eval("cel", "type(x) == uint").asBoolean());
        assertEquals(42L, context.eval("cel", "x").asLong());
      }
    }
  }

  @Test
  public void unknownResultBindsViaPutMemberWithoutThrowing() {
    for (boolean allAccess : List.of(true, false)) {
      try (Context context = builder(allAccess).build()) {
        var bindings = context.getBindings("cel");
        bindings.putMember("u", Unknown.of("attr"));
        // Context remains usable after binding an unknown.
        assertEquals(2, context.eval("cel", "1+1").asInt());
      }
    }
  }

  @Test
  public void polyglotPathMatchesMapPathForOptionalValue() {
    Object result = Cel.compile("optional.of(1)").evaluate();
    // Map path (known to work).
    assertEquals(true, Cel.compile("x == optional.of(1)").evaluate(Map.of("x", result)));
    // Polyglot path (the bug: previously threw).
    try (Context context = builder(false).build()) {
      var bindings = context.getBindings("cel");
      bindings.putMember("x", result);
      assertEquals(true, context.eval("cel", "x == optional.of(1)").asBoolean());
    }
  }

  @Test
  public void genuinelyUnsupportedTypesStillRejected() {
    for (boolean allAccess : List.of(true, false)) {
      try (Context context = builder(allAccess).build()) {
        var bindings = context.getBindings("cel");
        var bd = new java.math.BigDecimal("1.5");
        var ld = java.time.LocalDate.of(2020, 1, 1);
        assertThrows(IllegalArgumentException.class, () -> bindings.putMember("bd", bd));
        assertThrows(IllegalArgumentException.class, () -> bindings.putMember("ld", ld));
        assertFalse(bindings.hasMember("bd"));
        assertFalse(bindings.hasMember("ld"));
        // Subsequent valid binding still works after rejected ones.
        bindings.putMember("ok", 1);
        assertEquals(2, context.eval("cel", "ok+1").asInt());
      }
    }
  }

  @Test
  public void opaqueHostObjectStillRejectedUnderRestrictiveAccess() {
    try (Context context = builder(false).build()) {
      var bindings = context.getBindings("cel");
      var opaque = new Object();
      assertThrows(IllegalArgumentException.class, () -> bindings.putMember("o", opaque));
      assertFalse(bindings.hasMember("o"));
    }
  }
}
