package dev.trufflecel;

import com.oracle.truffle.api.nodes.Node;
import com.oracle.truffle.api.frame.VirtualFrame;
import com.oracle.truffle.api.frame.FrameDescriptor;
import com.oracle.truffle.api.instrumentation.*;
import java.util.*;
import org.jspecify.annotations.Nullable;

/** Each parsed expression becomes an adopted Truffle AST node, never a delegated interpreter. */
@GenerateWrapper
class ExprNode extends CelNode {
  private static final ExprNode[] NO_CHILDREN = new ExprNode[0];
  boolean rootBody, statement;
  long canonicalId;
  // Original custom macro syntax is immutable metadata, never a runtime child.
  Ast.@Nullable Node macroCall;
  int errorOffset = -1, errorLine = -1, errorColumn = -1;
  CelException.OffsetEncoding errorOffsetEncoding = CelException.OffsetEncoding.UTF16;
  @Nullable CelType checkedType;
  @Nullable FieldPlan fieldPlan;
  // Plan-time constant fold; uninstrumented targets replace the subtree with its prebuilt result.
  Optimizer.@Nullable Fold fold;
  // Plan-time purity and binding depth, packed by Optimizer; avoids per-node analysis maps.
  int analysis;
  @com.oracle.truffle.api.CompilerDirectives.CompilationFinal boolean customOverloads;
  @com.oracle.truffle.api.CompilerDirectives.CompilationFinal boolean standardOverload;
  List<String> overloadIds = List.of();
  @Child private FieldPlan.@Nullable ReadNode fieldRead;

  void instantiateFieldPlans() {
    com.oracle.truffle.api.CompilerAsserts.neverPartOfCompilation();
    if (fieldPlan != null) fieldRead = insert(fieldPlan.instantiate());
    for (ExprNode child : children) child.instantiateFieldPlans();
  }

  // Non-owning references to nodes adopted elsewhere in this tree (the enclosing block, the bind
  // initializer); @Child would re-parent them. @CompilationFinal lets compiled code fold them.
  @SuppressWarnings("TruffleNodeChildren")
  @com.oracle.truffle.api.CompilerDirectives.CompilationFinal
  private @Nullable ExprNode blockOwner;

  @SuppressWarnings("TruffleNodeChildren")
  @com.oracle.truffle.api.CompilerDirectives.CompilationFinal
  private @Nullable ExprNode lazyInitializer;

  @com.oracle.truffle.api.CompilerDirectives.CompilationFinal private boolean isolatedInitializer;

  // Planning methods (resolve*, finishPlanning, free, qualifiedName) run on host-side copies before
  // a call target exists; neverPartOfCompilation fails partial evaluation if that ever changes.
  void resolveLazyBindings(Map<String, ExprNode> owners) {
    com.oracle.truffle.api.CompilerAsserts.neverPartOfCompilation();
    if (kind == Kind.IDENT) {
      lazyInitializer = owners.get(name);
      return;
    }
    if (kind == Kind.MACRO && bindings != null) {
      children[0].resolveLazyBindings(owners);
      var nested = new HashMap<>(owners);
      for (String variable : names()) nested.remove(variable);
      if (name.equals("bind")) {
        nested.put(names()[0], children[0]);
        isolatedInitializer = children[0].hasBindings();
      }
      for (int i = 1; i < children.length; i++) children[i].resolveLazyBindings(nested);
    } else if (kind == Kind.COMPREHENSION) {
      children[0].resolveLazyBindings(owners);
      children[1].resolveLazyBindings(owners);
      var nested = new HashMap<>(owners);
      String[] names = names();
      for (String variable : names) nested.remove(variable);
      children[2].resolveLazyBindings(nested);
      children[3].resolveLazyBindings(nested);
      var result = new HashMap<>(owners);
      result.remove(names[0]);
      children[4].resolveLazyBindings(result);
    } else for (ExprNode child : children) child.resolveLazyBindings(owners);
  }

  @com.oracle.truffle.api.CompilerDirectives.CompilationFinal private boolean deferAttribute;
  @com.oracle.truffle.api.CompilerDirectives.CompilationFinal boolean observe;
  @com.oracle.truffle.api.CompilerDirectives.CompilationFinal boolean instrumentedSource;

  void resolveAttributes(boolean defer) {
    com.oracle.truffle.api.CompilerAsserts.neverPartOfCompilation();
    deferAttribute = defer;
    for (int i = 0; i < children.length; i++) {
      boolean childDefer =
          switch (kind) {
            case SELECT, INDEX -> i == 0;
            case BLOCK -> true;
            case CONDITIONAL -> i != 0;
            case MACRO -> name.equals("bind") || (i == 0 && !name.equals("has"));
            case COMPREHENSION -> i != 2;
            case CALL -> name.equals("dyn") && !customOverloads;
            default -> false;
          };
      children[i].resolveAttributes(childDefer);
    }
  }

  void resolveBlocks(@Nullable ExprNode owner) {
    com.oracle.truffle.api.CompilerAsserts.neverPartOfCompilation();
    if (children.length == 0) children = NO_CHILDREN;
    if (kind == Kind.BLOCK_INDEX) blockOwner = owner;
    for (ExprNode child : children) child.resolveBlocks(kind == Kind.BLOCK ? this : owner);
  }

  /** Complete the owned runtime copy once; source templates keep their planning annotations. */
  void finishPlanning(@Nullable ExprNode owner) {
    com.oracle.truffle.api.CompilerAsserts.neverPartOfCompilation();
    fold = null;
    checkedType = null;
    macroCall = null;
    // NodeUtil also clones empty @Children arrays when instantiating a prepared template.
    if (children.length == 0) children = NO_CHILDREN;
    if (kind == Kind.BLOCK_INDEX) blockOwner = owner;
    for (ExprNode child : children) child.finishPlanning(kind == Kind.BLOCK ? this : owner);
  }

  @com.oracle.truffle.api.CompilerDirectives.CompilationFinal boolean boundaryReads;
  // Unchecked root reads resolve against container-qualified bindings; checked reads are exact.
  @com.oracle.truffle.api.CompilerDirectives.CompilationFinal private boolean containerLookup;
  @com.oracle.truffle.api.CompilerDirectives.CompilationFinal private int localSlot = -1;
  @com.oracle.truffle.api.CompilerDirectives.CompilationFinal private boolean frameLocalReads;
  @com.oracle.truffle.api.CompilerDirectives.CompilationFinal private boolean countResult;
  @Children WriteNode @Nullable [] bindings;

  ExprNode() {
    this(Kind.CONSTANT, "", null, 0);
  }

  // The checker plans names before any call target exists, so no compiled code has folded it.
  @SuppressWarnings("TruffleCompilationFinalWrite")
  void containerLookup(boolean enabled) {
    containerLookup = enabled;
  }

  /**
   * Replace a child while planning. Lowering, optimizer and policy rewrites run on host-side trees
   * no call target owns yet; ExpressionRoot adopts the finished tree once with insert(body), so a
   * per-write insert() would only re-adopt each rewritten subtree.
   */
  @SuppressWarnings("TruffleChildWriteWithoutInsert")
  final void setChildBeforeAdoption(int index, ExprNode child) {
    com.oracle.truffle.api.CompilerAsserts.neverPartOfCompilation();
    children[index] = child;
  }

  /** Binding writers for a macro or comprehension, filled before any node holds the array. */
  static WriteNode[] bindingWriters(String[] names, int count, int offset) {
    var writers = new WriteNode[count];
    for (int i = 0; i < count; i++) writers[i] = new WriteNode(names[i], offset, offset);
    return writers;
  }

  ExprNode sourceRange(int start, int end) {
    sourceStart = start;
    sourceEnd = end;
    return this;
  }

  @GenerateWrapper.OutgoingConverter
  final Object instrumentResult(Object result) {
    return GuestValue.wrap(result);
  }

