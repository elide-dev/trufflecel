package dev.trufflecel;

import java.util.*;
import org.jspecify.annotations.Nullable;

sealed class EvalContext {
  final Environment environment;
  // Ordinary roots borrow their already allocated call arguments; scoped entries can hold a map.
  private final Object activation;
  private long remaining;
  private @Nullable EvaluationState evaluation;

  /** Only escaping or observable evaluation paths need lexical scopes and a budget owner. */
  static final class Scoped extends EvalContext {
    private final @Nullable String singleName;
    // Name/value pairs; allocated with owners on the first push. Slots below scopeSize hold the
    // pushed, non-null pairs, and popped slots are cleared to null.
    private @Nullable Object @Nullable [] scopes;
    private int scopeSize;
    private final @Nullable EvalContext budgetParent;

    /** The binding that pushed each scope pair, parallel to {@code scopes}; null if unowned. */
    private @Nullable WriteNode @Nullable [] owners;

    ExprNode.@Nullable BlockScope block;

    /** Remove the pair pushed by {@code node}, and anything above it, if it is on the stack. */
    // Scope ownership is AST node identity; equals would be a virtual call in compiled code.
    // NullAway: scopes is allocated whenever owners is.
    @SuppressWarnings({"ReferenceEquality", "NullAway"})
    private void truncateTo(WriteNode node) {
      if (owners == null) return;
      for (int pair = (scopeSize >> 1) - 1; pair >= 0; pair--) {
        if (owners[pair] != node) continue;
        while (scopeSize > pair * 2) {
          scopes[--scopeSize] = null;
          scopes[--scopeSize] = null;
          owners[scopeSize >> 1] = null;
        }
        return;
      }
    }

    Scoped(Environment environment, Object activation) {
      this(environment, null, activation);
    }

    Scoped(Environment environment, @Nullable String name, Object value) {
      super(environment, value);
      singleName = name;
      budgetParent = null;
    }

    private Scoped(EvalContext original) {
      super(original);
      if (original instanceof Scoped scoped) {
        singleName = scoped.singleName;
        scopes = scoped.scopes == null ? null : scoped.scopes.clone();
        owners = scoped.owners == null ? null : scoped.owners.clone();
        scopeSize = scoped.scopeSize;
        budgetParent = scoped.budgetParent == null ? original : scoped.budgetParent;
        block = scoped.block;
      } else {
        singleName = null;
        budgetParent = original;
      }
    }
  }

  final Scoped fork() {
    return new Scoped(this);
  }

  final ExprNode.@Nullable BlockScope block() {
    return ((Scoped) this).block;
  }

  EvalContext(Environment environment, Object activation) {
    this.environment = environment;
    this.activation = activation;
    remaining = environment.budget;
  }

  private EvalContext(EvalContext original) {
    environment = original.environment;
    activation = original.activation;
    remaining = environment.budget;
    evaluation = original.evaluation;
  }

