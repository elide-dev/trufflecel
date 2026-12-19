package dev.trufflecel;

import com.oracle.truffle.api.frame.VirtualFrame;
import java.util.*;
import org.jspecify.annotations.Nullable;

/**
 * Plan-time validation and constant folding. Every program is analyzed the same way: literal
 * validators run, constant regular expressions are compiled into their call nodes, and pure closed
 * subtrees are evaluated once with a counting budget. A subtree that always produces the same value
 * is recorded as a {@link Fold}; one that always fails is recorded with the exception it raises, so
 * evaluation reports the same category at the same budget cost without doing the work again.
 *
 * <p>Only the reporting policy varies. With {@link Environment.Validation#DEFERRED} the folds stay
 * silent and evaluation semantics are unchanged. With {@link Environment.Validation#STRICT} every
 * failure that occurs on every evaluation path, and every validator finding, is reported from
 * {@code compile}; laziness ({@code &&}, {@code ||}, {@code ?:}, macro bodies, optional fallbacks,
 * lazy block slots) and unknown precedence (a sibling that may be unknown wins over an error) are
 * respected, so a reported failure is one that no activation can avoid.
 *
 * <p>Analysis is one allocation-free traversal that records each node's purity and the depth of the
 * innermost binder any identifier in its subtree refers to; a subtree is closed when every
 * identifier it reads is bound inside it. The folding traversal runs only when some closed pure
 * subtree or host function call exists, so programs with nothing to fold pay almost nothing.
 */
final class Optimizer {
  /** A folded subtree: its value or its certain failure, and the budget the subtree consumed. */
  record Fold(@Nullable Object value, @Nullable CelException error, long cost) {}

  // Folded aggregates live in the AST (and the image heap), so their size is capped separately
  // from the evaluation budget that bounds the work of producing them.
  static final int MAX_WEIGHT = 4096;

  // Packed per-node analysis: bit 0 is purity, the rest is the binding depth plus two, so that an
  // unbound identifier (-1) and the "no identifiers" sentinel both fit.
  private static final int NO_IDENTIFIERS = 1 << 28, UNBOUND = -1;

  // Names with standard or extension overloads dispatch before a host binding of the same name,
  // so a static argument check against the host declaration would not describe evaluation. The
  // Checker mirrors this set for its single-global host fast path.
  static final Set<String> STANDARD =
      Set.of(
          "!",
          "neg",
          "hasValue",
          "value",
          "optional.of",
          "optional.ofNonZeroValue",
          "optional.none",
          "dyn",
          "type",
          "size",
          "int",
          "uint",
          "double",
          "bool",
          "string",
          "bytes",
          "timestamp",
          "duration",
          "==",
          "!=",
          "<",
          "<=",
          ">",
          ">=",
          "+",
          "-",
          "*",
          "/",
          "%",
          "in",
          "contains",
          "startsWith",
          "endsWith",
          "matches");

  private static final Set<String> NESTING =
      Set.of(
          "all",
          "exists",
          "exists_one",
          "existsOne",
          "map",
          "filter",
          "transformList",
          "transformMap",
          "transformMapEntry",
          "sortBy",
          "bind");

  private final Environment env;
  private final String source;
  private final boolean strict;
  private @Nullable List<CelException.Issue> issues;
  // Validator findings already issued by analyze(), keyed by code and message, so a failure
  // captured on a foldable ancestor's Fold is not re-reported at the ancestor's offset.
  private @Nullable Set<String> reported;
  // Lexical scope of binder variables and the depth that bound them; only binders allocate it.
  private String @Nullable [] scopeNames;
  private int @Nullable [] scopeDepths;
  private int scopeSize;
  private int bindDepth;
  // Results of the most recent analyze call, read by the caller before analyzing a sibling.
  private int minDepth;
  private boolean pure;
  // Whether any closed pure subtree or host function call makes the folding traversal necessary.
  private boolean candidates;
  // Total plan-time evaluation work, so that nested retries cannot multiply the budget.
  private long allowance;