  @Override
  // The wrapper is new and not yet inserted, so no compiled code has folded its fields.
  @SuppressWarnings("TruffleCompilationFinalWrite")
  public WrapperNode createWrapper(ProbeNode probe) {
    var wrapper = new ExprNodeWrapper(this, probe);
    // The generated wrapper delegates execute*/hasTag/getNodeObject to this node, but runtime code
    // that reads an instrumented child's fields directly through the parent's @Children array (e.g.
    // ComprehensionNode.executeComprehension reading children[3].kind) reads the wrapper's own
    // copy, whose @CompilationFinal defaults come from the no-arg ExprNode() constructor. Propagate
    // the construction-time metadata so such reads see the delegate's values, not the defaults.
    wrapper.optionalEntry = optionalEntry;
    wrapper.kind = kind;
    wrapper.name = name;
    wrapper.value = value;
    return wrapper;
  }

  @Override
  public boolean hasTag(Class<? extends Tag> tag) {
    return tag == StandardTags.ExpressionTag.class
        || ((rootBody || statement) && tag == StandardTags.StatementTag.class)
        || (rootBody
            && (tag == StandardTags.RootTag.class || tag == StandardTags.RootBodyTag.class))
        || ((kind == Kind.CALL || kind == Kind.BLOCK) && tag == StandardTags.CallTag.class)
        || ((kind == Kind.IDENT || kind == Kind.BLOCK_INDEX)
            && tag == StandardTags.ReadVariableTag.class);
  }

  @Override
  @com.oracle.truffle.api.CompilerDirectives.TruffleBoundary
  public @Nullable Object getNodeObject() {
    return kind == Kind.IDENT || kind == Kind.BLOCK_INDEX
        ? GuestValue.wrap(Map.of(StandardTags.ReadVariableTag.NAME, name))
        : null;
  }

  enum Kind {
    BLOCK,
    BLOCK_INDEX,
    CONSTANT,
    IDENT,
    SELECT,
    INDEX,
    CALL,
    LIST,
    MAP,
    OBJECT,
    CONDITIONAL,
    MACRO,
    COMPREHENSION
  }

  @com.oracle.truffle.api.CompilerDirectives.CompilationFinal Kind kind;
  @com.oracle.truffle.api.CompilerDirectives.CompilationFinal String name;
  // Kind-specific payload: a constant, the receiver/optional flag of calls, selects and indexes,
  // the names of macros, comprehensions and objects, or a block slot. Null for other kinds.
  @com.oracle.truffle.api.CompilerDirectives.CompilationFinal @Nullable Object value;
  @com.oracle.truffle.api.CompilerDirectives.CompilationFinal boolean optionalEntry;
  @com.oracle.truffle.api.CompilerDirectives.CompilationFinal boolean extensionCall;
  @com.oracle.truffle.api.CompilerDirectives.CompilationFinal boolean extensionSelect;
  @com.oracle.truffle.api.CompilerDirectives.CompilationFinal boolean optionalFallback;
  @com.oracle.truffle.api.CompilerDirectives.CompilationFinal boolean stringPredicate;
  final int offset;
  private final int scalarOperator;
  @Children ExprNode[] children;

  ExprNode(Kind kind, String name, @Nullable Object value, int offset, ExprNode... children) {
    scalarOperator = kind == Kind.CALL ? scalarCode(name) : 0;
    this.kind = kind;
    this.name = name;
    this.value = value;
    this.offset = offset;
    this.children = children.length == 0 ? NO_CHILDREN : children;
  }

  /**
   * The variable or field names of a MACRO, COMPREHENSION or OBJECT node, which planning always
   * stores. A compilation-final constant in compiled code, so the check folds away.
   */
  final String[] names() {
    return (String[]) Objects.requireNonNull(value);
  }

  /** The constant of a CONSTANT node, or the slot of a BLOCK_INDEX node; as for names. */
  final Object payload() {
    return Objects.requireNonNull(value);
  }

  private static int scalarCode(String name) {
    return switch (name) {
      case "+", "-", "*", "/", "%", "<", ">" -> name.charAt(0);
      case "<=" -> 'L';
      case ">=" -> 'G';
      case "==" -> 'E';
      case "!=" -> 'N';
      default -> 0;
    };
  }

  static ExprNode binary(String name, int offset, ExprNode left, ExprNode right) {
    return scalarCode(name) == 0 || name.equals("+") || name.equals("-") || name.equals("*")
        ? new ExprNode(Kind.CALL, name, false, offset, left, right)
        : new ScalarBinaryNode(name, offset, left, right);
  }

  private static final class ScalarBinaryNode extends ExprNode {
    ScalarBinaryNode(String name, int offset, ExprNode left, ExprNode right) {
      super(Kind.CALL, name, false, offset, left, right);
    }

    @Override
    Object doExecute(VirtualFrame frame, EvalContext ctx) {
      if (customOverloads) return super.doExecute(frame, ctx);
      ctx.tick();
      return scalarBinary(frame, ctx);
    }
  }

  @Nullable String firstIdentifier() {
    com.oracle.truffle.api.CompilerAsserts.neverPartOfCompilation();
    if (kind == Kind.IDENT) return name;
    if (kind == Kind.CONSTANT) return null;
    for (ExprNode child : children) {
      String identifier = child.firstIdentifier();
      if (identifier != null) return identifier;
    }
    return null;
  }

  boolean hasBindings() {
    com.oracle.truffle.api.CompilerAsserts.neverPartOfCompilation();
    if (bindings != null) return true;
    for (ExprNode child : children) if (child.hasBindings()) return true;
    return false;
  }

  boolean escapesContext() {
    com.oracle.truffle.api.CompilerAsserts.neverPartOfCompilation();
    if (kind == Kind.CONSTANT) return false;
    if (kind == Kind.IDENT) return name.startsWith(".");
    if (kind == Kind.COMPREHENSION
        || kind == Kind.BLOCK
        || extensionCall
        || (kind == Kind.SELECT && fieldPlan == null)
        || kind == Kind.OBJECT
        || name.equals("sortBy")) return true;
    for (ExprNode child : children) if (child.escapesContext()) return true;
    return false;
  }

  void resolveLocals(ArrayList<String> locals, @Nullable FrameDescriptor frameDescriptor) {
    com.oracle.truffle.api.CompilerAsserts.neverPartOfCompilation();
    if (kind == Kind.COMPREHENSION) {
      ((ComprehensionNode) this).resolveComprehensionLocals(locals);
      return;
    }
    if (kind == Kind.CONSTANT) return;
    if (kind == Kind.IDENT) {
      localSlot = locals.lastIndexOf(name);
      frameLocalReads = frameDescriptor != null;
      return;
    }
    int outerSize = locals.size();
    for (int i = 0; i < children.length; i++) {
      // A comprehension's range is evaluated before its iteration variables are bound.
      if (i == 1 && bindings != null) {
        String[] names = names();
        for (int binding = 0; binding < bindings.length; binding++) {
          int slot = locals.size();
          if (frameDescriptor != null) {
            if (slot == frameDescriptor.getNumberOfAuxiliarySlots())
              frameDescriptor.findOrAddAuxiliarySlot(new Object());
            bindings[binding].frameSlot = slot;
          }
          locals.add(names[binding]);
        }
      }
      children[i].resolveLocals(locals, frameDescriptor);
    }
    while (locals.size() > outerSize) locals.remove(locals.size() - 1);
  }

  static ExprNode constant(Object value, int offset) {
    return new LiteralNode(value, offset);
  }

