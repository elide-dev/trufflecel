package dev.trufflecel;

import java.util.*;

/** Conservative bounds on charged CEL operations, not CPU time or host callback work. */
public final class CostEstimator {
  private CostEstimator() {}

  public record Estimate(
      long minimum, OptionalLong maximum, Map<String, Long> sizeBounds, Set<String> unknowns) {
    public Estimate {
      sizeBounds = Map.copyOf(sizeBounds);
      unknowns = Set.copyOf(unknowns);
    }
  }

  public static Estimate estimate(Environment environment, String source) {
    return estimate(environment, source, Map.of());
  }

  /**
   * Size bounds are caller guarantees for collection-valued activation identifiers/attributes. They
   * do not apply to a local binding that shadows the same name. Sorting includes a conservative
   * quadratic comparison bound; host callbacks remain explicitly unbounded.
   */
  public static Estimate estimate(
      Environment environment, String source, Map<String, Long> sizeBounds) {
    Objects.requireNonNull(source);
    var bounds = Map.copyOf(sizeBounds);
    bounds.forEach((name, size) -> {
      if (name.isBlank() || size < 0)
        throw new IllegalArgumentException("invalid collection size bound");
    });
    environment.checkSource(source);
    ExprNode expression = new Parser(source, environment).parse();
    environment.prepare(source, expression, true);
    var estimator = new Analysis(bounds, environment.overloads.keySet());
    long maximum = estimator.cost(expression);
    return new Estimate(
        0,
        maximum < 0 ? OptionalLong.empty() : OptionalLong.of(maximum),
        bounds,
        estimator.unknowns);
  }

  private static final class Analysis {
    private static final Set<String> FIXED_CALLS =
        Set.of(
            "+",
            "-",
            "neg",
            "*",
            "/",
            "%",
            "==",
            "!=",
            "<",
            "<=",
            ">",
            ">=",
            "!",
            "&&",
            "||",
            "in",
            "@not_strictly_false",
            "size",
            "type",
            "dyn",
            "int",
            "uint",
            "double",
            "bool",
            "string",
            "bytes",
            "timestamp",
            "duration",
            "contains",
            "startsWith",
            "endsWith",
            "matches",
            "value",
            "hasValue",
            "or",
            "orValue",
            "optional.of",
            "optional.none",
            "optional.ofNonZeroValue",
            "getFullYear",
            "getMonth",
            "getDayOfYear",
            "getDate",
            "getDayOfMonth",
            "getDayOfWeek",
            "getHours",
            "getMinutes",
            "getSeconds",
            "getMilliseconds");
    private final Map<String, Long> bounds;
    private final Set<String> hostFunctions;
    private final Set<String> unknowns = new LinkedHashSet<>();
    private final Deque<Set<String>> scopes = new ArrayDeque<>();

    Analysis(Map<String, Long> bounds, Set<String> hostFunctions) {
      this.bounds = bounds;
      this.hostFunctions = hostFunctions;
    }

    private long unknown(String reason) {
      unknowns.add(reason);
      return -1;
    }

    private long plus(long a, long b) {
      if (a < 0 || b < 0) return -1;
      if (Long.MAX_VALUE - a < b) return unknown("operation count exceeds long range");
      return a + b;
    }

    private long times(long a, long b) {
      if (a < 0 || b < 0) return -1;
      if (a != 0 && b > Long.MAX_VALUE / a) return unknown("operation count exceeds long range");
      return a * b;
    }

    private long cost(ExprNode node) {
      if (node.fold != null) return node.fold.cost();
      return switch (node.kind) {
        case CONSTANT, IDENT -> 1;
        case BLOCK, BLOCK_INDEX -> unknown("explicit lazy block cost is not modeled");
        case OBJECT -> unknown("application object constructor: " + node.name);
        case CALL -> {
          if (hostFunctions.contains(node.name)) yield unknown("host function: " + node.name);
          if (!FIXED_CALLS.contains(node.name))
            yield unknown("function cost is not modeled: " + node.name);
          // Runtime '+' charges proportionally to operand lengths when both operands are String
          // or both are Bytes (Functions.apply, commit 86fb114); the operand lengths are not
          // bounded by node data alone, so an unfoldable concatenation must not be certified as a
          // finite per-node tick. Constant-folded concatenations return earlier via node.fold.
          if (maybeTextConcat(node))
            yield unknown("string/bytes concatenation length is not bounded");
          yield children(node, 1);
        }
        case CONDITIONAL -> {
          long condition = cost(node.children[0]),
              yes = cost(node.children[1]),
              no = cost(node.children[2]);
          yield plus(1, plus(condition, yes < 0 || no < 0 ? -1 : Math.max(yes, no)));
        }
        case MACRO -> macro(node);
        case COMPREHENSION -> {
          long range = cost(node.children[0]);
          long size = size(node.children[0]);
          long initial = cost(node.children[1]);
          String[] names = node.names();
          long condition = scopedCost(node.children[2], names);
          long step = scopedCost(node.children[3], names);
          // Non-OwnedList ranges charge a snapshot copy before the first iteration tick.
          yield plus(
              1,
              plus(
                  range,
                  plus(
                      initial,
                      plus(
                          size,
                          plus(
                              times(size, plus(1, plus(condition, step))),
                              plus(
                                  condition,
                                  scopedCost(node.children[4], new String[] {names[0]})))))));
        }
        default -> children(node, 1);
      };
    }