  void configure(EvaluationOptions options) {
    evaluation = new EvaluationState(environment, options);
    remaining = evaluation.budget;
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> activationMap(Object activation) {
    return (Map<String, Object>) activation;
  }

  @SuppressWarnings("NullAway") // Scope slots below scopeSize hold non-null name/value pairs.
  @com.oracle.truffle.api.CompilerDirectives.TruffleBoundary
  Map<String, Object> visibleBindings() {
    var visible = new LinkedHashMap<String, Object>();
    Object binding = activation;
    Object value = null;
    if (activation instanceof Object[] arguments) {
      binding = arguments[0];
      value = arguments[1];
    } else if (this instanceof Scoped scoped && scoped.singleName != null) {
      binding = scoped.singleName;
      value = activation;
    }
    if (binding instanceof String name) visible.put(name, value);
    else if (binding instanceof BorrowedBindings borrowed) visible.putAll(borrowed.visible());
    else visible.putAll(activationMap(binding));
    if (this instanceof Scoped scoped) {
      for (int i = 0; i < scoped.scopeSize; i += 2) {
        Object local = scoped.scopes[i + 1];
        if (local instanceof PartialState.Slot slot) local = slot.value();
        visible.put(
            (String) scoped.scopes[i],
            local instanceof ExprNode.LazyBinding lazy ? lazy.display() : local);
      }
    }
    return Collections.unmodifiableMap(visible);
  }

  void tick() {
    charge(1);
  }

  /** Budget consumed so far by this root context; plan-time folding records it as node cost. */
  long charged() {
    if (this instanceof Scoped scoped && scoped.budgetParent != null)
      return scoped.budgetParent.chargedOwn();
    return chargedOwn();
  }

  private long chargedOwn() {
    return (evaluation == null ? environment.budget : evaluation.budget) - remaining;
  }

  boolean canCharge(long cost) {
    if (this instanceof Scoped scoped && scoped.budgetParent != null)
      return cost <= scoped.budgetParent.remaining;
    return cost <= remaining;
  }

  void charge(long cost) {
    // Keep root and parent dispatch separate: merging the virtual root with a loaded parent
    // forces escape analysis to materialize the root in compiled loops.
    if (this instanceof Scoped scoped && scoped.budgetParent != null)
      scoped.budgetParent.chargeOwn(cost);
    else chargeOwn(cost);
  }

  @com.oracle.truffle.api.CompilerDirectives.TruffleBoundary
  Object invoke(Environment.FunctionOverload signature, Object[] arguments) {
    var implementation = signature.binding().implementation();
    if (signature.lateBound() && evaluation != null) {
      var supplied = evaluation.functions.get(signature.id());
      if (supplied != null) implementation = supplied;
    }
    return FunctionOverloads.invoke(implementation, arguments);
  }

  @Nullable Attribute attribute() {
    return evaluation == null || evaluation.partial == null ? null : evaluation.partial.attribute;
  }

  /**
   * The container-walk state of the root read that established the current attribute path. Carried
   * alongside {@link #attribute()} so pattern matching uses the path's own walk state; {@code
   * false} outside partial evaluation.
   */
  boolean walked() {
    return evaluation != null && evaluation.partial != null && evaluation.partial.walked;
  }

  void attribute(@Nullable Attribute attribute) {
    if (evaluation != null && evaluation.partial != null) evaluation.partial.attribute = attribute;
  }

  /**
   * Restore a saved attribute <em>and</em> the walk state of the root read that produced it, so a
   * {@link PartialState.Slot}, {@code cel.bind} or {@code cel.block} cache, or comprehension
   * range/accumulator path is pattern-matched with the root read's walk state rather than whichever
   * root read happened to run most recently.
   */
  void attribute(@Nullable Attribute attribute, boolean walked) {
    if (evaluation != null && evaluation.partial != null) {
      evaluation.partial.attribute = attribute;
      evaluation.partial.walked = walked;
    }
  }

  Object consume(Object value) {
    return evaluation == null || evaluation.partial == null
        ? value
        : evaluation.partial.consume(value);
  }

  Object attributeRead(@Nullable Attribute path, boolean presence) {
    return evaluation == null || evaluation.partial == null
        ? PartialState.NONE
        : evaluation.partial.override(path, presence);
  }

  /** Carries or rethrows a failed attribute read; see {@link PartialState#missing}. */
  Object missing(@Nullable Attribute path, CelException error, boolean presence) {
    if (evaluation == null || evaluation.partial == null) throw error;
    return evaluation.partial.missing(path, error, presence);
  }

  /**
   * Returns an {@link Unknown} for a failed presence test when the queried path is unresolved and
   * overlaps a declared unknown pattern, else {@code null} so the caller keeps the definitive
   * boolean. Declines outside partial evaluation; see {@link PartialState#unknownPresence}.
   */
  @Nullable Object unknownPresence(@Nullable Attribute path) {
    if (evaluation == null || evaluation.partial == null) return null;
    return evaluation.partial.unknownPresence(path);
  }

  @com.oracle.truffle.api.CompilerDirectives.TruffleBoundary
  static @Nullable Attribute qualify(@Nullable Attribute parent, @Nullable Object qualifier) {
    if (parent == null) return null;
    if (qualifier instanceof Integer number) qualifier = number.longValue();
    if (qualifier instanceof Double number) {
      if (!Double.isFinite(number) || number != (long) number.doubleValue()) return null;
      qualifier = (long) number.doubleValue();
    }
    if (!(qualifier instanceof String
        || qualifier instanceof Long
        || qualifier instanceof UInt
        || qualifier instanceof Boolean)) return null;
    return parent.qualify(qualifier);
  }

  Object iterationValue(Object value, @Nullable Attribute path) {
    Object override = attributeRead(path, false);
    return override == PartialState.NONE ? value : override;
  }

  Object store(Object value) {
    Attribute path = attribute();
    return path == null ? value : new PartialState.Slot(value, path, walked());
  }

  Object readStored(Object value) {
    if (value instanceof PartialState.Slot slot) {
      attribute(slot.attribute(), slot.walked());
      return slot.value();
    }
    attribute(null);
    return value;
  }

  void trace(ExprNode node, @Nullable Object value, @Nullable CelException error) {
    if (evaluation != null && evaluation.trace != null) reportTrace(node, value, error);
  }

  @SuppressWarnings("NullAway") // Only called by trace, once it has checked evaluation.trace.
  @com.oracle.truffle.api.CompilerDirectives.TruffleBoundary
  private void reportTrace(ExprNode node, @Nullable Object value, @Nullable CelException error) {
    Object snapshot = null;
    if (error == null) {
      Object result = consume(value);
      try {
        snapshot = Values.out(result);
      } catch (CelException failure) {
        if (failure.code() != CelException.Code.RESOURCE_EXHAUSTED) throw failure;
        snapshot = TraceEvent.Omitted.DEPTH_LIMIT;
      }
    }
    var event =
        new TraceEvent(
            node.canonicalId,
            node.errorOffset,
            node.errorLine,
            node.errorColumn,
            node.kind.name(),
            snapshot,
            error,
            node.errorOffsetEncoding);
    try {
      evaluation.trace.onEvent(event);
    } catch (CelException failure) {
      // Listener failures must cross CEL error-absorbing operators without being evaluated.
      throw new TraceFailure(failure);
    }
  }

  static final class TraceFailure extends RuntimeException {
    final CelException original;

    TraceFailure(CelException original) {
      super(null, null, false, false);
      this.original = original;
    }
  }

  void checkControl() {
    if (evaluation != null && evaluation.control != null) evaluation.control.check();
  }

  private void chargeOwn(long cost) {
    checkControl();
    if (cost < 0 || cost > remaining)
      throw Values.error(CelException.Code.RESOURCE_EXHAUSTED, "evaluation budget exceeded");
    remaining -= cost;
  }

  @com.oracle.truffle.api.CompilerDirectives.TruffleBoundary
  Object getRootBoundary(String name, boolean containerLookup) {
    return getRoot(name, containerLookup);
  }

  /**
   * Reads a root binding. {@code containerLookup} is set only for names unchecked planning left
   * unresolved; checker-resolved names must read exactly the selected declaration.
   */
  Object getRoot(String name, boolean containerLookup) {
    boolean absolute = name.startsWith(".");
    return rootBinding(
        absolute ? absoluteName(name) : name,
        containerLookup && !absolute && !environment.container.isEmpty());
  }

  @com.oracle.truffle.api.CompilerDirectives.TruffleBoundary
  private static String absoluteName(String name) {
    return name.substring(1);
  }

  @SuppressWarnings("NullAway") // Resolved local slots index pushed, non-null scope values.
  @com.oracle.truffle.api.CompilerDirectives.TruffleBoundary
  Object getLocal(int slot) {
    return readStored(((Scoped) this).scopes[slot * 2 + 1]);
  }

  // path is non-null exactly when evaluation.partial is, so the unknown check cannot dereference
  // a null evaluation; NullAway cannot correlate the two.
  @SuppressWarnings("NullAway")
  private Object rootBinding(String name, boolean walk) {
    Attribute path = evaluation == null || evaluation.partial == null ? null : Attribute.of(name);
    if (path != null) evaluation.partial.walked = walk;
    Object override = attributeRead(path, false);
    if (override != PartialState.NONE) return override;
    // Program normalizes host nulls to CelNull, so null denotes an absent binding.
    Object value;
    if (activation instanceof Object[] arguments) {
      Object binding = arguments[0];
      value =
          binding instanceof String single
              ? (walk ? matchesRoot(single, name) : single.equals(name)) ? arguments[1] : null
              : walk ? resolveRoot(binding, name) : lookup(binding, name);
    } else if (this instanceof Scoped scoped && scoped.singleName != null)
      value =
          (walk ? matchesRoot(scoped.singleName, name) : scoped.singleName.equals(name))
              ? activation
              : null;
    else value = walk ? resolveRoot(activation, name) : lookup(activation, name);
    if (value != null) return value;
    if (path != null && evaluation.partial.containsUnknown(path))
      return PartialState.Missing.attribute(path);
    throw undeclared(name);
  }

  @com.oracle.truffle.api.CompilerDirectives.TruffleBoundary
  private @Nullable Object resolveRoot(Object activation, String name) {
    String prefix = environment.container;
    while (!prefix.isEmpty()) {
      Object value = lookup(activation, prefix + "." + name);
      if (value != null) return value;
      int dot = prefix.lastIndexOf('.');
      prefix = dot < 0 ? "" : prefix.substring(0, dot);
    }
    return lookup(activation, name);
  }

  @com.oracle.truffle.api.CompilerDirectives.TruffleBoundary
  private boolean matchesRoot(String binding, String name) {
    String prefix = environment.container;
    while (!prefix.isEmpty()) {
      if (binding.equals(prefix + "." + name)) return true;
      int dot = prefix.lastIndexOf('.');
      prefix = dot < 0 ? "" : prefix.substring(0, dot);
    }
    return binding.equals(name);
  }

  @com.oracle.truffle.api.CompilerDirectives.TruffleBoundary
  private static CelException undeclared(String name) {
    return Values.error(CelException.Code.UNDECLARED, "no value for variable: " + name);
  }

  @com.oracle.truffle.api.CompilerDirectives.TruffleBoundary
  @SuppressWarnings("unchecked")
  private static @Nullable Object lookup(Object activation, String name) {
    return activation instanceof BorrowedBindings borrowed
        ? borrowed.get(name)
        : ((Map<String, Object>) activation).get(name);
  }

  @com.oracle.truffle.api.CompilerDirectives.TruffleBoundary
  void push(String name, Object value) {
    push(null, name, value);
  }

  @SuppressWarnings("NullAway") // scopes and owners are allocated and grown together.
  private void push(@Nullable WriteNode owner, String name, Object value) {
    Scoped scoped = (Scoped) this;
    if (scoped.scopes == null) {
      scoped.scopes = new Object[8];
      scoped.owners = new WriteNode[4];
    } else if (scoped.scopeSize == scoped.scopes.length) {
      scoped.scopes = Arrays.copyOf(scoped.scopes, scoped.scopeSize * 2);
      scoped.owners = Arrays.copyOf(scoped.owners, scoped.scopeSize);
    }
    scoped.owners[scoped.scopeSize >> 1] = owner;
    scoped.scopes[scoped.scopeSize++] = name;
    scoped.scopes[scoped.scopeSize++] = value;
  }

  /**
   * Re-entrant safe push for {@link WriteNode}. Each pair records the binding that pushed it. A
   * re-enter ({@code ProbeNode.UNWIND_ACTION_REENTER} re-runs {@code execute} without {@code
   * clear}) first removes the pair that binding already pushed, so the stack stays balanced.
   * Ownership is per-{@code EvalContext}, so concurrent evaluations of one program do not race.
   */
  @com.oracle.truffle.api.CompilerDirectives.TruffleBoundary
  void pushReentrant(WriteNode node, String name, Object value) {
    ((Scoped) this).truncateTo(node);
    push(node, name, value);
  }

  /** Counterpart to {@link #pushReentrant}: a no-op when {@code node} never pushed its pair. */
  @com.oracle.truffle.api.CompilerDirectives.TruffleBoundary
  void clearReentrant(WriteNode node) {
    ((Scoped) this).truncateTo(node);
  }

  @SuppressWarnings("NullAway") // pop always follows a push, which allocated both arrays.
  @com.oracle.truffle.api.CompilerDirectives.TruffleBoundary
  void pop() {
    Scoped scoped = (Scoped) this;
    scoped.scopes[--scoped.scopeSize] = null;
    scoped.scopes[--scoped.scopeSize] = null;
    scoped.owners[scoped.scopeSize >> 1] = null;
  }
}
