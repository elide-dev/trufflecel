package dev.trufflecel;

import com.google.re2j.Pattern;
import com.google.re2j.PatternSyntaxException;
import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;

/** Optional compatibility engine; no RE2/J types occur in the core regex seam. */
final class Re2Regex {
  private Re2Regex() {}

  private static final int MAX_NESTING_DEPTH = 1000;

  static Regex.Compiled compile(String source) {
    checkComplexity(source);
    try {
      return new Re2(Pattern.compile(source));
    } catch (PatternSyntaxException unused) {
      // CEL errors are stackless values and deliberately keep no host cause.
      throw Values.error(CelException.Code.INVALID_ARGUMENT, "invalid regular expression");
    } catch (StackOverflowError unused) {
      // CEL errors are stackless values and deliberately keep no host cause.
      throw Values.error(
          CelException.Code.RESOURCE_EXHAUSTED, "regex pattern complexity limit exceeded");
    }
  }

  // RE2/J expands counted repetitions before programSize() is available. Budget that work
  // independently of the caller's exact instruction limit. Only match bounded decimal tokens.
  private static final int MAX_EXPANSION = 100_000;
  private static final java.util.regex.Pattern COUNT =
      java.util.regex.Pattern.compile("\\{(0|[1-9][0-9]{0,3})(?:,(0|[1-9][0-9]{0,3})?)?\\}");

  private static final java.util.regex.Pattern FLAGS =
      java.util.regex.Pattern.compile("\\(\\?[imsU-]++\\)");
  private static final java.util.regex.Pattern POSIX =
      java.util.regex.Pattern.compile("\\[:\\^?[a-z]{1,6}:]");

  private static void checkComplexity(String source) {
    if (source.indexOf('(') < 0 && source.indexOf('{') < 0) return;
    long[] starts = new long[Math.min(source.length(), MAX_NESTING_DEPTH)];
    int depth = 0;
    long size = 0, atom = 1;
    var count = COUNT.matcher(source);
    var flags = FLAGS.matcher(source);
    for (int i = 0; i < source.length(); i++) {
      char c = source.charAt(i);
      if (c == '{' && count.region(i, source.length()).lookingAt()) {
        int min = Integer.parseInt(count.group(1));
        String upper = count.group(2);
        int max = upper == null ? min : Integer.parseInt(upper);
        if (max <= 1000 && min <= max) {
          size += atom * Math.max(0, max - 1);
          atom *= Math.max(1, max);
        }
        i = count.end() - 1;
      } else if (c == '(' && flags.region(i, source.length()).lookingAt()) {
        // Inline flags consume no atom. A following count still applies to the previous one.
        i = flags.end() - 1;
      } else if (c == '\\' && source.startsWith("\\Q", i)) {
        int end = source.indexOf("\\E", i + 2);
        int literals = (end < 0 ? source.length() : end) - i - 2;
        if (literals > 0) atom = 1;
        size += literals;
        i += literals + 3;
      } else {
        atom = 1;
        if (source.startsWith("\\x{", i)) {
          int end = source.indexOf('}', i + 3);
          if (end < 0) return; // Let the compiler report the malformed escape.
          i = end;
        } else if (c == '\\') i++;
        else if (c == '[') i = classEnd(source, i + 1);
        else if (c == '(') {
          if (depth == MAX_NESTING_DEPTH)
            throw Values.error(
                CelException.Code.RESOURCE_EXHAUSTED, "regex nesting depth limit exceeded");
          starts[depth++] = size;
        } else if (c == ')' && depth > 0) {
          atom += size - starts[--depth];
        }
        size++;
      }
      if (size > MAX_EXPANSION)
        throw Values.error(CelException.Code.RESOURCE_EXHAUSTED, "regex expansion limit exceeded");
    }
  }

  private static int classEnd(String source, int start) {
    if (source.startsWith("^", start)) start++;
    for (int i = start; i < source.length(); i++) {
      if (source.charAt(i) == ']' && i != start) return i;
      if (source.charAt(i) == '\\') i++;
      else if (source.startsWith("[:", i)) {
        var posix = POSIX.matcher(source).region(i, source.length());
        if (posix.lookingAt()) i = posix.end() - 1;
      }
    }
    return source.length();
  }

  private record Re2(Pattern pattern) implements Regex.Compiled {
    @Override
    public String source() {
      return pattern.pattern();
    }

    @Override
    public int programSize() {
      return pattern.programSize();
    }

    @Override
    @TruffleBoundary
    public boolean find(String text) {
      try {
        return pattern.matcher(text).find();
      } catch (StackOverflowError unused) {
        throw Values.error(
            CelException.Code.RESOURCE_EXHAUSTED, "regex pattern complexity limit exceeded");
      }
    }

    @Override
    @TruffleBoundary
    public Object apply(String name, Object[] arguments, EvalContext context) {
      try {
        return applyImpl(name, arguments, context);
      } catch (StackOverflowError unused) {
        throw Values.error(
            CelException.Code.RESOURCE_EXHAUSTED, "regex pattern complexity limit exceeded");
      }
    }

    private Object applyImpl(String name, Object[] arguments, EvalContext context) {
      String text = (String) arguments[0];
      var matcher = pattern.matcher(text);
      if (name.equals("regex.replace")) {
        long limit = arguments.length == 4 ? (Long) arguments[3] : -1;
        String replacement = (String) arguments[2];
        var output = new StringBuilder();
        int end = 0;
        for (long count = 0; (limit < 0 || count < limit) && matcher.find(); count++) {
          context.tick();
          context.charge(matcher.start() - end);
          output.append(text, /* start= */ end, /* end= */ matcher.start());
          for (int i = 0; i < replacement.length(); i++) {
            char c = replacement.charAt(i);
            if (c == '\\') {
              if (++i == replacement.length())
                throw Stackless.illegalArgument("trailing replacement escape");
              c = replacement.charAt(i);
              if (Character.isDigit(c)) {
                int group = Character.digit(c, 10);
                if (group > matcher.groupCount())
                  throw Stackless.illegalArgument("unknown replacement group");
                String value = matcher.group(group);
                if (value != null) {
                  context.charge(value.length());
                  output.append(value);
                }
                continue;
              }
              if (c != '\\') throw Stackless.illegalArgument("invalid replacement escape");
            }
            context.tick();
            output.append(c);
          }
          end = matcher.end();
        }
        context.charge(text.length() - end);
        return output.append(text, end, text.length()).toString();
      }
      boolean all = name.equals("regex.extractAll");
      // extract reports no match before checking capture count; extractAll checks it eagerly.
      boolean found = matcher.find();
      if (!all && !found) return OptionalValue.none();
      if (matcher.groupCount() > 1) throw Stackless.illegalArgument("too many capture groups");
      int group = matcher.groupCount();
      var output = new java.util.ArrayList<String>();
      while (found) {
        context.tick();
        String value = matcher.group(group);
        if (value != null && !(group == 1 && value.isEmpty())) {
          context.charge(value.length());
          if (!all) return OptionalValue.of(value);
          output.add(value);
        } else if (!all) return OptionalValue.none();
        found = matcher.find();
      }
      return java.util.List.copyOf(output);
    }
  }
}