  /** Restore a cloned lowered tree for opt-in source-level observation. */
  // Unwrapped bindings are stored before the tree is adopted; see setChildBeforeAdoption.
  @SuppressWarnings("TruffleChildWriteWithoutInsert")
  ExprNode restoreTrace() {
    com.oracle.truffle.api.CompilerAsserts.neverPartOfCompilation();
    if (this instanceof InstrumentableNode.WrapperNode wrapper)
      return com.oracle.truffle.api.nodes.NodeUtil.cloneNode((ExprNode) wrapper.getDelegateNode())
          .restoreTrace();
    countResult = false;
    if (bindings != null)
      for (int i = 0; i < bindings.length; i++) {
        if (bindings[i] instanceof InstrumentableNode.WrapperNode wrapper)
          bindings[i] =
              com.oracle.truffle.api.nodes.NodeUtil.cloneNode(
                  (WriteNode) wrapper.getDelegateNode());
        bindings[i].frameSlot = -1;
      }
    for (int i = 0; i < children.length; i++) setChildBeforeAdoption(i, children[i].restoreTrace());
    return this;
  }

  ExprNode lowerUninstrumented() {
    com.oracle.truffle.api.CompilerAsserts.neverPartOfCompilation();
    // A folded subtree is replaced wholesale; lowering inside it would only be discarded.
    if (fold != null) return this;
    if (customOverloads) {
      for (int i = 0; i < children.length; i++)
        setChildBeforeAdoption(i, children[i].lowerUninstrumented());
      return this;
    }
    int count = 0;
    ExprNode leaf = this;
    while (leaf.kind == Kind.CALL
        && !leaf.customOverloads
        && !Boolean.TRUE.equals(leaf.value)
        && leaf.children.length == 2
        && (leaf.name.equals("+") || leaf.name.equals("-") || leaf.name.equals("*"))
        && leaf.children[1].kind == Kind.CONSTANT
        && leaf.children[1].value instanceof Long) {
      count++;
      leaf = leaf.children[0];
    }
    if (count >= 2) return new ArithmeticChain(this, count, leaf.lowerUninstrumented());
    for (int i = 0; i < children.length; i++)
      setChildBeforeAdoption(i, children[i].lowerUninstrumented());
    if (kind == Kind.CALL && (name.equals("&&") || name.equals("||"))) return new LogicalNode(this);
    if (kind == Kind.CALL && name.equals("size") && !extensionCall && children.length == 1) {
      ExprNode range = children[0];
      if (range.kind == Kind.MACRO
          && (range.name.equals("map")
              || range.name.equals("filter")
              || range.name.equals("transformList"))) {
        range.countResult = true;
        return new ComprehensionSize(this, range);
      }
    }
    return this;
  }

  /** Logical operators keep their error/unknown precedence without general function dispatch. */
  private static final class LogicalNode extends ExprNode {
    private final boolean decisive;

    LogicalNode(ExprNode original) {
      super(Kind.CALL, original.name, original.value, original.offset, original.children);
      decisive = original.name.equals("||");
      sourceRange(original.sourceStart, original.sourceEnd);
      copyLocation(original);
      statement = original.statement;
    }

    @Override
    Object doExecute(VirtualFrame frame, EvalContext ctx) {
      ctx.tick();
      return logical(frame, ctx, decisive);
    }
  }

  /** Counts results without retaining them; mapper visits, errors and budgets are unchanged. */
  private static final class ComprehensionSize extends ExprNode {
    ComprehensionSize(ExprNode outer, ExprNode range) {
      super(Kind.CALL, outer.name, outer.value, outer.offset, range);
      sourceRange(outer.sourceStart, outer.sourceEnd);
      copyLocation(outer);
      statement = outer.statement;
    }

    @Override
    ExprNode restoreTrace() {
      ExprNode restored = new ExprNode(Kind.CALL, name, value, offset, children);
      restored.copyLocation(this);
      restored.sourceRange(sourceStart, sourceEnd);
      restored.checkedType = checkedType;
      restored.statement = statement;
      return restored.restoreTrace();
    }

    @Override
    Object doExecute(VirtualFrame frame, EvalContext ctx) {
      ctx.tick();
      return children[0].execute(frame, ctx);
    }
  }

  /**
   * Constant-right arithmetic keeps intermediates unboxed and preserves source evaluation order.
   */
  private static final class ArithmeticChain extends ExprNode {
    @com.oracle.truffle.api.CompilerDirectives.CompilationFinal(dimensions = 1)
    // Per operator: encoded operation, error offset/line/column, then literal
    // error offset/line/column and source start/end. IDs remain full-width longs.
    private final int[] metadata;

    @com.oracle.truffle.api.CompilerDirectives.CompilationFinal(dimensions = 1)
    private final long[] constants;

    @com.oracle.truffle.api.CompilerDirectives.CompilationFinal(dimensions = 1)
    private final long[] ids;

    private CelException.OffsetEncoding encoding(int index, boolean literal) {
      return (metadata[index * 9] & (literal ? 512 : 256)) != 0
          ? CelException.OffsetEncoding.CODE_POINT
          : CelException.OffsetEncoding.UTF16;
    }

    private final String firstOperation;

    ArithmeticChain(ExprNode outer, int count, ExprNode leaf) {
      super(Kind.CALL, outer.name, false, outer.offset, leaf);
      metadata = new int[count * 9];
      constants = new long[count];
      ids = new long[count * 2];
      ExprNode node = outer;
      for (int i = count - 1; i >= 0; i--) {
        metadata[i * 9 + 1] = node.errorOffset;
        metadata[i * 9 + 2] = node.errorLine;
        metadata[i * 9 + 3] = node.errorColumn;
        ids[i * 2] = node.canonicalId;
        metadata[i * 9] = node.name.charAt(0);
        if (node.errorOffsetEncoding == CelException.OffsetEncoding.CODE_POINT)
          metadata[i * 9] |= 256;
        ExprNode literal = node.children[1];
        constants[i] = (Long) literal.payload();
        ids[i * 2 + 1] = literal.canonicalId;
        if (literal.errorOffsetEncoding == CelException.OffsetEncoding.CODE_POINT)
          metadata[i * 9] |= 512;
        metadata[i * 9 + 4] = literal.errorOffset;
        metadata[i * 9 + 5] = literal.errorLine;
        metadata[i * 9 + 6] = literal.errorColumn;
        metadata[i * 9 + 7] = literal.sourceStart;
        metadata[i * 9 + 8] = literal.sourceEnd;
        node = node.children[0];
      }
      firstOperation =
          switch ((metadata[0] & 255)) {
            case '+' -> "+";
            case '-' -> "-";
            default -> "*";
          };
      sourceRange(outer.sourceStart, outer.sourceEnd);
      copyLocation(outer);
      statement = outer.statement;
    }

    @Override
    ExprNode restoreTrace() {
      com.oracle.truffle.api.CompilerAsserts.neverPartOfCompilation();
      ExprNode restored = children[0].restoreTrace();
      for (int i = 0; i < constants.length; i++) {
        ExprNode literal = constant(constants[i], metadata[i * 9 + 4]);
        literal.canonicalId = ids[i * 2 + 1];
        literal.errorOffset = metadata[i * 9 + 4];
        literal.errorLine = metadata[i * 9 + 5];
        literal.errorColumn = metadata[i * 9 + 6];
        literal.errorOffsetEncoding = encoding(i, true);
        literal.sourceRange(metadata[i * 9 + 7], metadata[i * 9 + 8]);
        ExprNode next =
            new ExprNode(
                Kind.CALL,
                Character.toString((metadata[i * 9] & 255)),
                false,
                metadata[i * 9 + 1],
                restored,
                literal);
        next.canonicalId = ids[i * 2];
        next.errorOffset = metadata[i * 9 + 1];
        next.errorLine = metadata[i * 9 + 2];
        next.errorColumn = metadata[i * 9 + 3];
        next.errorOffsetEncoding = encoding(i, false);
        next.sourceRange(restored.sourceStart, literal.sourceEnd);
        restored = next;
      }
      restored.optionalEntry = optionalEntry;
      restored.statement = statement;
      restored.checkedType = checkedType;
      return restored;
    }