  private Optimizer(Environment env, String source) {
    this.env = env;
    this.source = source;
    strict = env.validation == Environment.Validation.STRICT;
    allowance = env.budget;
  }

  /** Validate and fold a checked tree in place; the root may be replaced. */
  static ExprNode optimize(ExprNode root, Environment env, String source) {
    var optimizer = new Optimizer(env, source);
    ExprNode result = optimizer.analyze(root, 0, 0);
    if (optimizer.candidates) optimizer.fold(result, 0, true);
    if (optimizer.issues != null) {
      optimizer.issues.sort(Comparator.comparingInt(CelException.Issue::offset));
      throw new CelException(optimizer.issues);
    }
    return result;
  }

  /** Policy conditions can be hidden under a folded parent; share one bounded analysis budget. */
  // NullAway: plan-time evaluation executes a closed subtree without a frame (no frame locals).
  @SuppressWarnings("NullAway")
  static @Nullable Boolean constantBoolean(ExprNode node, EvalContext context) {
    if (node.kind == ExprNode.Kind.CONSTANT && node.value instanceof Boolean value) return value;
    if (node.fold != null && node.fold.value() instanceof Boolean value) return value;
    if ((node.analysis & 1) == 0 || !context.canCharge(1)) return null;
    var free = new HashSet<String>();
    node.free(Set.of(), free);
    if (!free.isEmpty()) return null;
    node.resolveLocals(new ArrayList<>(), null);
    node.resolveLazyBindings(Map.of());
    try {
      Object value = node.execute(null, context);
      return value instanceof Boolean result ? result : null;
    } catch (CelException error) {
      // A failure (including exhausted analysis budget) is not a known Boolean result.
      return null;
    }
  }

  /**
   * Determines a condition's constant boolean value before the full optimization pass. The analysis
   * bits that {@link #constantBoolean} relies on are set by {@code analyze} during {@link
   * #optimize}, which runs only after rule compilation. This method analyzes a clone so the
   * original tree is left untouched for the later full pass, then delegates to {@link
   * #constantBoolean}. Closed pure subtrees such as {@code 1 < 2} or {@code mode == "prod"} (where
   * {@code mode} is an environment constant rewritten to a literal by the Checker) are recognized
   * as statically true or false, mirroring the fold-aware analysis performed after optimization.
   */
  // NullAway: plan-time evaluation executes a closed subtree without a frame (no frame locals).
  @SuppressWarnings("NullAway")
  static @Nullable Boolean staticBoolean(ExprNode node, Environment env) {
    if (node.kind == ExprNode.Kind.CONSTANT && node.value instanceof Boolean value) return value;
    ExprNode clone = com.oracle.truffle.api.nodes.NodeUtil.cloneNode(node);
    // Conditions reaching this point were already strict-checked by PolicyCompiler.expression
    // (mirroring Environment.prepare's pass), so the non-strict re-check below never throws for a
    // pre-validated clone; it merely resolves qualified names (e.g. environment constants) to
    // CONSTANT nodes in place. foldable's closure check then determines static availability.
    new Checker(env, env.variables, false).check(clone, Map.of());
    var optimizer = new Optimizer(env, "");
    ExprNode analyzed = optimizer.analyze(clone, 0, 0);
    // The Checker resolves qualified names to CONSTANT nodes in place, leaving orphaned
    // SELECT/IDENT children that constantBoolean's free-variable check would misreport. Use
    // foldable, which relies on analyze's binding-depth tracking (skipping CONSTANT children).
    if (!foldable(analyzed, 0)) return null;
    var context = new EvalContext.Scoped(env, Map.of());
    analyzed.resolveLocals(new ArrayList<>(), null);
    analyzed.resolveLazyBindings(Map.of());
    try {
      Object value = analyzed.execute(null, context);
      return value instanceof Boolean result ? result : null;
    } catch (CelException error) {
      return null;
    }
  }

