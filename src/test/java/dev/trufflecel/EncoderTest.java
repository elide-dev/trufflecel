package dev.trufflecel;

import static org.junit.Assert.*;

import java.io.IOException;
import java.io.StringWriter;
import java.io.Writer;
import java.util.*;
import org.jspecify.annotations.Nullable;
import org.junit.Test;

public final class EncoderTest {
  private static @Nullable Object eval(String source) {
    return Cel.compile(source).evaluate();
  }

  private static void yes(String source) {
    assertEquals(source, true, eval(source));
  }

  @Test
  public void outputFailuresRetainTheirCause() {
    for (String phase : List.of("write", "flush", "close")) {
      var failure = new IOException("failure during " + phase);
      Writer destination =
          new Writer() {
            @Override
            public void write(char[] chars, int offset, int count) throws IOException {
              if (phase.equals("write")) throw failure;
            }

            @Override
            public void flush() throws IOException {
              if (phase.equals("flush")) throw failure;
            }

            @Override
            public void close() throws IOException {
              if (phase.equals("close")) throw failure;
            }
          };
      var context = new EvalContext(Cel.newBuilder().build(), Map.of());
      Map<String, Object> value = Map.of("value", List.of(1L, true));
      var error =
          assertThrows(
              IllegalArgumentException.class,
              () -> EncoderFunctions.writeJson(value, destination, context));
      assertSame(phase, failure, error.getCause());
    }
  }

  @Test
  public void outputBudgetIsChargedBeforeTheDestinationReceivesCharacters() {
    var context = new EvalContext(Cel.newBuilder().evaluationBudget(1).build(), Map.of());
    var destination = new StringWriter();
    var error =
        assertThrows(
            CelException.class, () -> EncoderFunctions.writeJson("abc", destination, context));
    assertEquals(CelException.Code.RESOURCE_EXHAUSTED, error.code());
    // Only the opening quote fits. The string contents must never reach the destination.
    assertEquals("\"", destination.toString());
  }

  @Test
  public void jsonAndYamlDataAndTypedParsing() {
    for (String format : List.of("json", "yaml")) {
      yes(format + ".parse('null').value() == null");
      yes(format + ".parse('true').value()");
      yes(format + ".parse('false', bool).value() == false");
      yes(format + ".parse('123').value() == 123");
      yes(format + ".parse('18446744073709551615').value() == 18446744073709551615u");
      yes(format + ".parse('1.5').value() == 1.5");
      yes(format + ".parse('123', double).value() == 123.0");
      yes(format + ".parse('123', uint).value() == 123u");
      yes(format + ".parse('123', int).value() == 123");
      yes(
          format
              + ".parse('"
              + (format.equals("json") ? "\\\"a\\\"" : "a")
              + "', string).value() == 'a'");
      yes(format + ".parse('[1,2]', list).value() == [1,2]");
      yes(format + ".parse('{\"a\":1}', map).value() == {'a':1}");
      yes(format + ".parse('null', null_type).value() == null");
      yes(format + ".parse('\"YQ==\"', bytes).value() == b'a'");
      yes(
          format
              + ".parse('\"2020-01-01T00:00:00Z\"', google.protobuf.Timestamp).value() == timestamp('2020-01-01T00:00:00Z')");
      yes(format + ".parse('\"1s\"', google.protobuf.Duration).value() == duration('1s')");
      yes(
          format
              + ".parse("
              + format
              + ".encode([null, true, 1, 2u, 1.5, 'a'])).value() == [null, true, 1, 2u, 1.5, 'a']");
      for (String invalid : List.of("", "[", "{a", "1 2", "NaN", "Infinity")) {
        if (format.equals("json") || !Set.of("1 2", "NaN", "Infinity").contains(invalid))
          yes("!" + format + ".parse('" + invalid + "', int).hasValue()");
      }
      yes("!" + format + ".parse('true', int).hasValue()");
      yes("!" + format + ".parse('18446744073709551615', int).hasValue()");
      yes("!" + format + ".parse('1e99999').hasValue()");
      yes("!" + format + ".parse('{\"a\":1,\"a\":2}').hasValue()");
    }
    yes("json.encode(9007199254740992) == '\"9007199254740992\"'");
    yes("json.encode(18446744073709551615u) == '\"18446744073709551615\"'");
    yes("json.encode(-9223372036854775808) == '\"-9223372036854775808\"'");
    yes("json.encode(b'a') == '\"YQ==\"'");
    yes("json.encode({'a':1, 'b':2}) == '{\"a\":1,\"b\":2}'");
    yes("json.encode({1: true, 2u: false}) == '{\"1\":true,\"2\":false}'");
    yes("yaml.parse('a: 1\\nb: [true, false]').value() == {'a':1, 'b':[true,false]}");
    yes("yaml.parse('1: true').value() == {'1':true}");
    assertEquals(
        CelException.Code.RESOURCE_EXHAUSTED,
        assertThrows(CelException.class, () -> eval("yaml.parse('a: &a [*a]')")).code());
    yes("!yaml.parse('---\\na\\n---\\nb').hasValue()");
    yes("!yaml.parse('!!java/object:java.lang.Runtime {}').hasValue()");
  }