    @Override
    @com.oracle.truffle.api.nodes.ExplodeLoop
    Object doExecute(VirtualFrame frame, EvalContext ctx) {
      // The original outer-to-inner operator visits all precede evaluation of the left operand.
      ctx.charge(constants.length);
      Object left;
      try {
        left = children[0].execute(frame, ctx);
      } catch (CelException e) {
        if (e.code() == CelException.Code.RESOURCE_EXHAUSTED) throw e;
        ctx.charge(constants.length);
        throw e;
      }
      if (left instanceof Unknown) {
        ctx.charge(constants.length);
        return left;
      }
      if (left instanceof Long number) {
        long result = number;
        for (int i = 0; i < constants.length; i++) {
          ctx.tick(); // The right literal's visit still consumes its original budget.
          try {
            result =
                switch ((metadata[i * 9] & 255)) {
                  case '+' -> Functions.add(result, constants[i]);
                  case '-' -> Functions.subtract(result, constants[i]);
                  default -> Functions.multiply(result, constants[i]);
                };
          } catch (CelException e) {
            // Outer constants are evaluated even when an inner operation fails.
            ctx.charge(constants.length - i - 1);
            throw e.at(
                metadata[i * 9 + 1],
                ids[i * 2],
                metadata[i * 9 + 2],
                metadata[i * 9 + 3],
                encoding(i, false));
          }
        }
        return result;
      }
      // These operators require matching numeric types; every right operand is a CEL int.
      ctx.charge(constants.length);
      throw Values.overload(firstOperation)
          .at(metadata[1], ids[0], metadata[2], metadata[3], encoding(0, false));
    }
  }

  private static final class LiteralNode extends ExprNode {
    LiteralNode(Object value, int offset) {
      super(Kind.CONSTANT, "", value, offset);
    }

    @Override
    Object doExecute(VirtualFrame frame, EvalContext ctx) {
      ctx.tick();
      return payload();
    }
  }

  @Nullable String qualifiedName() {
    com.oracle.truffle.api.CompilerAsserts.neverPartOfCompilation();
    if (extensionSelect) return null;
    if (kind == Kind.IDENT) return name;
    if (kind == Kind.SELECT && !Boolean.TRUE.equals(value)) {
      String prefix = children[0].qualifiedName();
      if (prefix != null) return prefix + "." + name;
    }
    return null;
  }

  void free(Set<String> bound, Set<String> out) {
    com.oracle.truffle.api.CompilerAsserts.neverPartOfCompilation();
    String qualified = qualifiedName();
    if (qualified != null
        && Environment.builtinType(qualified) != null
        && !bound.contains(qualified)) return;
    if (kind == Kind.CALL && Boolean.TRUE.equals(value)) {
      String prefix = children[0].qualifiedName();
      if (prefix != null && prefix.startsWith(".")) prefix = prefix.substring(1);
      if (ExtensionFunctions.namespaced(prefix, name)
          || ("optional".equals(prefix) && Set.of("of", "none", "ofNonZeroValue").contains(name))) {
        for (int i = 1; i < children.length; i++) children[i].free(bound, out);
        return;
      }
    }
    if (kind == Kind.IDENT && !bound.contains(name)) out.add(name);
    if (kind == Kind.COMPREHENSION) {
      children[0].free(bound, out);
      children[1].free(bound, out);
      var inner = new HashSet<>(bound);
      inner.addAll(Arrays.asList(names()));
      children[2].free(inner, out);
      children[3].free(inner, out);
      var resultScope = new HashSet<>(bound);
      resultScope.add(names()[0]);
      children[4].free(resultScope, out);
      return;
    }
    if (kind == Kind.MACRO && !name.equals("has")) {
      children[0].free(bound, out);
      var inner = new HashSet<>(bound);
      inner.addAll(Arrays.asList(names()));
      for (int i = 1; i < children.length; i++) children[i].free(inner, out);
    } else for (ExprNode child : children) child.free(bound, out);
  }

  Object execute(VirtualFrame frame, EvalContext ctx) {
    Object result;
    try {
      result = doExecute(frame, ctx);
      if (observe) {
        boolean alias =
            switch (kind) {
              case IDENT, SELECT, INDEX, BLOCK, BLOCK_INDEX, CONDITIONAL, COMPREHENSION -> true;
              case MACRO -> name.equals("bind");
              case CALL -> name.equals("dyn") && !customOverloads;
              default -> false;
            };
        if (!alias) ctx.attribute(null);
        if (!deferAttribute) result = ctx.consume(result);
      }
    } catch (CelException e) {
      CelException located =
          e.code() == CelException.Code.RESOURCE_EXHAUSTED
              ? e
              : e.at(errorOffset, canonicalId, errorLine, errorColumn, errorOffsetEncoding);
      if (observe) {
        ctx.attribute(null);
        ctx.trace(this, null, located);
      }
      throw located;
    }
    if (observe) ctx.trace(this, result, null);
    return result;
  }

  /** Give a node planned to replace {@code original} its diagnostic location and entry flag. */
  void copyLocation(ExprNode original) {
    com.oracle.truffle.api.CompilerAsserts.neverPartOfCompilation();
    optionalEntry = original.optionalEntry;
    canonicalId = original.canonicalId;
    errorOffset = original.errorOffset;
    errorLine = original.errorLine;
    errorColumn = original.errorColumn;
    errorOffsetEncoding = original.errorOffsetEncoding;
  }

  CelException.Issue issue(CelException.Code code, String message) {
    int position =
        errorOffset >= 0 || errorOffsetEncoding == CelException.OffsetEncoding.CODE_POINT
            ? errorOffset
            : offset;
    return new CelException.Issue(
        code, message, position, errorLine, errorColumn, errorOffsetEncoding);
  }

  Object doExecute(VirtualFrame frame, EvalContext ctx) {
    ctx.tick();
    return switch (kind) {
      case BLOCK -> block(frame, ctx);
      case BLOCK_INDEX -> blockIndex(frame, ctx);
      case CONSTANT -> payload();
      case IDENT ->
          checkedValue(
              localSlot >= 0
                  ? (frameLocalReads
                      ? ctx.readStored(frame.getAuxiliarySlot(localSlot))
                      : ctx.getLocal(localSlot))
                  : boundaryReads
                      ? ctx.getRootBoundary(name, containerLookup)
                      : ctx.getRoot(name, containerLookup),
              frame);
      case SELECT -> select(frame, ctx, false);
      case INDEX -> {
        CelException error = null;
        Object a;
        try {
          a = children[0].execute(frame, ctx);
        } catch (CelException e) {
          if (e.code() == CelException.Code.RESOURCE_EXHAUSTED) throw e;
          a = null;
          error = e;
        }
        Attribute parent = ctx.attribute();
        // The INDEX key (children[1]) may be a root read that overwrites the receiver root's walk
        // state. Pattern matching this hop needs the receiver's walk state, so carry it with the
        // captured parent and restore both before qualifying and reading the attribute path.
        boolean parentWalked = ctx.walked();
        Object b;
        try {
          b = children[1].execute(frame, ctx);
        } catch (CelException e) {
          if (e.code() == CelException.Code.RESOURCE_EXHAUSTED) throw e;
          b = null;
          error = e;
        }
        ctx.attribute(parent, parentWalked);
        Attribute path = ctx.qualify(parent, b);
        Object override = ctx.attributeRead(path, false);
        if (override != PartialState.NONE)
          yield !(override instanceof Unknown)
                  && (Boolean.TRUE.equals(value) || a instanceof OptionalValue)
              ? OptionalValue.of(override)
              : override;
        // Only observed (partial) evaluation produces Missing; plain compiled code folds this out.
        if (observe && a instanceof PartialState.Missing missing)
          yield carry(ctx, path, missing.error(), b, false);
        if (a instanceof Unknown u) yield b instanceof Unknown v ? u.merge(v) : u;
        if (b instanceof Unknown u) yield u;
        if (error != null) throw error;
        boolean optional = Boolean.TRUE.equals(value) || a instanceof OptionalValue;
        if (a instanceof OptionalValue o) {
          if (!o.present()) yield o;
          a = o.value();
        }
        try {
          // a and b are null only when their child threw, and that error was rethrown above.
          @SuppressWarnings("NullAway")
          Object result = Values.index(a, b);
          yield optional ? OptionalValue.of(result) : result;
        } catch (CelException e) {
          if (e.code() != CelException.Code.NO_SUCH_KEY && e.code() != CelException.Code.INDEX)
            throw e;
          if (optional) yield OptionalValue.none();
          // A missing key or index under a deep unknown pattern is carried, not yet unknown.
          if (observe) yield carry(ctx, path, e, null, false);
          throw e;
        }
      }
      case LIST -> list(frame, ctx);
      case MAP -> map(frame, ctx);
      case OBJECT -> object(frame, ctx);
      case CONDITIONAL -> {
        Object condition = children[0].execute(frame, ctx);
        if (condition instanceof Unknown) yield condition;
        if (!(condition instanceof Boolean b)) throw Values.overload("conditional");
        yield b ? children[1].execute(frame, ctx) : children[2].execute(frame, ctx);
      }
      case CALL -> call(frame, ctx);
      case MACRO -> macro(frame, ctx);
      case COMPREHENSION -> ((ComprehensionNode) this).executeComprehension(frame, ctx);
    };
  }