  /** Replace annotated subtrees with their prebuilt results; used for uninstrumented targets. */
  static ExprNode rewrite(ExprNode node) {
    if (node.fold != null) return new Folded(node);
    for (int i = 0; i < node.children.length; i++)
      node.setChildBeforeAdoption(i, rewrite(node.children[i]));
    return node;
  }

  private void issue(CelException.Code code, String message, ExprNode node) {
    if (issues == null) issues = new ArrayList<>();
    if (issues.size() < CelException.MAX_ISSUES)
      issues.add(node.issue(code, message).locate(source));
  }

  // Qualified names resolved to identifiers or constants keep parsed children that never execute.
  private static boolean leaf(ExprNode n) {
    return n.kind == ExprNode.Kind.IDENT || n.kind == ExprNode.Kind.CONSTANT;
  }

  private static int pack(int minDepth, boolean pure) {
    return (minDepth + 2) << 1 | (pure ? 1 : 0);
  }

  private static boolean foldable(ExprNode n, int depth) {
    return (n.analysis & 1) != 0 && (n.analysis >>> 1) - 2 > depth;
  }

  // TruffleCEL imports cel.@lazyBind as a macro. Other producers encode a binding as
  // a zero-iteration comprehension whose result sees the initialized accumulator.
  private static boolean isBind(ExprNode n) {
    if (n.kind == ExprNode.Kind.MACRO) return n.name.equals("bind");
    if (n.kind != ExprNode.Kind.COMPREHENSION) return false;
    String[] names = n.names();
    return names[1].equals("#unused")
        && n.children[0].kind == ExprNode.Kind.LIST
        && n.children[0].children.length == 0
        && n.children[2].kind == ExprNode.Kind.CONSTANT
        && Boolean.FALSE.equals(n.children[2].value)
        && n.children[3].kind == ExprNode.Kind.IDENT
        && n.children[3].name.equals(names[0]);
  }

