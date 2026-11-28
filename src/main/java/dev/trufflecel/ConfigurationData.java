package dev.trufflecel;

import java.util.*;
import java.io.StringWriter;
import org.jspecify.annotations.Nullable;
import org.snakeyaml.engine.v2.api.Dump;
import org.snakeyaml.engine.v2.api.DumpSettings;
import org.snakeyaml.engine.v2.api.Load;
import org.snakeyaml.engine.v2.api.LoadSettings;
import org.snakeyaml.engine.v2.api.StreamDataWriter;
import org.snakeyaml.engine.v2.api.lowlevel.Compose;
import org.snakeyaml.engine.v2.common.ScalarStyle;
import org.snakeyaml.engine.v2.nodes.*;

/** Shared bounded, data-only YAML handling for host configuration tools. */
final class ConfigurationData {
  private static final Environment ENVIRONMENT =
      Cel.newBuilder().maxDepth(64).evaluationBudget(1_000_000).build();

  private ConfigurationData() {}

  static Map<String, Object> read(String yaml) {
    Objects.requireNonNull(yaml);
    if (yaml.length() > 1_000_000)
      throw new IllegalArgumentException("configuration exceeds text limit");
    var parsed =
        (OptionalValue) EncoderFunctions.apply("yaml.parse", new Object[] {yaml}, context());
    if (!parsed.present()) throw new IllegalArgumentException("invalid YAML configuration");
    return object(parsed.value());
  }

  static String write(Map<String, Object> value) {
    var context = context();
    var json = new StringWriter();
    // Configuration integers are exact int64 values, not protobuf JSON string values.
    EncoderFunctions.writeJson(value, json, context);
    Object data = new Load(LoadSettings.builder().build()).loadFromString(json.toString());
    var output = new StringBuilder();
    new Dump(DumpSettings.builder().build())
        .dump(
            data,
            new StreamDataWriter() {
              @Override
              public void write(String text) {
                write(text, 0, text.length());
              }

              @Override
              public void write(String text, int offset, int length) {
                context.charge(length);
                output.append(text, offset, offset + length);
              }
            });
    return output.toString();
  }

  /**
   * A policy expression and, for each UTF-16 index of {@code text} plus its end, the policy
   * document index that produced it; {@code offsets} is null for expressions without a document.
   */
  record Expression(String text, int @Nullable [] offsets) {}

  /** Preserve expression block scalars before YAML folding changes CEL comments or literals. */
  static Map<String, Object> policy(String yaml) {
    Map<String, Object> data = read(yaml); // Data-only tags, aliases, depth and work limits first.
    var settings = LoadSettings.builder().setCodePointLimit(1_000_000).build();
    Node syntax = new Compose(settings).composeString(yaml).orElseThrow();
    int[] offsets = new int[yaml.codePointCount(0, yaml.length()) + 1];
    for (int point = 0, character = 0; point < offsets.length; point++) {
      offsets[point] = character;
      if (character < yaml.length()) character += Character.charCount(yaml.codePointAt(character));
    }
    return object(policyValue(data, syntax, yaml, offsets, false));
  }

  private static @Nullable Object policyValue(
      @Nullable Object value, Node node, String yaml, int[] offsets, boolean expression) {
    if (node instanceof ScalarNode scalar && expression) {
      String text = string(value);
      int start = offsets[node.getStartMark().orElseThrow().getIndex()];
      int end = offsets[node.getEndMark().orElseThrow().getIndex()];
      var style = scalar.getScalarStyle();
      if (style == ScalarStyle.FOLDED || style == ScalarStyle.LITERAL) {
        int newline = yaml.indexOf('\n', start);
        start = newline < 0 ? end : newline + 1;
        text = yaml.substring(start, end);
        int[] located = new int[text.length() + 1];
        for (int i = 0; i < located.length; i++) located[i] = start + i;
        return new Expression(text, located);
      }
      // Flow scalars keep their YAML-decoded value as the CEL source: folding, escapes and quote
      // doubling are part of CEL string literals and decide where CEL line comments end.
      return new Expression(text, flowOffsets(yaml, start, end, style, text.length()));
    }
    if (node instanceof MappingNode mapping) {
      var result = object(value);
      for (NodeTuple entry : mapping.getValue()) {
        String key = ((ScalarNode) entry.getKeyNode()).getValue();
        result.put(
            key,
            policyValue(
                result.get(key),
                entry.getValueNode(),
                yaml,
                offsets,
                Set.of("expression", "condition", "output", "explanation").contains(key)));
      }
      return result;
    }
    if (node instanceof SequenceNode sequence) {
      var values = list(value);
      var result = new ArrayList<Object>();
      for (int i = 0; i < values.size(); i++)
        result.add(policyValue(values.get(i), sequence.getValue().get(i), yaml, offsets, false));
      return result;
    }
    return value;
  }