  // finishPlanning sets blockOwner on every BLOCK_INDEX node, and the enclosing BLOCK installs its
  // scope on the context before evaluating any index into it.
  @SuppressWarnings("NullAway")
  private Object blockIndex(VirtualFrame frame, EvalContext ctx) {
    return ctx.block()
        .read(
            blockOwner.children[Math.toIntExact((Long) payload())],
            Math.toIntExact((Long) payload()),
            frame);
  }

  private Object checkedValue(Object value, VirtualFrame frame) {
    if (lazyInitializer != null) value = ((LazyBinding) value).read(lazyInitializer, frame);
    if (value instanceof CelException error) throw error;
    return value;
  }

  Object executePresence(VirtualFrame frame, EvalContext ctx) {
    try {
      Object result = select(frame, ctx, true);
      ctx.trace(this, result, null);
      return result;
    } catch (CelException e) {
      CelException located =
          e.code() == CelException.Code.RESOURCE_EXHAUSTED
              ? e
              : e.at(errorOffset, canonicalId, errorLine, errorColumn, errorOffsetEncoding);
      ctx.attribute(null);
      ctx.trace(this, null, located);
      throw located;
    }
  }

  private Object select(VirtualFrame frame, EvalContext ctx, boolean presence) {
    Object operand = children[0].execute(frame, ctx);
    Attribute parent = ctx.attribute();
    Attribute path = ctx.qualify(parent, name);
    Object override = ctx.attributeRead(path, presence);
    if (presence) ctx.attribute(null);
    if (override != PartialState.NONE)
      return !presence
              && !(override instanceof Unknown)
              && (Boolean.TRUE.equals(value) || operand instanceof OptionalValue)
          ? OptionalValue.of(override)
          : override;
    // A missing ancestor overlapped some pattern; re-test this hop's complete path so that a
    // disjoint sibling restores the ancestor's failure. Only observed evaluation produces Missing.
    if (observe && operand instanceof PartialState.Missing missing)
      return carry(ctx, path, missing.error(), null, presence);
    if (fieldRead != null && fieldRead.accepts(operand)) {
      if (!presence) return fieldRead.read(operand);
      if (fieldRead.has(operand)) return true;
      Object unknown = ctx.unknownPresence(path);
      return unknown != null ? unknown : false;
    }
    return selectValue(ctx, presence, operand, path);
  }

  /**
   * Carries or rethrows a failed read at this hop, located where it first occurred; see {@link
   * PartialState#missing}. An unknown index key leaves no qualifiable path and propagates instead.
   * Kept off the compiled fast path: it runs only for missing reads.
   */
  @com.oracle.truffle.api.CompilerDirectives.TruffleBoundary(
      transferToInterpreterOnException = false)
  private Object carry(
      EvalContext ctx,
      @Nullable Attribute path,
      CelException error,
      @Nullable Object key,
      boolean presence) {
    if (key instanceof Unknown) return key;
    return ctx.missing(path, located(error), presence);
  }

  private CelException located(CelException error) {
    return error.at(errorOffset, canonicalId, errorLine, errorColumn, errorOffsetEncoding);
  }

  @com.oracle.truffle.api.CompilerDirectives.TruffleBoundary
  private Object selectValue(
      EvalContext ctx, boolean presence, Object operand, @Nullable Attribute path) {
    if (operand instanceof Unknown) return operand;
    if (extensionSelect) {
      for (ObjectType type : ctx.environment.runtimeObjectTypes)
        if (type.accepts(operand)) {
          String extension = ctx.environment.resolve(name, type.extensions().keySet());
          if (extension == null)
            throw Values.error(CelException.Code.NO_SUCH_FIELD, "unregistered extension: " + name);
          // A failed presence test on an unset extension is only definitive when the queried path
          // is resolved or no declared unknown pattern overlaps it; otherwise a later resolve
          // could still supply the extension, so has() yields an Unknown for resolve-and-retry.
          if (!presence) return Values.in(type.get(operand, extension));
          if (type.has(operand, extension)) return true;
          Object unknown = ctx.unknownPresence(path);
          return unknown != null ? unknown : false;
        }
      throw Values.overload("protobuf extension");
    }
    boolean lifted = Boolean.TRUE.equals(value) || operand instanceof OptionalValue;
    if (operand instanceof OptionalValue o) {
      if (!o.present()) return presence ? false : o;
      operand = o.value();
    }
    if (operand instanceof Map<?, ?> map) {
      boolean present = map.containsKey(name);
      if (presence) {
        // A failed presence test on a present container is only definitive when the queried path
        // is resolved or no declared unknown pattern overlaps it; otherwise a legal resolution
        // could still supply the key, so the read yields an Unknown for resolve-and-retry.
        if (!present) {
          Object unknown = ctx.unknownPresence(path);
          if (unknown != null) return unknown;
        }
        return present;
      }
      if (lifted)
        return present ? OptionalValue.of(Values.present(map, name)) : OptionalValue.none();
      if (!present)
        return ctx.missing(
            path,
            located(Values.error(CelException.Code.NO_SUCH_KEY, "no such key: " + name)),
            false);
      return Values.present(map, name);
    }
    for (ObjectType type : ctx.environment.runtimeObjectTypes)
      if (type.accepts(operand)) {
        if (!type.fields().containsKey(name))
          return ctx.missing(
              path,
              located(Values.error(CelException.Code.NO_SUCH_FIELD, "no such field: " + name)),
              presence);
        if (presence) {
          if (type.has(operand, name)) return true;
          Object unknown = ctx.unknownPresence(path);
          return unknown != null ? unknown : false;
        }
        if (lifted)
          return type.has(operand, name)
              ? OptionalValue.of(type.get(operand, name))
              : OptionalValue.none();
        try {
          return Values.in(type.get(operand, name));
        } catch (CelException e) {
          if (e.code() != CelException.Code.NO_SUCH_KEY) throw e;
          return ctx.missing(
              path,
              located(Values.error(CelException.Code.NO_SUCH_KEY, "no such key: " + name)),
              presence);
        }
      }
    throw Values.overload("select " + name);
  }