  /**
   * Validators, analysis and constant-pattern precompilation in one post-order traversal. {@code
   * depth} counts the binders enclosing {@code n}; the result is left in {@link #minDepth} and
   * {@link #pure} and packed into the node.
   */
  private ExprNode analyze(ExprNode n, int depth, int nesting) {
    if (n.kind == ExprNode.Kind.IDENT) return record(n, binding(n.name), true);
    if (n.kind == ExprNode.Kind.CONSTANT)
      return record(n, NO_IDENTIFIERS, !(n.value instanceof Unknown));
    // Ordinary calls introduce no binders or aggregate validators. With no host bindings or
    // strict literal checks, only matches needs preparation beyond its children's analysis.
    if (n.kind == ExprNode.Kind.CALL
        && !strict
        && env.functions.isEmpty()
        && !n.name.equals("matches")) {
      int min = children(n, 0, n.children.length, depth, nesting);
      boolean clean = pure;
      if (clean && min > depth) candidates = true;
      return record(n, min, clean);
    }
    if (n.kind == ExprNode.Kind.COMPREHENSION
        || (n.kind == ExprNode.Kind.MACRO && NESTING.contains(n.name))) {
      nesting++;
      if (env.comprehensionNesting > 0 && nesting > env.comprehensionNesting)
        issue(CelException.Code.RESOURCE_EXHAUSTED, "comprehension nesting limit exceeded", n);
    }
    boolean binding = env.bindNesting >= 0 && isBind(n);
    if (binding) {
      bindDepth++;
      if (bindDepth > env.bindNesting)
        issue(CelException.Code.RESOURCE_EXHAUSTED, "cel.bind nesting limit exceeded", n);
    }
    if (env.homogeneousLiterals) {
      if (n.kind == ExprNode.Kind.LIST) uniform(n.children, 0, 1, "list element");
      if (n.kind == ExprNode.Kind.MAP) {
        uniform(n.children, 0, 2, "map key");
        uniform(n.children, 1, 2, "map value");
      }
    }
    int min = NO_IDENTIFIERS;
    boolean clean = true;
    switch (n.kind) {
      case BLOCK_INDEX -> clean = false;
      case MACRO -> {
        if (n.name.equals("has")) {
          min = children(n, 0, 1, depth, nesting);
          clean = pure;
        } else {
          min = children(n, 0, 1, depth, nesting);
          clean = pure;
          String[] variables = n.names();
          int outer = scopeSize;
          for (String variable : variables) bind(variable, depth + 1);
          min = Math.min(min, children(n, 1, n.children.length, depth + 1, nesting));
          clean &= pure;
          scopeSize = outer;
        }
      }
      case COMPREHENSION -> {
        String[] variables = n.names();
        min = children(n, 0, 2, depth, nesting);
        clean = pure;
        int outer = scopeSize;
        for (String variable : variables) if (!variable.isEmpty()) bind(variable, depth + 1);
        min = Math.min(min, children(n, 2, 4, depth + 1, nesting));
        clean &= pure;
        scopeSize = outer;
        bind(variables[0], depth + 1);
        min = Math.min(min, children(n, 4, 5, depth + 1, nesting));
        clean &= pure;
        scopeSize = outer;
      }
      default -> {
        min = children(n, 0, n.children.length, depth, nesting);
        clean = pure;
      }
    }
    switch (n.kind) {
      case BLOCK, OBJECT -> clean = false;
      case SELECT -> clean &= !n.extensionSelect && n.fieldPlan == null;
      case CALL -> {
        boolean host = env.functions.containsKey(n.name);
        if (host) candidates = true;
        clean &= !host;
      }
      default -> {}
    }
    // STRICT literal validation: timestamp('...')/duration('...') with a constant string argument.
    // The builtin converter is only on the evaluation path when no registered host overload wins
    // dispatch for the argument; when a host binding matches (refining the constant through the
    // same ObjectType adapters as FunctionOverloads.select) the builtin is never reached, so its
    // parse failure is not a failure on any evaluation path and must not be reported. When no host
    // binding matches the builtin remains the runtime fallback, so the validator still runs and
    // rejects literals the builtin cannot parse. Mirrors the !customOverloads guard used by the
    // matches precompilation below, refined to "host overload actually wins this call".
    if (strict && literalConversion(n) && !hostOverloadAcceptsConstant(n)) {
      try {
        Functions.apply(n.name, new Object[] {n.children[0].value}, env);
      } catch (CelException e) {
        issue(e.code(), Objects.requireNonNull(e.getMessage()), n);
        remember(e);
      }
    }
    if (n.kind == ExprNode.Kind.CALL
        && !n.customOverloads
        && n.name.equals("matches")
        && n.children.length == 2
        && n.children[1].kind == ExprNode.Kind.CONSTANT
        && n.children[1].value instanceof String pattern) {
      try {
        n = new MatchesNode(n, Regex.compile(pattern, env), null);
      } catch (CelException e) {
        if (e.code() == CelException.Code.RESOURCE_EXHAUSTED)
          throw new CelException(
              List.of(n.children[1].issue(e.code(), e.issues().get(0).message())));
        if (strict) {
          issue(e.code(), Objects.requireNonNull(e.getMessage()), n.children[1]);
          remember(e);
        }
        n = new MatchesNode(n, null, e);
      }
    }
    if (clean && min > depth) candidates = true;
    if (binding) bindDepth--;
    return record(n, min, clean);
  }

  /**
   * Analyze children {@code [from, to)} at {@code depth}; leaves the conjunction in {@link #pure}.
   */
  private int children(ExprNode n, int from, int to, int depth, int nesting) {
    int min = NO_IDENTIFIERS;
    boolean clean = true;
    for (int i = from; i < to; i++) {
      n.setChildBeforeAdoption(i, analyze(n.children[i], depth, nesting));
      min = Math.min(min, minDepth);
      clean &= pure;
    }
    pure = clean;
    return min;
  }

