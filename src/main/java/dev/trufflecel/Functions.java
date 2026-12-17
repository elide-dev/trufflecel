package dev.trufflecel;

import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import java.math.*;
import java.nio.ByteBuffer;
import java.nio.charset.*;
import java.time.*;
import java.time.chrono.IsoChronology;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.format.ResolverStyle;
import java.time.temporal.ChronoField;
import java.util.*;
import org.jspecify.annotations.Nullable;

final class Functions {
  private Functions() {}

  private static final DateTimeFormatter RFC3339 =
      new DateTimeFormatterBuilder()
          .parseCaseInsensitive()
          .parseStrict()
          .append(DateTimeFormatter.ISO_LOCAL_DATE)
          .appendLiteral('T')
          .appendValue(ChronoField.HOUR_OF_DAY, 2)
          .appendLiteral(':')
          .appendValue(ChronoField.MINUTE_OF_HOUR, 2)
          .appendLiteral(':')
          .appendValue(ChronoField.SECOND_OF_MINUTE, 2)
          .optionalStart()
          .appendFraction(ChronoField.NANO_OF_SECOND, 0, 9, true)
          .optionalEnd()
          .appendOffset("+HH:MM", "Z")
          .toFormatter(Locale.ROOT)
          .withResolverStyle(ResolverStyle.STRICT)
          .withChronology(IsoChronology.INSTANCE);

  @TruffleBoundary
  static boolean stringPredicate(String name, @Nullable Object left, @Nullable Object right) {
    if (!(left instanceof String text && right instanceof String part)) throw Values.overload(name);
    return switch (name) {
      case "contains" -> text.contains(part);
      case "startsWith" -> text.startsWith(part);
      case "endsWith" -> text.endsWith(part);
      default -> throw Values.overload(name);
    };
  }

  static Object apply(String name, Object[] a, Environment env) {
    // Primitive scalar operations stay in the guest graph; generic libraries are host calls.
    if (a.length == 1) {
      if (name.equals("!") && a[0] instanceof Boolean b) return !b;
      if (name.equals("neg") && a[0] instanceof Long l) return negate(l);
    }
    if (a.length == 2 && a[0] instanceof Long x && a[1] instanceof Long y) {
      switch (name) {
        case "<":
          return x < y;
        case "<=":
          return x <= y;
        case ">":
          return x > y;
        case ">=":
          return x >= y;
        case "+", "-", "*", "/", "%":
          return arithmetic(name, x, y);
        default:
          // Other operators on two ints use the general host dispatch below.
          break;
      }
    }
    return applyHost(name, a, env);
  }

  // String and bytes concatenation allocates proportionally to the result length, so the
  // charge must be length-proportional too; a flat one-tick-per-node charge lets a small
  // expression with nested cel.bind doubling grow values exponentially while exhausting
  // only a few ticks of budget. Charging before the allocation lets RESOURCE_EXHAUSTED
  // fire before the JVM runs out of heap, at both plan time (constant folding) and
  // evaluation time.
  static Object apply(String name, Object[] a, EvalContext ctx) {
    if (a.length == 2 && name.equals("+")) {
      if (a[0] instanceof String x && a[1] instanceof String y)
        ctx.charge((long) x.length() + y.length());
      else if (a[0] instanceof Bytes x && a[1] instanceof Bytes y)
        ctx.charge((long) x.size() + y.size());
    }
    return apply(name, a, ctx.environment);
  }

  // Signed 64-bit arithmetic with explicit overflow checks. The Math.*Exact intrinsics guard their
  // overflow branch with a speculation-free deoptimization, so compiled code that reached them
  // deoptimized on every overflow; these checks are plain control flow in guest code.
  static long add(long x, long y) {
    long result = x + y;
    if (((x ^ result) & (y ^ result)) < 0) throw overflow();
    return result;
  }

  static long subtract(long x, long y) {
    long result = x - y;
    if (((x ^ y) & (x ^ result)) < 0) throw overflow();
    return result;
  }

  static long multiply(long x, long y) {
    long result = x * y;
    // The 128-bit product fits in 64 signed bits exactly when its high word sign-extends the low.
    if (Math.multiplyHigh(x, y) != (result >> 63)) throw overflow();
    return result;
  }

  static long negate(long x) {
    if (x == Long.MIN_VALUE) throw overflow();
    return -x;
  }