  @com.oracle.truffle.api.nodes.ExplodeLoop
  private Object call(VirtualFrame frame, EvalContext ctx) {
    if (name.equals("@not_strictly_false")) {
      if (children.length != 1) throw Values.overload(name);
      try {
        return !Boolean.FALSE.equals(children[0].execute(frame, ctx));
      } catch (CelException e) {
        if (e.code() == CelException.Code.RESOURCE_EXHAUSTED) throw e;
        return true;
      }
    }

    if ((scalarOperator != 0 || stringPredicate)
        && children.length == 2
        && !extensionCall
        && !customOverloads) return scalarBinary(frame, ctx);
    if (name.equals("&&") || name.equals("||")) return logical(frame, ctx, name.equals("||"));
    if (optionalFallback && children.length == 2) {
      Object first = children[0].execute(frame, ctx);
      if (first instanceof Unknown) return first;
      OptionalValue o = optional(first);
      if (o.present()) return name.equals("or") ? o : o.value();
      Object fallback = children[1].execute(frame, ctx);
      return name.equals("or") && !(fallback instanceof Unknown) ? optional(fallback) : fallback;
    }
    Object[] args = new Object[children.length];
    CelException error = null;
    Unknown unknown = null;
    for (int i = 0; i < children.length; i++) {
      try {
        args[i] = children[i].execute(frame, ctx);
        if (args[i] instanceof Unknown u) unknown = unknown == null ? u : unknown.merge(u);
      } catch (CelException e) {
        if (e.code() == CelException.Code.RESOURCE_EXHAUSTED) throw e;
        error = e;
        args[i] = e;
      }
    }
    Environment.FunctionOverload binding =
        customOverloads
            ? FunctionOverloads.select(ctx.environment, name, Boolean.TRUE.equals(value), args)
            : null;
    if (binding != null && binding.nonStrict()) return ctx.invoke(binding, args);
    if (unknown != null) return unknown;
    if (error != null) throw error;
    if (customOverloads) {
      if (binding != null) return ctx.invoke(binding, args);
      if (!standardOverload) throw Values.overload(name);
    }
    if (extensionCall) return ExtensionFunctions.apply(name, args, ctx);
    return Functions.apply(name, args, ctx);
  }

  // Avoid temporary argument arrays and repeated string dispatch in the interpreter.
  final Object scalarBinary(VirtualFrame frame, EvalContext ctx) {
    Object left = null, right = null;
    CelException error = null;
    try {
      left = children[0].execute(frame, ctx);
    } catch (CelException e) {
      if (e.code() == CelException.Code.RESOURCE_EXHAUSTED) throw e;
      error = e;
    }
    try {
      right = children[1].execute(frame, ctx);
    } catch (CelException e) {
      if (e.code() == CelException.Code.RESOURCE_EXHAUSTED) throw e;
      error = e;
    }
    if (left instanceof Unknown u) return right instanceof Unknown v ? u.merge(v) : u;
    if (right instanceof Unknown) return right;
    if (error != null) throw error;
    if (stringPredicate) return Functions.stringPredicate(name, left, right);
    if (left instanceof Long x && right instanceof Long y) {
      return switch (scalarOperator) {
        case '+' -> Functions.add(x, y);
        case '-' -> Functions.subtract(x, y);
        case '<' -> x < y;
        case '>' -> x > y;
        case 'L' -> x <= y;
        case 'G' -> x >= y;
        case 'E' ->
            ctx.environment.runtimeObjectTypes.length == 0
                ? x.longValue() == y.longValue()
                : Functions.apply(name, new Object[] {left, right}, ctx.environment);
        case 'N' ->
            ctx.environment.runtimeObjectTypes.length == 0
                ? x.longValue() != y.longValue()
                : Functions.apply(name, new Object[] {left, right}, ctx.environment);
        case '/' -> Functions.divide(x, y);
        case '%' -> Functions.remainder(x, y);
        default -> Functions.multiply(x, y);
      };
    }
    return Functions.apply(name, new Object[] {left, right}, ctx);
  }

  @com.oracle.truffle.api.nodes.ExplodeLoop
  final Object logical(VirtualFrame frame, EvalContext ctx, boolean decisive) {
    CelException error = null;
    Unknown unknown = null;
    for (ExprNode child : children) {
      try {
        Object result = child.execute(frame, ctx);
        if (result instanceof Boolean b) {
          if (b == decisive) return b;
        } else if (result instanceof Unknown u) unknown = unknown == null ? u : unknown.merge(u);
        else error = Values.overload(name);
      } catch (CelException e) {
        if (e.code() == CelException.Code.RESOURCE_EXHAUSTED) throw e;
        error = e;
      }
    }
    if (unknown != null) return unknown;
    if (error != null) throw error;
    return !decisive;
  }

  static OptionalValue optional(Object value) {
    if (value instanceof OptionalValue o) return o;
    throw Values.overload("optional");
  }

  private Object block(VirtualFrame frame, EvalContext ctx) {
    if (getSourceSection() != null) return instrumentedBlock(frame.materialize(), ctx);
    ctx.charge(children.length);
    var scoped = ctx.fork();
    scoped.block = new BlockScope(children, null, scoped);
    var body = ctx.fork();
    body.block = scoped.block;
    return children[children.length - 1].execute(frame, body);
  }

  @com.oracle.truffle.api.CompilerDirectives.TruffleBoundary
  private Object instrumentedBlock(
      com.oracle.truffle.api.frame.MaterializedFrame frame, EvalContext ctx) {
    ctx.charge(children.length);
    var scoped = ctx.fork();
    com.oracle.truffle.api.frame.MaterializedFrame captured = forkFrame(frame, scoped);
    scoped.block = new BlockScope(children, captured, scoped);
    var body = ctx.fork();
    body.block = scoped.block;
    return children[children.length - 1].execute(forkFrame(frame, body), body);
  }

  // Scopes keep the copy past this call, so it is a heap (materialized) frame, created only behind
  // boundaries; compiled block reads pass their own frame down instead.
  private static com.oracle.truffle.api.frame.MaterializedFrame forkFrame(
      com.oracle.truffle.api.frame.Frame frame, EvalContext ctx) {
    com.oracle.truffle.api.frame.MaterializedFrame copy =
        com.oracle.truffle.api.Truffle.getRuntime()
            .createMaterializedFrame(new Object[] {ctx}, frame.getFrameDescriptor());
    // Blocks force context-based locals, so no auxiliary frame slots need copying.
    return copy;
  }

  static final class BlockScope {
    // Present only for instrumented blocks, which evaluate initializers in a captured frame.
    private final com.oracle.truffle.api.frame.@Nullable MaterializedFrame frame;
    private final EvalContext context;
    private final @Nullable Object[] results;
    private final long @Nullable [] costs;

    // Carries each cached root read's attribute path together with its container-walk state, so a
    // restored {@code cel.block} binding is pattern-matched with its initializer's walk state
    // rather than whichever root read happened to run most recently.
    private record CachedAttribute(Attribute path, boolean walked) {}

    private @Nullable CachedAttribute @Nullable [] attributes;
    private int depth;

    BlockScope(
        ExprNode[] expressions,
        com.oracle.truffle.api.frame.@Nullable MaterializedFrame frame,
        EvalContext context) {
      this(expressions, frame, context, false);
    }

    BlockScope(
        ExprNode[] expressions,
        com.oracle.truffle.api.frame.@Nullable MaterializedFrame frame,
        EvalContext context,
        boolean replayCost) {
      this.frame = frame;
      this.context = context;
      results = new Object[expressions.length - 1];
      costs = replayCost ? new long[results.length] : null;
    }

    Object read(ExprNode initializer, int index, VirtualFrame callerFrame) {
      if (frame != null) return readInstrumented(initializer, index);
      return readValue(initializer, index, callerFrame);
    }

    @com.oracle.truffle.api.CompilerDirectives.TruffleBoundary
    @Nullable Object cached(int index) {
      return results[index];
    }