  private ExprNode record(ExprNode n, int min, boolean clean) {
    n.analysis = pack(min, clean);
    minDepth = min;
    pure = clean;
    return n;
  }

  private void bind(String name, int depth) {
    String[] names = scopeNames;
    int[] depths;
    if (names == null) {
      names = new String[8];
      depths = new int[8];
    } else {
      // Both scope arrays are allocated and grown together.
      depths = Objects.requireNonNull(scopeDepths);
      if (scopeSize == names.length) {
        names = Arrays.copyOf(names, scopeSize * 2);
        depths = Arrays.copyOf(depths, scopeSize * 2);
      }
    }
    names[scopeSize] = name;
    depths[scopeSize++] = depth;
    scopeNames = names;
    scopeDepths = depths;
  }

  /** The depth of the innermost binder of {@code name}, or {@link #UNBOUND} for a free variable. */
  private int binding(String name) {
    if (scopeSize == 0) return UNBOUND;
    String[] names = Objects.requireNonNull(scopeNames);
    int[] depths = Objects.requireNonNull(scopeDepths);
    for (int i = scopeSize - 1; i >= 0; i--) if (names[i].equals(name)) return depths[i];
    return UNBOUND;
  }

  private void uniform(ExprNode[] children, int start, int step, String what) {
    CelType expected = null;
    for (int i = start; i < children.length; i += step) {
      ExprNode child = children[i];
      // Every aggregate entry was type checked, under either policy, before validation runs.
      CelType type = Objects.requireNonNull(child.checkedType).finish();
      if (child.optionalEntry) type = Checker.parameter(type, 0);
      if (type.isDyn()) continue;
      if (expected == null) expected = type;
      else if (!expected.equals(type))
        issue(
            CelException.Code.TYPE,
            "heterogeneous " + what + ": expected " + expected + ", found " + type,
            child);
    }
  }

  // Fold the outermost closed subtrees; report certain failures on strictly evaluated paths.
  private void fold(ExprNode n, int depth, boolean strictPath) {
    if (leaf(n)) return;
    if (foldable(n, depth) && attempt(n)) {
      if (Objects.requireNonNull(n.fold).error() != null) report(n, strictPath);
      return;
    }
    for (int i = 0; i < n.children.length; i++)
      fold(n.children[i], childDepth(n, i, depth), strictPath && strictPosition(n, i, depth));
    if (n.kind == ExprNode.Kind.CALL && n.children.length > 0) hostOverload(n, strictPath);
  }

  /** Binder bodies sit one binder deeper than the binder's range ({@code has} has only one). */
  private static int childDepth(ExprNode n, int i, int depth) {
    return switch (n.kind) {
      case MACRO -> i == 0 ? depth : depth + 1;
      case COMPREHENSION -> i < 2 ? depth : depth + 1;
      default -> depth;
    };
  }

  // NullAway: plan-time evaluation executes a closed subtree without a frame (no frame locals).
  @SuppressWarnings("NullAway")
  private boolean attempt(ExprNode n) {
    if (allowance <= 0) return false;
    // Each closed subtree starts with an empty activation; lexical slot numbers must be
    // relative to that subtree rather than to any surrounding source comprehension.
    n.resolveLocals(new ArrayList<>(), null);
    n.resolveLazyBindings(Map.of());
    var context = new EvalContext.Scoped(env, Map.of());
    Object value = null;
    CelException error = null;
    try {
      value = n.execute(null, context);
    } catch (CelException e) {
      if (e.code() == CelException.Code.RESOURCE_EXHAUSTED) {
        allowance -= context.charged();
        return false;
      }
      error = e;
    }
    long cost = context.charged();
    allowance -= cost;
    if (error == null && weight(value) > MAX_WEIGHT) return false;
    n.fold = new Fold(value, error, cost);
    return true;
  }