  /**
   * Maps each UTF-16 index of a decoded plain or quoted flow scalar, plus its end, to the document
   * index that produced it. This follows YAML 1.2 line folding (trailing whitespace and a line
   * break become one space, or a line feed per following empty line, and continuation indentation
   * is dropped), quote doubling in single-quoted scalars, and escapes in double-quoted scalars.
   */
  private static int[] flowOffsets(String yaml, int start, int end, ScalarStyle style, int length) {
    boolean quoted = style != ScalarStyle.PLAIN, escapes = style == ScalarStyle.DOUBLE_QUOTED;
    int index = quoted ? start + 1 : start, limit = quoted ? end - 1 : end, count = 0;
    // Decoding never lengthens a flow scalar; unmatched entries still name a scalar position.
    int[] map = new int[limit - index + 1];
    Arrays.fill(map, limit);
    while (index < limit) {
      int from = index;
      char c = yaml.charAt(index);
      boolean escapedBreak = escapes && c == '\\' && lineBreak(yaml.charAt(index + 1));
      if (escapedBreak) index++;
      else while (space(yaml.charAt(index))) index++;
      if (lineBreak(yaml.charAt(index))) {
        int folded = count;
        for (index = lineEnd(yaml, index); ; index = lineEnd(yaml, index)) {
          while (space(yaml.charAt(index))) index++;
          if (!lineBreak(yaml.charAt(index))) break;
          map[count++] = index;
        }
        if (count == folded && !escapedBreak) map[count++] = from;
      } else if (index > from) {
        while (from < index) map[count++] = from++;
      } else if (escapes && c == '\\') {
        char escape = yaml.charAt(index + 1);
        int digits = escape == 'x' ? 2 : escape == 'u' ? 4 : escape == 'U' ? 8 : 0;
        int units =
            escape == 'U'
                ? Character.charCount(Integer.parseInt(yaml, index + 2, index + 10, 16))
                : 1;
        for (int i = 0; i < units; i++) map[count++] = from;
        index += 2 + digits;
      } else {
        map[count++] = index;
        index += quoted && !escapes && c == '\'' ? 2 : 1;
      }
    }
    return Arrays.copyOf(map, length + 1);
  }

  private static boolean space(char c) {
    return c == ' ' || c == '\t';
  }

  private static boolean lineBreak(char c) {
    return c == '\n' || c == '\r';
  }

  private static int lineEnd(String yaml, int index) {
    return index + (yaml.startsWith("\r\n", index) ? 2 : 1);
  }

  private static EvalContext context() {
    return new EvalContext(ENVIRONMENT, Map.of());
  }

  // Configuration values are null for empty YAML values and absent keys; validation rejects them.
  static Map<String, Object> object(@Nullable Object value) {
    if (!(value instanceof Map<?, ?> map))
      throw new IllegalArgumentException("expected a configuration mapping");
    var result = new LinkedHashMap<String, Object>();
    for (var entry : map.entrySet()) result.put(string(entry.getKey()), entry.getValue());
    return result;
  }

  static List<?> list(@Nullable Object value) {
    if (!(value instanceof List<?> list))
      throw new IllegalArgumentException("expected a configuration list");
    return list;
  }

  static List<?> list(Map<String, Object> map, String key) {
    return map.containsKey(key) ? list(map.get(key)) : List.of();
  }

  static String string(@Nullable Object value) {
    if (!(value instanceof String text))
      throw new IllegalArgumentException("expected a configuration string");
    return text;
  }

  static boolean bool(@Nullable Object value) {
    if (!(value instanceof Boolean flag))
      throw new IllegalArgumentException("expected a configuration boolean");
    return flag;
  }

  static int integer(@Nullable Object value) {
    if (!(value instanceof Long number) || number < 0 || number > Integer.MAX_VALUE)
      throw new IllegalArgumentException("expected a nonnegative configuration integer");
    return number.intValue();
  }

  static void keys(Map<String, Object> map, String... allowed) {
    Set<String> valid = Set.of(allowed);
    for (String key : map.keySet())
      if (!valid.contains(key))
        throw new IllegalArgumentException("unknown configuration field: " + key);
  }
}