    private long children(ExprNode node, long base) {
      for (ExprNode child : node.children) base = plus(base, cost(child));
      return base;
    }

    // Whether a binary '+' could feed the runtime's length-proportional String/Bytes charge
    // (Functions.apply). The charge fires only when both operands are String or both are Bytes, so
    // reporting unbounded is required unless each operand is PROVABLY non-text at plan time. The
    // runtime does not validate activation binding values against declared variable types, so a
    // host
    // can bind a String or Bytes under any declared type and the runtime '+' charges by runtime
    // class; the checker-assigned static type is therefore not proof of the runtime type, and an
    // identifier, select, index, call, macro or comprehension result may all carry such a value.
    // Only a constant (literal or folded subtree, whose value is fixed at plan time) or a list/map
    // literal (which always produces a collection) is provably non-text. A folded '+' itself never
    // reaches here: cost() returns node.fold.cost() for it. The checker requires every '+' CALL to
    // have exactly two arguments, so node.children[0]/[1] are always present here.
    private static boolean maybeTextConcat(ExprNode node) {
      return node.name.equals("+") && maybeText(node.children[0]) && maybeText(node.children[1]);
    }

    private static boolean maybeText(ExprNode operand) {
      // A folded subtree's value is fixed at plan time, so inspect it directly.
      if (operand.fold != null) {
        Object value = operand.fold.value();
        return value instanceof String || value instanceof Bytes;
      }
      return switch (operand.kind) {
        // A constant literal's value is fixed at plan time; list/map literals always produce
        // collections, never String/Bytes. All other operands may carry a type-confused binding.
        case CONSTANT -> operand.value instanceof String || operand.value instanceof Bytes;
        case LIST, MAP -> false;
        default -> true;
      };
    }

    private long macro(ExprNode node) {
      if (node.name.equals("has")) return children(node, 1);
      String[] names = node.names();
      long range = cost(node.children[0]);
      if (node.name.equals("bind"))
        return plus(1, plus(range, scopedCost(node.children[1], names)));
      boolean optional = node.name.equals("optMap") || node.name.equals("optFlatMap");
      long size = optional ? 1 : size(node.children[0]);
      if (size == 0) return plus(1, range);
      long body = 1;
      for (int i = 1; i < node.children.length; i++)
        body = plus(body, scopedCost(node.children[i], names));
      // Non-OwnedList ranges charge a snapshot copy before the first iteration tick; optMap
      // and optFlatMap bypass HostCollections.range entirely so they pay no snapshot charge.
      long snapshot = optional ? 0 : size;
      long result = plus(1, plus(range, plus(snapshot, times(size, body))));
      // transformMapEntry merges each step's entry map through NumericKeyMap.mergeEntries, which
      // charges one tick per entry. A map literal bounds that count; otherwise the entries
      // expression is sized in the macro's binder scope, so an iteration variable never borrows
      // the caller bound of a shadowed activation name and leaves the maximum absent instead.
      if (node.name.equals("transformMapEntry"))
        result =
            plus(result, times(size, scopedSize(node.children[node.children.length - 1], names)));
      // Runtime sortBy charges each comparison. n² conservatively bounds the JDK sort's
      // comparisons without assuming input order or a particular TimSort merge schedule.
      return node.name.equals("sortBy") ? plus(result, times(size, size)) : result;
    }

    private long scopedCost(ExprNode node, String[] names) {
      scopes.push(Set.copyOf(Arrays.asList(names)));
      try {
        return cost(node);
      } finally {
        scopes.pop();
      }
    }

    private long scopedSize(ExprNode node, String[] names) {
      scopes.push(Set.copyOf(Arrays.asList(names)));
      try {
        return size(node);
      } finally {
        scopes.pop();
      }
    }

    private long size(ExprNode node) {
      Object value = node.fold == null ? node.value : node.fold.value();
      if (value instanceof Collection<?> collection) return collection.size();
      if (value instanceof Map<?, ?> map) return map.size();
      if (node.kind == ExprNode.Kind.LIST) return node.children.length;
      if (node.kind == ExprNode.Kind.MAP) return node.children.length / 2;
      String name = node.qualifiedName();
      if (name != null) {
        String root = name.split("\\.", 2)[0];
        for (Set<String> scope : scopes)
          if (scope.contains(root)) return unknown("local collection size: " + name);
      }
      Long bound = name == null ? null : bounds.get(name);
      return bound == null
          ? unknown("collection size: " + (name == null ? "expression" : name))
          : bound;
    }
  }
}