    // Cost replay is only used on scopes created with replayCost, which allocate costs.
    @SuppressWarnings("NullAway")
    @com.oracle.truffle.api.CompilerDirectives.TruffleBoundary
    long cachedCost(int index) {
      return costs[index];
    }

    @SuppressWarnings("NullAway") // As for cachedCost.
    @com.oracle.truffle.api.CompilerDirectives.TruffleBoundary
    void cache(int index, Object value, long cost) {
      results[index] = value;
      costs[index] = cost;
    }

    // read and readValue call these only when frame is non-null.
    @SuppressWarnings("NullAway")
    @com.oracle.truffle.api.CompilerDirectives.TruffleBoundary
    private Object readInstrumented(ExprNode initializer, int index) {
      return readValue(initializer, index, frame);
    }

    @SuppressWarnings("NullAway") // As for readInstrumented.
    @com.oracle.truffle.api.CompilerDirectives.TruffleBoundary
    private Object instrumentedInitializer(ExprNode initializer, EvalContext localContext) {
      return initializer.execute(forkFrame(frame, localContext), localContext);
    }

    private Object readValue(ExprNode initializer, int index, VirtualFrame callerFrame) {
      Object result = results[index];
      if (result == null) {
        if (depth >= context.environment.maxDepth)
          throw Values.error(
              CelException.Code.RESOURCE_EXHAUSTED, "block evaluation nesting limit exceeded");
        depth++;
        try {
          EvalContext localContext = context.fork();
          result =
              frame == null
                  ? initializer.execute(callerFrame, localContext)
                  : instrumentedInitializer(initializer, localContext);
        } catch (CelException e) {
          result = e;
        } finally {
          depth--;
        }
        results[index] = result;
        Attribute path = context.attribute();
        if (path != null) {
          if (attributes == null) attributes = new CachedAttribute[results.length];
          attributes[index] = new CachedAttribute(path, context.walked());
        }
      }
      CachedAttribute cached = attributes == null ? null : attributes[index];
      context.attribute(cached == null ? null : cached.path(), cached != null && cached.walked());
      if (result instanceof CelException error) throw error;
      return result;
    }
  }

  /** A binding owns one lexical snapshot and evaluates its initializer at most once. */
  static final class LazyBinding {
    private final EvalContext context;
    private final com.oracle.truffle.api.frame.@Nullable MaterializedFrame frame;
    private @Nullable Object result;
    private @Nullable Attribute attribute;
    // The walk state of the root read that produced {@link #attribute}; restored with it so the
    // binding's body is pattern-matched with the initializer's walk state.
    private boolean attributeWalked;

    // Plan-time folding evaluates without a frame (see Optimizer), so frame may be null.
    LazyBinding(
        @Nullable VirtualFrame frame, EvalContext context, boolean capture, boolean captureLocals) {
      // Initializer-local slots overlap body-local slots. Capture them only when the initializer
      // declares locals (or instrumentation observes the lexical scope); simple reads stay virtual.
      this.context = capture ? context.fork() : context;
      this.frame =
          captureLocals && frame != null ? captureFrame(frame.materialize(), this.context) : null;
    }

    @com.oracle.truffle.api.CompilerDirectives.TruffleBoundary
    private static com.oracle.truffle.api.frame.MaterializedFrame captureFrame(
        com.oracle.truffle.api.frame.MaterializedFrame frame, EvalContext context) {
      com.oracle.truffle.api.frame.MaterializedFrame copy = forkFrame(frame, context);
      for (int i = 0; i < frame.getFrameDescriptor().getNumberOfAuxiliarySlots(); i++)
        copy.setAuxiliarySlot(i, frame.getAuxiliarySlot(i));
      return copy;
    }

    Object read(ExprNode initializer, VirtualFrame caller) {
      if (result == null) {
        try {
          result = frame == null ? initializer.execute(caller, context) : readCaptured(initializer);
          attribute = context.attribute();
          attributeWalked = context.walked();
        } catch (CelException error) {
          result = error;
        }
      }
      context.attribute(attribute, attributeWalked);
      if (result instanceof CelException error) throw error;
      return result;
    }

    // read calls this only when frame is non-null.
    @SuppressWarnings("NullAway")
    @com.oracle.truffle.api.CompilerDirectives.TruffleBoundary
    private Object readCaptured(ExprNode initializer) {
      return initializer.execute(frame, context);
    }

    Object display() {
      return result == null ? "<lazy>" : result;
    }
  }

  // Macro nodes other than has() always allocate bindings, and each accumulator (mapped, sortKeys,
  // result) is allocated exactly when the flags that select its use are set.
  @SuppressWarnings("NullAway")
  private Object macro(VirtualFrame frame, EvalContext ctx) {
    if (name.equals("has")) return children[0].executePresence(frame, ctx);
    if (name.equals("bind")) {
      ctx.attribute(null);
      try {
        bindings[0].execute(
            frame,
            ctx,
            new LazyBinding(
                frame,
                ctx,
                instrumentedSource || isolatedInitializer,
                instrumentedSource || (isolatedInitializer && bindings[0].frameSlot >= 0)));
        return children[1].execute(frame, ctx);
      } finally {
        bindings[0].clear(frame, ctx);
      }
    }
    Object range = children[0].execute(frame, ctx);
    Attribute rangeAttribute = ctx.attribute();
    boolean rangeWalked = ctx.walked();
    if (observe && range instanceof PartialState.Missing) return ctx.consume(range);
    if (range instanceof Unknown) return range;
    String[] variables = names();
    if (name.equals("optMap") || name.equals("optFlatMap")) {
      OptionalValue o = optional(range);
      if (!o.present()) return o;
      try {
        bindings[0].execute(frame, ctx, o.value());
        Object mapped = children[1].execute(frame, ctx);
        if (mapped instanceof Unknown) return mapped;
        return name.equals("optMap") ? OptionalValue.of(mapped) : optional(mapped);
      } finally {
        bindings[0].clear(frame, ctx);
      }
    }
    Values.OwnedList values = HostCollections.range(range);
    if (!(range instanceof Values.OwnedList)) ctx.charge(values.size());
    boolean mapResult = name.equals("transformMap") || name.equals("transformMapEntry");
    boolean sorting = name.equals("sortBy");
    boolean mapping = name.equals("map") || name.startsWith("transform");
    boolean filtering = name.equals("filter");
    var mapped = mapResult ? HostCollections.numericKeyMap() : null;
    var sortKeys = sorting ? HostCollections.list() : null;
    long index = 0;
    var result =
        !countResult && !mapResult && (sorting || mapping || filtering)
            ? HostCollections.list()
            : null;
    long count = 0;
    Unknown unknown = null;
    CelException error = null;
    for (int position = 0; position < values.size(); position++) {
      Object item = values.get(position);
      ctx.tick();
      Object key = range instanceof List<?> && variables.length == 2 ? index : item;
      ctx.attribute(
          range instanceof List<?> && variables.length == 1
              ? ctx.qualify(rangeAttribute, index)
              : null,
          rangeWalked);
      try {
        bindings[0].execute(frame, ctx, ctx.iterationValue(key, ctx.attribute()));
        if (variables.length == 2) {
          ctx.attribute(
              ctx.qualify(rangeAttribute, range instanceof Map<?, ?> ? item : index), rangeWalked);
          bindings[1].execute(
              frame,
              ctx,
              ctx.iterationValue(
                  range instanceof Map<?, ?> m ? HostCollections.get(m, item) : item,
                  ctx.attribute()));
        }
        index++;
        Object predicate = children[1].execute(frame, ctx);
        if (predicate instanceof Unknown u) {
          unknown = unknown == null ? u : unknown.merge(u);
          continue;
        }
        if (sorting) {
          HostCollections.add(sortKeys, predicate);
          ctx.attribute(
              range instanceof List<?> ? ctx.qualify(rangeAttribute, position) : null, rangeWalked);
          Object selected = ctx.consume(ctx.iterationValue(item, ctx.attribute()));
          if (selected instanceof Unknown u) unknown = unknown == null ? u : unknown.merge(u);
          else HostCollections.add(result, selected);
          continue;
        }
        if (mapping) {
          if (children.length == 3) {
            if (!(predicate instanceof Boolean b)) throw Values.overload(name);
            if (!b) continue;
            predicate = children[2].execute(frame, ctx);
            if (predicate instanceof Unknown u) {
              unknown = unknown == null ? u : unknown.merge(u);
              continue;
            }
          }
          if (name.equals("transformMap")) mapped.putValidated(key, predicate);
          else if (name.equals("transformMapEntry")) {
            if (!(predicate instanceof Map<?, ?> entries)) throw Values.overload(name);
            mapped.mergeEntries(entries, ctx);
          } else if (countResult) count++;
          else HostCollections.add(result, predicate);
          continue;
        }
        if (!(predicate instanceof Boolean b)) throw Values.overload(name);
        if (name.equals("all") && !b) return false;
        if (name.equals("exists") && b) return true;
        if (b) {
          count++;
          if (filtering && !countResult) {
            ctx.attribute(
                range instanceof List<?> ? ctx.qualify(rangeAttribute, position) : null,
                rangeWalked);
            Object selected = ctx.consume(ctx.iterationValue(item, ctx.attribute()));
            if (selected instanceof Unknown u) unknown = unknown == null ? u : unknown.merge(u);
            else HostCollections.add(result, selected);
          }
        }
      } catch (CelException e) {
        if (e.code() == CelException.Code.RESOURCE_EXHAUSTED) throw e;
        if (!name.equals("all") && !name.equals("exists")) throw e;
        error = e;
      } finally {
        clearBindings(frame, ctx);
      }
    }
    if (unknown != null) return unknown;
    if (error != null) throw error;
    if (countResult) return count;
    return switch (name) {
      case "all" -> true;
      case "exists" -> false;
      case "exists_one", "existsOne" -> count == 1;
      case "transformMap", "transformMapEntry" -> mapped.freeze();
      case "sortBy" -> {
        // The canonical expansion evaluates keys before dispatching the list-only sort overload.
        // Keep its key-error/unknown precedence for dynamic and unchecked receivers.
        if (!(range instanceof List<?>)) throw Values.overload(name);
        yield ExtensionFunctions.sortBy(result, sortKeys, ctx);
      }
      default -> HostCollections.freezeList(result);
    };
  }