  private static long weight(Object value) {
    return weight(value, 0);
  }

  // A pure comprehension whose loop step wraps the accumulator in list literals can build values
  // nested deeper than the host stack tolerates, so the plan-time fold's structural weight must
  // stop descending before overflowing. Returning a value just above MAX_WEIGHT skips folding
  // (and avoids Long overflow) rather than persisting an attacker-built value into the AST.
  private static long weight(Object value, int depth) {
    if (depth > Values.VALUES_DEPTH_LIMIT) return MAX_WEIGHT + 1L;
    if (value instanceof String s) return 1L + s.length() / 16;
    if (value instanceof Bytes b) return 1L + b.size() / 16;
    if (value instanceof OptionalValue o)
      return 1 + (o.present() ? weight(o.value(), depth + 1) : 0);
    long total = 1;
    if (value instanceof List<?> list) for (Object item : list) total += weight(item, depth + 1);
    if (value instanceof Map<?, ?> map)
      for (var entry : map.entrySet())
        total += weight(entry.getKey(), depth + 1) + weight(entry.getValue(), depth + 1);
    return total;
  }

  private void report(ExprNode n, boolean strictPath) {
    if (!strict) return;
    // Called only for a fold that captured a failure.
    CelException error = Objects.requireNonNull(Objects.requireNonNull(n.fold).error());
    // The literal validators already reported this pattern or conversion. The folded node may be
    // the defect itself (a flat matches/timestamp/duration call), or a foldable ancestor (an
    // all-constant list, map or select, or a matches call whose receiver threw) that captured the
    // inner node's fresh exception on its own Fold. Dedupe the ancestor by code and message,
    // since the fold-time exception is a fresh instance with no shared identity.
    //
    // The literal conversion validator above runs precisely for the foldable timestamp/duration
    // calls that reach this dedupe (a host overload on the name makes the call impure, so it is
    // never folded and never reaches report; without a host overload the validator always ran), so
    // literalConversion(n) still suppresses only defects the validator already reported.
    if ((n instanceof MatchesNode matches && matches.error == error)
        || literalConversion(n)
        || alreadyReported(error)) return;
    if (strictPath) issue(error.code(), error.issues().get(0).message(), n);
  }

  /** {@code timestamp('...')} and {@code duration('...')} are validated regardless of position. */
  private static boolean literalConversion(ExprNode n) {
    return n.kind == ExprNode.Kind.CALL
        && (n.name.equals("timestamp") || n.name.equals("duration"))
        && n.children.length == 1
        && n.children[0].kind == ExprNode.Kind.CONSTANT
        && n.children[0].value instanceof String;
  }

  /**
   * Whether a registered host overload accepts {@code n}'s constant string argument and therefore
   * wins runtime dispatch, so the builtin converter is never reached. Mirrors the single-argument
   * refinement performed by {@link FunctionOverloads#select} (adapter refinement through {@link
   * Environment#runtimeObjectTypes}, then {@link FunctionOverloads#matches} for each registered
   * signature), so the plan-time decision to skip the builtin literal validator matches the runtime
   * decision to dispatch to the host binding instead of the builtin. Called only for nodes
   * satisfying {@link #literalConversion}.
   */
  private boolean hostOverloadAcceptsConstant(ExprNode n) {
    var signatures = env.overloads.get(n.name);
    if (signatures == null) return false;
    // literalConversion guarantees the child is a CONSTANT holding a non-null String.
    Object argument = Objects.requireNonNull(n.children[0].value);
    CelType type = Values.type(argument);
    for (ObjectType adapter : env.runtimeObjectTypes)
      if (adapter.accepts(argument)) {
        type = CelType.of(adapter.name());
        break;
      }
    var types = List.of(type);
    boolean receiver = Boolean.TRUE.equals(n.value);
    for (var signature : signatures)
      if (FunctionOverloads.matches(signature, receiver, types)) return true;
    return false;
  }