  @Test
  public void encodersRejectTypesAndBoundWork() {
    for (String source :
        List.of(
            "json.encode(double('NaN'))",
            "json.encode(double('Infinity'))",
            "json.encode(optional.none())",
            "json.encode({1:1, '1':2})",
            "json.encode({b'a':1})")) assertThrows(source, CelException.class, () -> eval(source));
    for (String source :
        List.of(
            "json.parse(1)",
            "json.parse('{}', 1)",
            "json.encode()",
            "yaml.parse()",
            "yaml.encode(1,2)"))
      assertThrows(source, CelException.class, () -> Cel.compile(source));
    var env = Cel.newBuilder().maxDepth(8).inferVariables(true).build();
    for (String format : List.of("json", "yaml")) {
      var program = env.compile(format + ".parse(s)");
      assertEquals(
          CelException.Code.RESOURCE_EXHAUSTED,
          assertThrows(
                  CelException.class,
                  () -> program.evaluate(Map.of("s", "[".repeat(20) + "1" + "]".repeat(20))))
              .code());
      var limited = Cel.newBuilder().evaluationBudget(10).build();
      assertEquals(
          CelException.Code.RESOURCE_EXHAUSTED,
          assertThrows(
                  CelException.class,
                  () -> limited.compile(format + ".encode('abcdefghijklmnop')").evaluate())
              .code());
    }
  }

  @Test
  public void jsonDeepNestingIsResourceExhaustedNotNone() {
    var env = Cel.newBuilder().maxDepth(512).inferVariables(true).build();
    // Depths within maxDepth(512) — including the 101..maxDepth range that previously failed
    // with "host data limit exceeded" — must parse successfully.
    for (int depth : List.of(50, 100, 101, 256, 300, 511, 512)) {
      for (String format : List.of("json", "yaml")) {
        var program = env.compile(format + ".parse(s).hasValue()");
        var input = "[".repeat(depth) + "1" + "]".repeat(depth);
        assertEquals("depth " + depth + ", " + format, true, program.evaluate(Map.of("s", input)));
      }
    }
    // Depths exceeding maxDepth raise RESOURCE_EXHAUSTED via the encoder's own depth check.
    for (String format : List.of("json", "yaml")) {
      var program = env.compile(format + ".parse(s)");
      var input = "[".repeat(513) + "1" + "]".repeat(513);
      assertEquals(
          "over maxDepth(512), " + format,
          CelException.Code.RESOURCE_EXHAUSTED,
          assertThrows(CelException.class, () -> program.evaluate(Map.of("s", input))).code());
    }
    // Default maxDepth(256): depths in 101..256 parse (previously dead range);
    // depth 300 exceeds the limit and raises RESOURCE_EXHAUSTED.
    var defaults = Cel.newBuilder().inferVariables(true).build();
    for (int depth : List.of(100, 101, 256)) {
      for (String format : List.of("json", "yaml")) {
        var program = defaults.compile(format + ".parse(s).hasValue()");
        var input = "[".repeat(depth) + "1" + "]".repeat(depth);
        assertEquals(
            "defaults depth " + depth + ", " + format, true, program.evaluate(Map.of("s", input)));
      }
    }
    for (String format : List.of("json", "yaml")) {
      var program = defaults.compile(format + ".parse(s)");
      var input = "[".repeat(300) + "1" + "]".repeat(300);
      assertEquals(
          "defaults over, " + format,
          CelException.Code.RESOURCE_EXHAUSTED,
          assertThrows(CelException.class, () -> program.evaluate(Map.of("s", input))).code());
    }
  }