  static long divide(long x, long y) {
    if (y == 0) throw divideByZero();
    if (x == Long.MIN_VALUE && y == -1) throw overflow();
    return x / y;
  }

  static long remainder(long x, long y) {
    if (y == 0) throw divideByZero();
    return x % y;
  }

  static CelException overflow() {
    return Values.error(CelException.Code.OVERFLOW, "numeric overflow");
  }

  static CelException divideByZero() {
    return Values.error(CelException.Code.DIVIDE_BY_ZERO, "division by zero");
  }

  @TruffleBoundary
  private static Object applyHost(String name, Object[] a, Environment env) {
    try {
      if (name.equals("optional.none") && a.length == 0) return OptionalValue.none();
      if (a.length == 1) return unary(name, a[0], env);
      if (a.length == 2) return binary(name, a[0], a[1], env);
      var f = accepting(env.functions.get(name), a);
      if (f != null) return Values.in(f.implementation().apply(List.of(a)));
    } catch (CelException e) {
      throw e;
    } catch (ArithmeticException e) {
      if ("/ by zero".equals(e.getMessage())) throw divideByZero();
      throw Values.error(CelException.Code.OVERFLOW, "numeric overflow");
    } catch (IllegalArgumentException
        | DateTimeException
        | IndexOutOfBoundsException
        | ClassCastException e) {
      throw Values.error(
          CelException.Code.INVALID_ARGUMENT,
          "invalid argument to " + name + ": " + e.getMessage());
    }
    throw Values.overload(name);
  }