  /** Remember a validator finding so a captured fold failure with the same defect is suppressed. */
  private void remember(CelException error) {
    if (reported == null) reported = new HashSet<>();
    reported.add(validatorKey(error));
  }

  /** Whether {@code analyze} already issued a validator finding with this code and message. */
  private boolean alreadyReported(CelException error) {
    return reported != null && reported.contains(validatorKey(error));
  }

  /** A stable key for a validator finding; the fold-time exception is a fresh instance. */
  private static String validatorKey(CelException error) {
    return error.code().name() + "\n" + error.issues().get(0).message();
  }

  /** Whether an error in child {@code i} propagates from {@code n} whatever its siblings yield. */
  private boolean strictPosition(ExprNode n, int i, int depth) {
    return switch (n.kind) {
      case CALL -> {
        boolean nonStrict = false;
        for (var signature : env.overloads.getOrDefault(n.name, List.of()))
          nonStrict |= signature.nonStrict();
        yield !nonStrict
            && switch (n.name) {
              case "&&", "||", "@not_strictly_false" -> false;
              case "or", "orValue" -> i == 0;
              default -> siblingsConstant(n, i, depth);
            };
      }
      case CONDITIONAL -> i == 0;
      case MACRO -> n.name.equals("bind") ? i == 1 : n.name.equals("has") || i == 0;
      case COMPREHENSION -> i != 2 && i != 3;
      case BLOCK -> i == n.children.length - 1;
      // INDEX and aggregate literals defer a child's captured error and yield Unknown when any
      // sibling is Unknown, so an error is certain only when every sibling is foldable.
      case INDEX, LIST, MAP, OBJECT -> siblingsConstant(n, i, depth);
      default -> true;
    };
  }

  // Call arguments are evaluated together and an unknown sibling wins over an error; the same
  // precedence holds for an index and the elements/entries of list, map and object literals.
  private static boolean siblingsConstant(ExprNode n, int i, int depth) {
    for (int j = 0; j < n.children.length; j++)
      if (j != i && !foldable(n.children[j], depth)) return false;
    return true;
  }

  /** A host function whose constant arguments no declared signature accepts always fails. */
  private void hostOverload(ExprNode n, boolean strictPath) {
    Environment.FunctionBinding binding = env.functions.get(n.name);
    if (binding == null
        || STANDARD.contains(n.name)
        || n.name.startsWith("get")
        || ExtensionFunctions.supports(n.name)) return;
    long cost = 1;
    var types = new ArrayList<CelType>();
    for (ExprNode child : n.children) {
      Object value;
      if (child.fold != null) {
        if (child.fold.error() != null) return;
        value = child.fold.value();
        cost += child.fold.cost();
      } else if (child.kind == ExprNode.Kind.CONSTANT && !(child.value instanceof Unknown)) {
        value = child.value;
        cost++;
      } else return;
      // A fold without an error always holds a CEL value; constants were parsed with one.
      Object argument = Objects.requireNonNull(value);
      CelType type = Values.type(argument);
      // Plan-time matching mirrors the runtime dispatch: multi-signature or receiver bindings
      // dispatch through FunctionOverloads.select, which refines each argument via adapters and
      // rewrites unregistered dyn values to "@unregistered"; single-global host bindings dispatch
      // through Functions.applyHost, which matches only Values.type. Refine the same way here so
      // a constant call folded to NO_OVERLOAD always fails at evaluation too. Constant arguments
      // reaching here are always typed scalars (parser literals) or standard fold values, never
      // dyn, Unknown (excluded above), or a folded CelException (errors return early), so only the
      // adapter refinement applies at plan time.
      //
      // hostOverload only folds non-standard names (the early return above bails for standard,
      // get*, and extension names), so the refined `types` list is the complete picture here — a
      // non-standard custom-overload call with no refined match has no builtin to fall back to and
      // fails at runtime too. The standard- and extension-name case is handled in Checker.call,
      // which keeps a separate refined list for custom-signature matching alongside the unrefined
      // static types used for the builtin fallback; that split is unnecessary here because the
      // gate above already excluded every name that has a builtin fallback.
      if (n.customOverloads) {
        for (ObjectType adapter : env.runtimeObjectTypes)
          if (adapter.accepts(argument)) {
            type = CelType.of(adapter.name());
            break;
          }
      }
      types.add(type);
    }
    boolean accepted = false;
    for (var signature : Objects.requireNonNull(env.overloads.get(n.name)))
      accepted |= FunctionOverloads.matches(signature, Boolean.TRUE.equals(n.value), types);
    if (accepted) return;
    n.fold = new Fold(null, Values.overload(n.name), cost);
    report(n, strictPath);
  }