  @Test
  public void dynamicTypesObjectsAndMalformedValues() {
    var type =
        new ObjectType() {
          @Override
          public String name() {
            return "Record";
          }

          @Override
          public Map<String, CelType> fields() {
            return Map.of("count", CelType.INT, "absent", CelType.INT);
          }

          @Override
          public Object construct(Map<String, Object> values) {
            return new FieldRecord(values);
          }

          @Override
          public boolean accepts(Object value) {
            return value instanceof FieldRecord;
          }

          @Override
          public boolean has(Object value, String name) {
            return ((FieldRecord) value).fields().containsKey(name);
          }

          @Override
          public Object get(Object value, String name) {
            return ((FieldRecord) value).fields().getOrDefault(name, 0L);
          }
        };
    var env =
        Cel.newBuilder().objectType(type).inferVariables(true).evaluationBudget(30_000_000).build();
    assertEquals(
        true, env.compile("json.parse('{\"count\":1}', Record).value().count == 1").evaluate());
    assertEquals(true, env.compile("!json.parse('{\"unknown\":1}', Record).hasValue()").evaluate());
    assertEquals(true, env.compile("!json.parse('true', Record).hasValue()").evaluate());
    assertEquals(
        "{\"count\":1}",
        env.compile("json.encode(r)").evaluate(Map.of("r", new FieldRecord(Map.of("count", 1L)))));
    assertEquals(
        "{}", env.compile("json.encode(r)").evaluate(Map.of("r", new FieldRecord(Map.of()))));
    var encode = env.compile("json.encode(r)");
    Map<String, Object> opaque = Map.of("r", new Object());
    assertThrows(CelException.class, () -> encode.evaluate(opaque));
    Map<String, Object> bytesKeyed = Map.of("r", Map.of(new Bytes(new byte[] {1}), 1L));
    assertThrows(CelException.class, () -> encode.evaluate(bytesKeyed));
    assertEquals("{\"true\":1}", env.compile("json.encode({true:1})").evaluate());
    for (String source :
        List.of("json.encode(timestamp('2020-01-01T00:00:00Z'))", "json.encode(duration('-1.5s'))"))
      assertTrue(eval(source) instanceof String);
    var parse = env.compile("json.parse(s, t)");
    for (var test :
        List.of(
            Map.entry("1", CelType.UINT),
            Map.entry("18446744073709551615", CelType.DOUBLE),
            Map.entry("18446744073709551615", CelType.INT),
            Map.entry("1.5", CelType.INT),
            Map.entry("-1", CelType.UINT),
            Map.entry("\"bad\"", CelType.TIMESTAMP),
            Map.entry("true", CelType.UINT),
            Map.entry("true", CelType.DOUBLE),
            Map.entry("1", CelType.BYTES),
            Map.entry("1", CelType.TIMESTAMP),
            Map.entry("1", CelType.DURATION),
            Map.entry("true", CelType.list(CelType.INT)),
            Map.entry("true", CelType.map(CelType.STRING, CelType.INT)),
            Map.entry("[1,2]", CelType.list(CelType.UINT)),
            Map.entry("{\"a\":1}", CelType.map(CelType.STRING, CelType.DOUBLE)))) {
      assertTrue(
          parse.evaluate(Map.of("s", test.getKey(), "t", test.getValue()))
              instanceof OptionalValue);
    }
    for (String text : List.of("[1,]", "true false", "{\"a\":1} {}", "1e99999", "null null", " "))
      assertEquals(OptionalValue.none(), env.compile("json.parse(s)").evaluate(Map.of("s", text)));
    for (String text :
        List.of("null: a", "? [a]\n: b", "!!set {a: null}", "1: a\n'1': b", "true: 1"))
      assertTrue(env.compile("yaml.parse(s)").evaluate(Map.of("s", text)) instanceof OptionalValue);
    assertEquals(
        CelException.Code.RESOURCE_EXHAUSTED,
        assertThrows(
                CelException.class,
                () ->
                    env.compile("json.parse(s)")
                        .evaluate(Map.of("s", " ".repeat(10 * 1024 * 1024 + 1))))
            .code());
    assertEquals(
        CelException.Code.RESOURCE_EXHAUSTED,
        assertThrows(
                CelException.class,
                () ->
                    Cel.newBuilder()
                        .maxDepth(2)
                        .inferVariables(true)
                        .build()
                        .compile("json.encode(x)")
                        .evaluate(Map.of("x", List.of(List.of(List.of(1))))))
            .code());
  }

  @Test
  public void yamlEncodeLargePayloadSucceedsUnderHighBudget() {
    var env = Cel.newBuilder().evaluationBudget(500_000_000L).inferVariables(true).build();
    var large = "a".repeat(3_500_000);
    var jsonResult = env.compile("json.encode(x)").evaluate(Map.of("x", large));
    assertEquals("\"" + large + "\"", jsonResult);
    var yamlResult = env.compile("yaml.encode(x)").evaluate(Map.of("x", large));
    assertTrue(yamlResult instanceof String);
    assertEquals(large, env.compile("yaml.parse(s).value()").evaluate(Map.of("s", yamlResult)));
  }

  @Test
  public void yamlEncodeLargeListPayloadSucceedsUnderHighBudget() {
    var env = Cel.newBuilder().evaluationBudget(500_000_000L).inferVariables(true).build();
    var items = new ArrayList<String>(500_000);
    for (int i = 0; i < 500_000; i++) items.add("a");
    var yamlResult = env.compile("yaml.encode(xs)").evaluate(Map.of("xs", items));
    assertTrue(yamlResult instanceof String);
    assertEquals(items, env.compile("yaml.parse(s).value()").evaluate(Map.of("s", yamlResult)));
  }

  @Test
  public void yamlEncodeConvertsEngineExceptionToResourceExhausted() {
    // A C1 control character (U+0080) is emitted raw by the JSON writer but rejected by
    // snakeyaml-engine's reader, so the encode path must translate the engine exception
    // into a catchable CEL error instead of letting a RuntimeException escape.
    var env = Cel.newBuilder().inferVariables(true).build();
    var encode = env.compile("yaml.encode(s)");
    Map<String, Object> bindings = Map.of("s", "\u0080");
    var error = assertThrows(CelException.class, () -> encode.evaluate(bindings));
    assertEquals(CelException.Code.RESOURCE_EXHAUSTED, error.code());
  }

  private record FieldRecord(Map<String, Object> fields) {}
}