  private static Object unary(String name, Object v, Environment env) {
    switch (name) {
      case "!":
        // Boolean negation was handled by apply before crossing this boundary.
        break;
      case "neg":
        // Integer negation was handled by apply before crossing this boundary.
        if (v instanceof Double d) return -d;
        break;
      case "hasValue":
        return ExprNode.optional(v).present();
      case "value":
        OptionalValue optional = ExprNode.optional(v);
        if (!optional.present())
          throw Values.error(CelException.Code.INVALID_ARGUMENT, "optional has no value");
        return optional.value();
      case "optional.of":
        return OptionalValue.of(v);
      case "optional.ofNonZeroValue":
        boolean zero =
            Values.equal(v, 0L)
                || v.equals(false)
                || v.equals("")
                || v == CelNull.INSTANCE
                || (v instanceof Bytes bytes && bytes.size() == 0)
                || (v instanceof List<?> list && list.isEmpty())
                || (v instanceof Map<?, ?> map && map.isEmpty())
                || v.equals(Duration.ZERO)
                || v.equals(Instant.EPOCH);
        for (ObjectType type : env.runtimeObjectTypes) if (type.accepts(v)) zero = type.isZero(v);
        return zero ? OptionalValue.none() : OptionalValue.of(v);
      case "dyn":
        return v;
      case "type":
        for (ObjectType type : env.runtimeObjectTypes)
          if (type.accepts(v)) return CelType.of(type.name());
        return Values.type(v);
      case "size":
        if (v instanceof String s) return (long) s.codePointCount(0, s.length());
        if (v instanceof Bytes b) return (long) b.size();
        if (v instanceof List<?> l) return (long) l.size();
        if (v instanceof Map<?, ?> m) return (long) m.size();
        break;
      case "int":
        if (v instanceof Long) return v;
        if (v instanceof UInt u) {
          if (u.bits() < 0) throw Stackless.arithmetic();
          return u.bits();
        }
        if (v instanceof Double d) {
          if (!Double.isFinite(d) || d >= 0x1p63 || d <= -0x1p63) throw Stackless.arithmetic();
          return d.longValue();
        }
        if (v instanceof String s) return Long.parseLong(s);
        if (v instanceof Instant t) return t.getEpochSecond();
        break;
      case "uint":
        if (v instanceof UInt) return v;
        if (v instanceof Long l) {
          if (l < 0) throw Stackless.arithmetic();
          return new UInt(l);
        }
        if (v instanceof Double d) {
          if (!Double.isFinite(d) || d < 0 || d >= 0x1p64) throw Stackless.arithmetic();
          return new UInt(new BigDecimal(d).toBigInteger().longValue());
        }
        if (v instanceof String s) return UInt.parse(s);
        break;
      case "double":
        if (v instanceof Double) return v;
        if (v instanceof Long l) return l.doubleValue();
        if (v instanceof UInt u) return u.toBigInteger().doubleValue();
        if (v instanceof String s) {
          return switch (s) {
            case "NaN" -> Double.NaN;
            case "Infinity", "+Infinity" -> Double.POSITIVE_INFINITY;
            case "-Infinity" -> Double.NEGATIVE_INFINITY;
            default -> Double.parseDouble(s);
          };
        }
        break;
      case "bool":
        if (v instanceof Boolean) return v;
        if (v instanceof String s) {
          if (Set.of("true", "TRUE", "True", "t", "1").contains(s)) return true;
          if (Set.of("false", "FALSE", "False", "f", "0").contains(s)) return false;
          throw Stackless.illegalArgument("invalid boolean");
        }
        break;
      case "string":
        if (v instanceof NetworkValue) return v.toString();
        if (v instanceof String) return v;
        if (v instanceof Boolean || v instanceof Long || v instanceof UInt) return v.toString();
        if (v instanceof Double d) return doubleString(d);
        if (v instanceof Bytes b) {
          try {
            return StandardCharsets.UTF_8
                .newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(b.toByteArray()))
                .toString();
          } catch (CharacterCodingException e) {
            throw Stackless.illegalArgument("invalid UTF-8", e);
          }
        }
        if (v instanceof Instant t) return DateTimeFormatter.ISO_INSTANT.format(t);
        if (v instanceof Duration d) return durationString(d);
        break;
      case "bytes":
        if (v instanceof Bytes) return v;
        if (v instanceof String s) return new Bytes(s.getBytes(StandardCharsets.UTF_8));
        break;
      case "timestamp":
        if (v instanceof Instant) return v;
        if (v instanceof Long l) return checkedTimestamp(Instant.ofEpochSecond(l));
        if (v instanceof String s)
          return checkedTimestamp(RFC3339.parse(s, OffsetDateTime::from).toInstant());
        break;
      case "duration":
        if (v instanceof Duration) return v;
        if (v instanceof String s) return duration(s);
        break;
      default:
        if (name.startsWith("get")) return timePart(name, v, "UTC");
        var f = accepting(env.functions.get(name), v);
        if (f != null) return Values.in(f.implementation().apply(List.of(v)));
    }
    throw Values.overload(name);
  }

  // Adapter-corrected equality shared by ==, !=, list `in` membership and `distinct`. A
  // registered ObjectType may override host equality (e.g. protobuf-java treats NaN == NaN
  // inside messages, but CEL preserves IEEE NaN != NaN). List and map operands recurse
  // element-wise through this method so the adapter override also applies to messages nested
  // inside collections, where Values.equal has no type-specific branch and would fall through
  // to the host Object.equals (NaN-permissive for protobuf Values).
  static boolean celEqual(Object a, Object b, Environment env) {
    for (ObjectType type : env.runtimeObjectTypes)
      if (type.accepts(a) && type.accepts(b)) return type.equal(a, b);
    if (a instanceof List<?> x && b instanceof List<?> y) {
      if (x.size() != y.size()) return false;
      for (int i = 0; i < x.size(); i++) if (!celEqual(x.get(i), y.get(i), env)) return false;
      return true;
    }
    if (a instanceof Map<?, ?> x && b instanceof Map<?, ?> y) {
      if (x.size() != y.size()) return false;
      for (var entry : x.entrySet()) {
        Object key = Values.key(y, entry.getKey());
        if (key == null || !celEqual(entry.getValue(), Values.present(y, key), env)) return false;
      }
      return true;
    }
    return Values.equal(a, b);
  }

  private static Object binary(String name, Object a, Object b, Environment env) {
    switch (name) {
      case "==", "!=":
        Object deep = Values.equalDeep(a, b, env.runtimeObjectTypes);
        if (deep instanceof Unknown u) return u;
        boolean equal = Boolean.TRUE.equals(deep);
        return name.equals("==") ? equal : !equal;
      case "<", "<=", ">", ">=":
        if ((a instanceof Double x && x.isNaN()) || (b instanceof Double y && y.isNaN()))
          return false;
        int c = compare(a, b);
        return switch (name) {
          case "<" -> c < 0;
          case "<=" -> c <= 0;
          case ">" -> c > 0;
          default -> c >= 0;
        };
      case "+":
        if (a instanceof String x && b instanceof String y) return x + y;
        if (a instanceof Bytes x && b instanceof Bytes y) return x.concat(y);
        if (a instanceof List<?> x && b instanceof List<?> y) {
          // List concatenation allocates a result proportional to the sum of operand
          // sizes (ArrayList(x) + addAll + List.copyOf). A flat one-tick-per-node budget
          // charge (CostEstimator keeps `+` in FIXED_CALLS) lets a small nested cel.bind
          // doubling expression grow values exponentially while consuming only node-tick
          // cost, exhausting the JVM heap at both plan time and evaluation time. Proportional
          // operation-budget charging cannot live in apply(name, a, EvalContext) — list
          // operands are an open set of List implementations, so the inline `instanceof
          // List<?>` trips Graal's VIRTUAL_INSTANCEOF performance warning (treated as a
          // compilation error by benchmarks:compiled), and any restructuring of apply()'s
          // call chain defeats escape analysis of the Object[] in ExprNode.scalarBinary's
          // fallback (regressing per-evaluation allocation budgets). Instead, cap the
          // result at the same 1,000,000-element ceiling already enforced by
          // Values.listRange/mapRange/scalarRange/ownedList and ExtensionFunctions.flatten,
          // before the allocation; the RESOURCE_EXHAUSTED CelException is caught by the
          // Optimizer's attempt() skip-fold path, so plan-time folding also stops before OOM
          // (and OutOfMemoryError, an Error, would otherwise escape that catch and crash).
          long result = (long) x.size() + (long) y.size();
          if (result >= 1_000_000L)
            throw Values.error(
                CelException.Code.RESOURCE_EXHAUSTED, "list concatenation size limit exceeded");
          var r = new ArrayList<Object>(x);
          r.addAll(y);
          return List.copyOf(r);
        }
        if (a instanceof Instant x && b instanceof Duration y) return checkedTimestamp(x.plus(y));
        if (a instanceof Duration x && b instanceof Instant y) return checkedTimestamp(y.plus(x));
        if (a instanceof Duration x && b instanceof Duration y) return checkedDuration(x.plus(y));
        return arithmetic(name, a, b);
      case "-":
        if (a instanceof Instant x && b instanceof Instant y)
          return checkedDuration(Duration.between(y, x));
        if (a instanceof Instant x && b instanceof Duration y) return checkedTimestamp(x.minus(y));
        if (a instanceof Duration x && b instanceof Duration y) return checkedDuration(x.minus(y));
        return arithmetic(name, a, b);
      case "*", "/", "%":
        return arithmetic(name, a, b);
      case "in":
        if (b instanceof Map<?, ?> m) return Values.key(m, a) != null;
        if (b instanceof List<?> l) {
          Unknown unknown = null;
          for (Object v : l) {
            Object r = Values.equalDeep(a, v, env.runtimeObjectTypes);
            if (r instanceof Unknown u) unknown = unknown == null ? u : unknown.merge(u);
            else if (Boolean.TRUE.equals(r)) return true;
          }
          return unknown != null ? unknown : false;
        }
        break;
      case "contains", "startsWith", "endsWith":
        return stringPredicate(name, a, b);
      case "matches":
        if (a instanceof String x && b instanceof String y)
          return env.regexParserTreeLimit == 0
              ? matches(x, y, env.maxRegexProgramSize)
              : Regex.cached(y, env).find(x);
        break;
      default:
        if (name.startsWith("get") && b instanceof String zone) return timePart(name, a, zone);
        var f = accepting(env.functions.get(name), a, b);
        if (f != null) return Values.in(f.implementation().apply(List.of(a, b)));
    }
    throw Values.overload(name);
  }

  static Object arithmetic(String op, Object a, Object b) {
    if (a instanceof Long x && b instanceof Long y) {
      return switch (op) {
        case "+" -> add(x, y);
        case "-" -> subtract(x, y);
        case "*" -> multiply(x, y);
        case "/" -> divide(x, y);
        default -> remainder(x, y);
      };
    }
    if (a instanceof UInt x && b instanceof UInt y) {
      return unsignedArithmetic(op, x, y);
    }
    if (a instanceof Double x && b instanceof Double y)
      return switch (op) {
        case "+" -> x + y;
        case "-" -> x - y;
        case "*" -> x * y;
        case "/" -> x / y;
        default -> throw Values.overload(op);
      };
    throw Values.overload(op);
  }

  @TruffleBoundary
  private static Object unsignedArithmetic(String op, UInt x, UInt y) {
    BigInteger p = x.toBigInteger(), q = y.toBigInteger();
    if ((op.equals("/") || op.equals("%")) && q.signum() == 0)
      throw Values.error(CelException.Code.DIVIDE_BY_ZERO, "division by zero");
    BigInteger r =
        switch (op) {
          case "+" -> p.add(q);
          case "-" -> p.subtract(q);
          case "*" -> p.multiply(q);
          case "/" -> p.divide(q);
          default -> p.remainder(q);
        };
    if (r.signum() < 0 || r.bitLength() > 64) throw Stackless.arithmetic();
    return new UInt(r.longValue());
  }

  @TruffleBoundary
  static int compare(Object a, Object b) {
    if (Values.numeric(a) && Values.numeric(b)) {
      if (a instanceof Double x && x.isInfinite())
        return b instanceof Double y ? Double.compare(x, y) : (x > 0 ? 1 : -1);
      if (b instanceof Double y && y.isInfinite()) return y > 0 ? -1 : 1;
      if (a instanceof Double || b instanceof Double) {
        double x =
            a instanceof UInt u ? u.toBigInteger().doubleValue() : ((Number) a).doubleValue();
        double y =
            b instanceof UInt u ? u.toBigInteger().doubleValue() : ((Number) b).doubleValue();
        return x == y ? 0 : Double.compare(x, y);
      }
      return Values.decimal(a).compareTo(Values.decimal(b));
    }
    if (a instanceof String x && b instanceof String y) return compareStrings(x, y);
    if (a instanceof Bytes x && b instanceof Bytes y) return x.compareTo(y);
    if (a instanceof Boolean x && b instanceof Boolean y) return x.compareTo(y);
    if (a instanceof Instant x && b instanceof Instant y) return x.compareTo(y);
    if (a instanceof Duration x && b instanceof Duration y) return x.compareTo(y);
    throw Values.overload("compare");
  }

  static int compareStrings(String a, String b) {
    var x = a.codePoints().iterator();
    var y = b.codePoints().iterator();
    while (x.hasNext() && y.hasNext()) {
      int c = Integer.compare(x.nextInt(), y.nextInt());
      if (c != 0) return c;
    }
    return Boolean.compare(x.hasNext(), y.hasNext());
  }

  /** Dynamic patterns; constant patterns are precompiled into the call node at plan time. */
  @TruffleBoundary
  static boolean matches(String s, String regex, int limit) {
    return Regex.cached(regex, limit).find(s);
  }

  // Unchecked programs dispatch host functions by arity and runtime argument types, like
  // standard overloads; a declared binding never receives arguments it did not declare. Opaque
  // unregistered host objects report a raw dyn type from Values.type, which CelType.accepts would
  // admit for any declared parameter; remap dyn to @unregistered (the same remap
  // FunctionOverloads.select applies) so the value matches only bindings that declare dyn, never
  // a concrete declared type. This path is never reached with Unknown or CelException argument
  // values: ExprNode.call short-circuits them (returns Unknown, rethrows the error) before falling
  // through to Functions.apply, and non-strict custom bindings go through FunctionOverloads.select,
  // whose own guard preserves dyn for those values.
  private static Environment.@Nullable FunctionBinding accepting(
      Environment.@Nullable FunctionBinding f, Object... args) {
    if (f == null || f.arguments().size() != args.length) return null;
    for (int i = 0; i < args.length; i++) {
      CelType type = Values.type(args[i]);
      if (type.isDyn()) type = CelType.of("@unregistered");
      if (!f.arguments().get(i).accepts(type)) return null;
    }
    return f;
  }

  static String doubleString(double d) {
    if (!Double.isFinite(d)) return Double.toString(d);
    if (d == Math.rint(d) && Math.abs(d) < 1e16)
      return String.format(java.util.Locale.ROOT, "%.0f", d);
    return Double.toString(d).replace("E", "e");
  }

  // Units in match order: two-letter units precede the single letters they start with.
  private static final String[] DURATION_UNITS = {"h", "ms", "us", "µs", "μs", "ns", "m", "s"};

  /** Parse {@code ([0-9]+(\.[0-9]*)?|\.[0-9]+)unit} segments without a regular expression. */
  @TruffleBoundary
  static Duration duration(String text) {
    if (text.equals("0")) return Duration.ZERO;
    boolean neg = text.startsWith("-");
    String s = (neg || text.startsWith("+")) ? text.substring(1) : text;
    BigDecimal nanos = BigDecimal.ZERO;
    int i = 0;
    if (s.isEmpty()) throw Stackless.illegalArgument("invalid duration");
    while (i < s.length()) {
      int start = i;
      while (i < s.length() && digit(s.charAt(i))) i++;
      boolean whole = i > start;
      if (i < s.length() && s.charAt(i) == '.') {
        int fraction = ++i;
        while (i < s.length() && digit(s.charAt(i))) i++;
        if (!whole && i == fraction) throw Stackless.illegalArgument("invalid duration");
      } else if (!whole) throw Stackless.illegalArgument("invalid duration");
      String number = s.substring(start, i);
      String unit = null;
      for (String candidate : DURATION_UNITS)
        if (s.startsWith(candidate, i)) {
          unit = candidate;
          break;
        }
      if (unit == null) throw Stackless.illegalArgument("invalid duration");
      i += unit.length();
      BigDecimal factor =
          new BigDecimal(
              switch (unit) {
                case "h" -> "3600000000000";
                case "m" -> "60000000000";
                case "s" -> "1000000000";
                case "ms" -> "1000000";
                case "us", "µs", "μs" -> "1000";
                default -> "1";
              });
      nanos = nanos.add(new BigDecimal(number).multiply(factor));
    }
    BigInteger n = nanos.toBigInteger();
    if (neg) n = n.negate();
    BigInteger[] pair = n.divideAndRemainder(BigInteger.valueOf(1000000000));
    return checkedDuration(Duration.ofSeconds(pair[0].longValueExact(), pair[1].longValue()));
  }

  static Duration checkedDuration(Duration d) {
    BigDecimal seconds = BigDecimal.valueOf(d.getSeconds()).add(BigDecimal.valueOf(d.getNano(), 9));
    if (seconds.abs().compareTo(new BigDecimal("315576000000.999999999")) > 0)
      throw Stackless.arithmetic();
    return d;
  }

  static Instant checkedTimestamp(Instant t) {
    if (t.getEpochSecond() < -62135596800L || t.getEpochSecond() > 253402300799L)
      throw Stackless.arithmetic();
    return t;
  }

  /** An {@code hh:mm} time zone without a sign, which {@link ZoneId} needs prefixed with '+'. */
  private static boolean unsignedOffset(String zone) {
    return zone.length() == 5
        && zone.charAt(2) == ':'
        && digit(zone.charAt(0))
        && digit(zone.charAt(1))
        && digit(zone.charAt(3))
        && digit(zone.charAt(4));
  }

  private static boolean digit(char c) {
    return c >= '0' && c <= '9';
  }

  static String durationString(Duration d) {
    return BigDecimal.valueOf(d.getSeconds())
            .add(BigDecimal.valueOf(d.getNano(), 9))
            .stripTrailingZeros()
            .toPlainString()
        + "s";
  }

  @TruffleBoundary
  static Object timePart(String name, Object value, String zone) {
    if (value instanceof Duration d) {
      long seconds = d.getSeconds();
      if (seconds < 0 && d.getNano() != 0) seconds++;
      return switch (name) {
        case "getHours" -> seconds / 3600;
        case "getMinutes" -> seconds / 60;
        case "getSeconds" -> seconds;
        case "getMilliseconds" -> d.toMillis() % 1000;
        default -> throw Values.overload(name);
      };
    }
    if (!(value instanceof Instant t)) throw Values.overload(name);
    ZonedDateTime z = t.atZone(ZoneId.of(unsignedOffset(zone) ? "+" + zone : zone));
    return switch (name) {
      case "getFullYear" -> (long) z.getYear();
      case "getMonth" -> (long) z.getMonthValue() - 1;
      case "getDayOfYear" -> (long) z.getDayOfYear() - 1;
      case "getDayOfMonth" -> (long) z.getDayOfMonth() - 1;
      case "getDate" -> (long) z.getDayOfMonth();
      case "getDayOfWeek" -> (long) z.getDayOfWeek().getValue() % 7;
      case "getHours" -> (long) z.getHour();
      case "getMinutes" -> (long) z.getMinute();
      case "getSeconds" -> (long) z.getSecond();
      case "getMilliseconds" -> (long) z.getNano() / 1000000;
      default -> throw Values.overload(name);
    };
  }
}