  // Only binding macros, which always allocate bindings, clear them.
  @SuppressWarnings("NullAway")
  @com.oracle.truffle.api.nodes.ExplodeLoop
  private void clearBindings(VirtualFrame frame, EvalContext ctx) {
    for (int binding = bindings.length - 1; binding >= 0; binding--)
      bindings[binding].clear(frame, ctx);
  }

  @com.oracle.truffle.api.nodes.ExplodeLoop
  private Object list(VirtualFrame frame, EvalContext ctx) {
    var list = HostCollections.list();
    Unknown unknown = null;
    CelException error = null;
    for (ExprNode child : children) {
      Object v;
      try {
        v = child.execute(frame, ctx);
      } catch (CelException e) {
        if (e.code() == CelException.Code.RESOURCE_EXHAUSTED) throw e;
        error = e;
        continue;
      }
      if (v instanceof Unknown u) {
        unknown = unknown == null ? u : unknown.merge(u);
        continue;
      }
      if (child.optionalEntry) {
        OptionalValue o = optional(v);
        if (!o.present()) continue;
        v = o.value();
      }
      HostCollections.add(list, v);
    }
    if (unknown != null) return unknown;
    if (error != null) throw error;
    return HostCollections.freezeList(list);
  }

  // k and v are both assigned whenever skip is false.
  @SuppressWarnings("NullAway")
  @com.oracle.truffle.api.nodes.ExplodeLoop
  private Object map(VirtualFrame frame, EvalContext ctx) {
    var map = HostCollections.numericKeyMap();
    Unknown unknown = null;
    CelException error = null;
    for (int i = 0; i < children.length; i += 2) {
      Object k = null, v = null;
      boolean skip = false;
      try {
        k = children[i].execute(frame, ctx);
        if (k instanceof Unknown u) {
          unknown = unknown == null ? u : unknown.merge(u);
          skip = true;
        }
      } catch (CelException e) {
        if (e.code() == CelException.Code.RESOURCE_EXHAUSTED) throw e;
        error = e;
        skip = true;
      }
      try {
        v = children[i + 1].execute(frame, ctx);
        if (v instanceof Unknown u) {
          unknown = unknown == null ? u : unknown.merge(u);
          skip = true;
        }
      } catch (CelException e) {
        if (e.code() == CelException.Code.RESOURCE_EXHAUSTED) throw e;
        error = e;
        skip = true;
      }
      if (skip) continue;
      if (children[i + 1].optionalEntry) {
        OptionalValue o = optional(v);
        if (!o.present()) continue;
        v = o.value();
      }
      // NumericKeyMap.putLiteral preserves map-literal error semantics ("invalid map key" /
      // "duplicate map key") while detecting cross-type Long/UInt duplicates in O(1) per entry.
      map.putLiteral(k, v);
    }
    if (unknown != null) return unknown;
    if (error != null) throw error;
    return map.freeze();
  }

  @com.oracle.truffle.api.nodes.ExplodeLoop
  private Object object(VirtualFrame frame, EvalContext ctx) {
    var fields = HostCollections.<String>map();
    String[] names = names();
    Unknown unknown = null;
    CelException error = null;
    for (int i = 0; i < children.length; i++) {
      Object v;
      try {
        v = children[i].execute(frame, ctx);
      } catch (CelException e) {
        if (e.code() == CelException.Code.RESOURCE_EXHAUSTED) throw e;
        error = e;
        continue;
      }
      if (children[i].optionalEntry && !(v instanceof Unknown)) {
        OptionalValue o = optional(v);
        if (!o.present()) continue;
        v = o.value();
      }
      if (v instanceof Unknown u) {
        unknown = unknown == null ? u : unknown.merge(u);
        continue;
      }
      HostCollections.put(fields, names[i], v);
    }
    if (unknown != null) return unknown;
    if (error != null) throw error;
    return construct(ctx, fields);
  }

  @com.oracle.truffle.api.CompilerDirectives.TruffleBoundary
  private Object construct(EvalContext ctx, Map<String, Object> fields) {
    try {
      // Planning admits object literals only for types registered in this environment.
      ObjectType literalType = Objects.requireNonNull(ctx.environment.objectTypes.get(name));
      Object constructed = literalType.construct(Collections.unmodifiableMap(fields));
      if (constructed instanceof WellKnownTypes.Any any) {
        String type = any.typeUrl().substring(any.typeUrl().lastIndexOf('/') + 1);
        ObjectType adapter = ctx.environment.objectTypes.get(type);
        if (adapter == null)
          throw Values.error(CelException.Code.INVALID_ARGUMENT, "unregistered Any type: " + type);
        constructed = adapter.decode(any.bytes());
      }
      return constructed;
    } catch (ArithmeticException | java.time.DateTimeException unused) {
      // CEL errors are stackless values and deliberately keep no host cause.
      throw Values.error(CelException.Code.OVERFLOW, "protobuf value out of range");
    } catch (IllegalArgumentException | ClassCastException e) {
      // Ill-typed field values from unchecked or dyn-typed construction must surface as a
      // catchable CEL error, not a host exception (mirrors ProtobufType.construct).
      throw Values.error(
          CelException.Code.INVALID_ARGUMENT,
          "invalid well-known type construction: " + e.getMessage());
    }
  }
}