  /** A constant subtree replaced by its value or its certain failure at the original cost. */
  static final class Folded extends ExprNode {
    // This discarded source subtree is immutable and is not a Truffle child of the fast target.
    private final ExprNode original;
    private final long cost;
    private final @Nullable CelException error;

    Folded(ExprNode original) {
      super(Kind.CONSTANT, "", fold(original).value(), original.offset);
      sourceRange(original.sourceStart, original.sourceEnd);
      copyLocation(original);
      statement = original.statement;
      checkedType = original.checkedType;
      this.original = original;
      cost = fold(original).cost();
      error = fold(original).error();
    }

    private static Fold fold(ExprNode original) {
      return Objects.requireNonNull(original.fold, "a Folded node replaces a folded subtree");
    }

    @Override
    void finishPlanning(@Nullable ExprNode owner) {
      super.finishPlanning(owner);
      // Created after template cloning, before this source copy can be shared by lazy targets.
      original.finishPlanning(null);
    }

    @Override
    ExprNode restoreTrace() {
      return com.oracle.truffle.api.nodes.NodeUtil.cloneNode(original).restoreTrace();
    }

    @Override
    // NullAway: a fold without an error always holds a CEL value; no check on this compiled path.
    @SuppressWarnings("NullAway")
    Object doExecute(VirtualFrame frame, EvalContext ctx) {
      ctx.charge(cost);
      // A CEL error is ordinary compiled control flow; the prebuilt exception needs no boundary.
      if (error != null) throw error;
      return value;
    }
  }

  /** {@code matches} with a constant pattern compiled once; the operands are still evaluated. */
  static final class MatchesNode extends ExprNode {
    @Child private Regex.@Nullable MatchNode matcher;
    private final @Nullable CelException error;

    MatchesNode(ExprNode original, Regex.@Nullable Compiled pattern, @Nullable CelException error) {
      super(Kind.CALL, original.name, original.value, original.offset, original.children);
      sourceRange(original.sourceStart, original.sourceEnd);
      copyLocation(original);
      statement = original.statement;
      checkedType = original.checkedType;
      canonicalId = original.canonicalId;
      this.matcher = pattern == null ? null : new Regex.MatchNode(pattern);
      this.error =
          error == null
              ? null
              : error.at(errorOffset, canonicalId, errorLine, errorColumn, errorOffsetEncoding);
    }

    @Override
    // NullAway: matcher is null only when error is set, and error is thrown before the match.
    @SuppressWarnings("NullAway")
    Object doExecute(VirtualFrame frame, EvalContext ctx) {
      ctx.tick();
      Object text = null;
      CelException failure = null;
      try {
        text = children[0].execute(frame, ctx);
      } catch (CelException e) {
        if (e.code() == CelException.Code.RESOURCE_EXHAUSTED) throw e;
        failure = e;
      }
      // The pattern literal still consumes its budget; it can neither fail nor be unknown.
      children[1].execute(frame, ctx);
      if (text instanceof Unknown) return text;
      if (failure != null) throw failure;
      if (!(text instanceof String s)) throw Values.overload("matches");
      if (error != null) throw error;
      return matcher.find(s);
    }
  }
}
