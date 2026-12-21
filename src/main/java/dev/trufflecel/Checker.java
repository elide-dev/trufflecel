package dev.trufflecel;

import java.util.*;
import org.jspecify.annotations.Nullable;

final class Checker {
  private final Environment env;
  private final Map<String, CelType> declarations;
  private final boolean strict;
  private @Nullable List<CelType> blockTypes;
  private @Nullable List<CelException.Issue> issues;
  // Most expressions read only one root binding. Allocate a set only for multiple roots.
  private @Nullable Object rootBindings;
  private int depth;

  Checker(Environment env, Map<String, CelType> declarations, boolean strict) {
    this.env = env;
    this.declarations = declarations;
    this.strict = strict;
  }

  CelType check(ExprNode n, Map<String, CelType> locals) {
    return check(n, locals, false);
  }

  /**
   * The proto.hasExt macro desugars to {@code has(SELECT(extensionSelect=true))}; its child SELECT
   * shares the {@code extensionSelect} flag with standalone {@code proto.getExt} value reads. The
   * {@code hasExtTarget} flag is set only for that immediate child so the {@code proto.getExt}
   * allowlist/library gate in {@link #checkNode} fires for value reads but not for the operand of a
   * presence test, whose policy is enforced by the MACRO arm's own {@code proto.hasExt} gate.
   */
  CelType check(ExprNode n, Map<String, CelType> locals, boolean hasExtTarget) {
    if (depth == 0) {
      issues = null;
      rootBindings = null;
    }
    depth++;
    CelType result;
    try {
      // A failed child becomes dyn for recovery, preventing spurious parent type mismatches.
      result =
          n.fold != null && n.fold.error() == null
              ? Values.type(n.fold.value())
              : checkNode(n, locals, hasExtTarget);
    } catch (CelException error) {
      if (error.code() == CelException.Code.RESOURCE_EXHAUSTED) throw error;
      for (var issue : error.issues()) report(n.issue(issue.code(), issue.message()));
      result = CelType.DYN;
    } finally {
      depth--;
    }
    n.checkedType = result;
    if (depth == 0 && issues != null) {
      issues.sort(Comparator.comparingInt(CelException.Issue::offset));
      throw new CelException(issues);
    }
    return result;
  }

  @SuppressWarnings("unchecked")
  private void rootBinding(String name) {
    if (rootBindings == null) rootBindings = name;
    else if (rootBindings instanceof String first) {
      if (!first.equals(name)) {
        var names = new HashSet<String>();
        names.add(first);
        names.add(name);
        rootBindings = names;
      }
    } else ((Set<String>) rootBindings).add(name);
  }

  /**
   * Records every spelling an unchecked root can read at evaluation time. Eval walks the container
   * for an unchecked root, so the container-prefixed spellings (plus the bare name) are all
   * candidates; recording each one lets the borrowed-bindings conversion cache allocate a slot for
   * whichever spelling evaluation resolves, mirroring the checked path where the resolved layout
   * key equals the eval spelling. Absolute names never walk the container, so they keep one slot.
   */
  private void uncheckedRootBinding(String name, boolean absolute) {
    rootBinding(name);
    if (absolute) return;
    String prefix = env.container;
    while (!prefix.isEmpty()) {
      rootBinding(prefix + "." + name);
      int dot = prefix.lastIndexOf('.');
      prefix = dot < 0 ? "" : prefix.substring(0, dot);
    }
  }

  @SuppressWarnings("unchecked")
  Map<String, Integer> bindingLayout() {
    if (rootBindings == null) return Map.of();
    return rootBindings instanceof String name
        ? env.bindingLayout(name)
        : env.bindingLayout((Set<String>) rootBindings);
  }

  private CelType checkNode(ExprNode n, Map<String, CelType> locals, boolean hasExtTarget) {
    // Resolves @CompilationFinal node state in place, before any call target exists.
    com.oracle.truffle.api.CompilerAsserts.neverPartOfCompilation();
    if (n.extensionSelect && !hasExtTarget) {
      env.libraryPolicy.name("proto.getExt", n.offset);
      env.libraryPolicy.library("proto.getExt", CelType.DYN, n.offset);
    }
    String qualified = n.qualifiedName();
    if (qualified != null && !locals.containsKey(rootSegment(qualified))) {
      String name = env.resolve(qualified, declarations.keySet());
      if (name != null) {
        n.kind = ExprNode.Kind.IDENT;
        n.name = qualified.startsWith(".") ? "." + name : name;
        // Only unchecked planning leaves the name unresolved; checked names are exact.
        n.containerLookup(!strict);
        // Eval walks the container for unchecked roots, so its spelling may differ from the
        // resolved declaration name; record every candidate spelling (checked names are exact).
        if (strict) rootBinding(name);
        else uncheckedRootBinding(name, qualified.startsWith("."));
        return Values.present(declarations, name);
      }
      name = env.resolve(qualified, env.constants.keySet());
      if (name != null) {
        n.kind = ExprNode.Kind.CONSTANT;
        n.value = env.constants.get(name);
        return Values.type(n.payload());
      }
      name = env.resolve(qualified, env.objectTypes.keySet());
      CelType type =
          name == null
              ? Environment.builtinType(
                  qualified.startsWith(".") ? qualified.substring(1) : qualified)
              : CelType.of(name);
      if (type != null) {
        n.kind = ExprNode.Kind.CONSTANT;
        n.value = type;
        return CelType.type(type);
      }
    }
    return switch (n.kind) {
      case COMPREHENSION -> {
        String[] names = n.names();
        CelType range = check(n.children[0], locals);
        require(
            n,
            range.isDyn() || range.name().equals("list") || range.name().equals("map"),
            "invalid comprehension range");
        CelType init = check(n.children[1], locals);
        var scope = new HashMap<>(locals);
        scope.put(names[0], init);
        scope.put(
            names[1],
            !names[2].isEmpty() && range.name().equals("list") ? CelType.INT : parameter(range, 0));
        if (!names[2].isEmpty())
          scope.put(names[2], parameter(range, range.name().equals("map") ? 1 : 0));
        require(
            n,
            CelType.BOOL.accepts(check(n.children[2], scope)),
            "comprehension condition must be bool");
        CelType step = check(n.children[3], scope);
        require(n, init.accepts(step), "comprehension accumulator type mismatch");
        var resultScope = new HashMap<>(locals);
        resultScope.put(names[0], CelType.join(init, step));
        yield check(n.children[4], resultScope);
      }
      case BLOCK_INDEX -> {
        env.libraryPolicy.name(n.name, n.offset);
        env.libraryPolicy.library(n.name, CelType.DYN, n.offset);
        int index = Math.toIntExact((Long) n.payload());
        if (blockTypes == null || index >= blockTypes.size())
          throw failure(n, "block index must reference an earlier slot in the current block");
        yield blockTypes.get(index);
      }
      case BLOCK -> {
        env.libraryPolicy.name(n.name, n.offset);
        env.libraryPolicy.library(n.name, CelType.DYN, n.offset);
        var outer = blockTypes;
        blockTypes = new ArrayList<>();
        try {
          for (int i = 0; i < n.children.length - 1; i++)
            blockTypes.add(check(n.children[i], locals));
          yield check(n.children[n.children.length - 1], locals);
        } finally {
          blockTypes = outer;
        }
      }
      case CONSTANT -> n.value instanceof CelType t ? CelType.type(t) : Values.type(n.payload());
      case IDENT -> {
        if (locals.containsKey(n.name)) yield locals.get(n.name);
        if (strict) throw failure(n, "undeclared reference: " + n.name);
        boolean absolute = n.name.startsWith(".");
        n.containerLookup(true);
        // Eval walks the container for unchecked roots; record each candidate spelling so the
        // borrowed-bindings conversion cache hits whichever one evaluation resolves.
        uncheckedRootBinding(absolute ? n.name.substring(1) : n.name, absolute);
        yield CelType.DYN;
      }
      case SELECT, INDEX -> {
        CelType operand = check(n.children[0], locals);
        if (n.extensionSelect) {
          if (operand.isDyn()) yield CelType.DYN;
          ObjectType type = env.objectTypes.get(operand.name());
          String extension = type == null ? null : env.resolve(n.name, type.extensions().keySet());
          require(n, extension != null, "unregistered protobuf extension: " + n.name);
          if (extension == null) yield CelType.DYN;
          n.name = "." + extension;
          // A resolved extension implies a registered type.
          yield Values.present(Objects.requireNonNull(type).extensions(), extension);
        }
        boolean optional = Boolean.TRUE.equals(n.value) || operand.name().equals("optional_type");
        if (operand.name().equals("optional_type")) operand = parameter(operand, 0);
        CelType result = CelType.DYN;
        if (n.kind == ExprNode.Kind.SELECT) {
          if (operand.name().equals("map")) result = parameter(operand, 1);
          else if (!operand.isDyn()) {
            ObjectType type = env.objectTypes.get(operand.name());
            ObjectType selectable =
                type != null && !env.constructorOnlyTypes.contains(operand.name()) ? type : null;
            require(
                n,
                selectable != null && selectable.fields().containsKey(n.name),
                "undefined field: " + n.name);
            if (selectable != null) result = selectable.fields().getOrDefault(n.name, CelType.DYN);
          }
        } else {
          CelType index = check(n.children[1], locals);
          if (operand.name().equals("list")) {
            require(n, CelType.INT.accepts(index), "list index must be int");
            result = parameter(operand, 0);
          } else if (operand.name().equals("map")) {
            require(n, parameter(operand, 0).accepts(index), "map key type mismatch");
            result = parameter(operand, 1);
          } else require(n, operand.isDyn(), "cannot index " + operand);
        }
        yield optional ? optional(result) : result;
      }
      case LIST -> {
        CelType element = null;
        for (ExprNode child : n.children) {
          CelType t = entryType(child, locals);
          element = element == null ? t : CelType.join(element, t);
        }
        yield CelType.list(element == null ? CelType.UNBOUND : element);
      }
      case MAP -> {
        CelType key = null, value = null;
        for (int i = 0; i < n.children.length; i += 2) {
          CelType k = check(n.children[i], locals), v = entryType(n.children[i + 1], locals);
          require(
              n,
              k.isDyn()
                  || Set.of(CelType.INT, CelType.UINT, CelType.BOOL, CelType.STRING).contains(k),
              "invalid map key type: " + k);
          key = key == null ? k : CelType.join(key, k);
          value = value == null ? v : CelType.join(value, v);
        }
        yield CelType.map(
            key == null ? CelType.UNBOUND : key, value == null ? CelType.UNBOUND : value);
      }
      case OBJECT -> {
        String name = env.resolve(n.name, env.objectTypes.keySet());
        String[] fields = n.names();
        var actual = new ArrayList<CelType>();
        for (ExprNode child : n.children) actual.add(entryType(child, locals));
        if (name == null) throw failure(n, "unknown object type: " + n.name);
        n.name = name;
        ObjectType type = Values.present(env.objectTypes, name);
        for (int i = 0; i < n.children.length; i++) {
          CelType expected = type.fields().get(fields[i]);
          if (expected == null)
            report(n.issue(CelException.Code.TYPE, "undefined field: " + fields[i]));
          if (expected != null)
            require(
                n,
                expected.accepts(actual.get(i))
                    || (actual.get(i).equals(CelType.NULL) && expected.nullable()),
                "field type mismatch: " + fields[i]);
        }
        yield WellKnownTypes.mapped(name);
      }
      case CONDITIONAL -> {
        require(n, CelType.BOOL.accepts(check(n.children[0], locals)), "condition must be bool");
        CelType yes = check(n.children[1], locals), no = check(n.children[2], locals);
        yield CelType.join(yes, no);
      }
      case MACRO -> {
        String function =
            n.name.equals("bind")
                ? "cel.bind"
                : n.name.equals("has") && n.children[0].extensionSelect ? "proto.hasExt" : n.name;
        env.libraryPolicy.name(function, n.offset);
        env.libraryPolicy.library(function, CelType.DYN, n.offset);
        if (n.value instanceof String[] names && names.length == 2)
          env.libraryPolicy.library("transformList", CelType.DYN, n.offset);
        if (n.name.equals("has")) {
          require(n, n.children[0].kind == ExprNode.Kind.SELECT, "has requires a field selection");
          // The has macro's extensionSelect child is the operand of a proto.hasExt presence test,
          // gated above as proto.hasExt; it must not be re-gated as a proto.getExt value read.
          check(n.children[0], locals, n.children[0].extensionSelect);
          yield CelType.BOOL;
        }
        CelType range = check(n.children[0], locals);
        String[] variables = n.names();
        var scope = new HashMap<>(locals);
        if (n.name.equals("bind")) {
          scope.put(variables[0], range);
          yield check(n.children[1], scope);
        }
        if (n.name.equals("optMap") || n.name.equals("optFlatMap")) {
          require(
              n,
              range.isDyn() || range.name().equals("optional_type"),
              "optional receiver required");
          scope.put(variables[0], parameter(range, 0));
          CelType body = check(n.children[1], scope);
          if (n.name.equals("optMap")) yield optional(body);
          require(
              n, body.isDyn() || body.name().equals("optional_type"), "optional result required");
          yield body;
        }
        require(
            n,
            range.isDyn() || range.name().equals("list") || range.name().equals("map"),
            "macro range must be list or map");
        scope.put(
            variables[0],
            variables.length == 2 && range.name().equals("list")
                ? CelType.INT
                : parameter(range, 0));
        if (variables.length == 2)
          scope.put(variables[1], parameter(range, range.name().equals("map") ? 1 : 0));
        CelType body = check(n.children[1], scope);
        if (n.name.equals("sortBy")) {
          require(n, range.isDyn() || range.name().equals("list"), "sortBy requires list");
          require(n, ExtensionFunctions.comparable(body), "sortBy key must be comparable");
          yield range;
        }
        if (n.name.equals("map") || n.name.startsWith("transform")) {
          if (n.children.length == 3) {
            require(n, CelType.BOOL.accepts(body), "macro predicate must be bool");
            body = check(n.children[2], scope);
          }
          if (n.name.equals("transformMap")) yield CelType.map(scope.get(variables[0]), body);
          if (n.name.equals("transformMapEntry")) {
            require(
                n,
                body.isDyn() || body.name().equals("map"),
                "transformMapEntry requires map result");
            yield body;
          }
          yield CelType.list(body);
        }
        require(n, CelType.BOOL.accepts(body), "macro predicate must be bool");
        if (n.name.equals("filter")) yield CelType.list(parameter(range, 0));
        yield CelType.BOOL;
      }
      case CALL -> call(n, locals);
    };
  }

  /**
   * The text before the first dot, or all of {@code name}; an empty leading segment stays empty.
   */
  private static String rootSegment(String name) {
    int dot = name.indexOf('.');
    return dot < 0 ? name : name.substring(0, dot);
  }

  private boolean boundPrefix(String prefix, Map<String, CelType> locals) {
    String root = rootSegment(prefix);
    return locals.containsKey(root)
        || env.resolve(root, declarations.keySet()) != null
        || env.resolve(root, env.constants.keySet()) != null;
  }

  private CelType call(ExprNode n, Map<String, CelType> locals) {
    com.oracle.truffle.api.CompilerAsserts.neverPartOfCompilation();
    if (Boolean.TRUE.equals(n.value)) {
      String prefix = n.children[0].qualifiedName();
      if (prefix != null && prefix.startsWith(".")) prefix = prefix.substring(1);
      boolean namespace = false;
      String expandedPrefix = null;
      if (prefix != null && !boundPrefix(prefix, locals)) {
        namespace = true;
        expandedPrefix = env.expandAlias(prefix);
      }
      if (namespace
          && (ExtensionFunctions.namespaced(expandedPrefix, n.name)
              || ("optional".equals(expandedPrefix)
                  && Set.of("of", "none", "ofNonZeroValue").contains(n.name)))) {
        n.name = expandedPrefix + "." + n.name;
        n.children = Arrays.copyOfRange(n.children, 1, n.children.length);
        n.value = false;
      }
      String resolved =
          !namespace ? null : env.resolve(prefix + "." + n.name, env.functions.keySet());
      if (resolved != null) {
        n.name = resolved;
        n.children = Arrays.copyOfRange(n.children, 1, n.children.length);
        n.value = false;
      }
    } else {
      String resolved = env.resolve(n.name, env.functions.keySet());
      if (resolved != null) n.name = resolved;
    }
    env.libraryPolicy.name(n.name, n.offset);
    n.extensionCall = ExtensionFunctions.supports(n.name);
    n.optionalFallback = n.name.equals("or") || n.name.equals("orValue");
    n.stringPredicate =
        n.name.equals("contains") || n.name.equals("startsWith") || n.name.equals("endsWith");
    // Registered overload lists are never empty.
    var signatures = env.overloads.getOrDefault(n.name, List.of());
    n.customOverloads =
        !signatures.isEmpty() && (signatures.size() > 1 || signatures.get(0).receiver() != null);
    // Custom-overload calls dispatch at runtime through FunctionOverloads.select, which refines
    // every argument through the registered ObjectType adapters before matching — for every name,
    // including standard builtins, get* names, and extension names. Build two argument-type lists
    // so the checker mirrors that dispatch without breaking the builtin fallback:
    //   • `types`         — the raw static argument types; used by the single-global host path
    //                       below and by the name-specific builtin switch at the end.
    //   • `refinedTypes`  — each constant/folded argument additionally refined through the
    //                       adapters, mirroring `FunctionOverloads.select`; used only by the
    //                       custom-signature matching loop. When `customOverloads` is false the
    //                       runtime instead uses `Functions.applyHost` (Values.type only, no
    //                       refinement), so the refined list is left empty and unused.
    // The two-list split keeps the builtin fallback on the raw static types: a standard builtin
    // with unmatched custom overloads must fall back to `FunctionOverloads.standard`, whose switch
    // checks accept the raw scalar types the builtin operates on at runtime (string for size,
    // double for the time getters, …); feeding it a refined adapter type (e.g. `wrapped`) would
    // reject calls the runtime accepts. Only constants and folded values can be refined at check
    // time: the checker runs before the Optimizer computes folds (and again, under STRICT, after),
    // so parser constants are read via a CONSTANT node's value and folded subtrees via their Fold
    // — the same two sources Optimizer.hostOverload reads. Earlier the refinement was gated off for
    // standard/get*/extension names, which hid adapter-matching custom overloads on those names
    // while the runtime still dispatched them.
    var types = new ArrayList<CelType>();
    var refinedTypes = new ArrayList<CelType>();
    for (ExprNode child : n.children) {
      CelType type = check(child, locals);
      types.add(type);
      if (n.customOverloads) {
        Object raw =
            child.fold != null && child.fold.error() == null
                ? child.fold.value()
                : child.kind == ExprNode.Kind.CONSTANT && !(child.value instanceof Unknown)
                    ? child.value
                    : null;
        CelType refined = type;
        if (raw != null)
          for (ObjectType adapter : env.runtimeObjectTypes)
            if (adapter.accepts(raw)) {
              refined = CelType.of(adapter.name());
              break;
            }
        refinedTypes.add(refined);
      }
    }
    if (n.customOverloads) {
      n.standardOverload = FunctionOverloads.standard(n.name);
      CelType result = null;
      var ids = new ArrayList<String>();
      for (var signature : signatures) {
        if (!FunctionOverloads.matches(signature, Boolean.TRUE.equals(n.value), refinedTypes))
          continue;
        var bindings = new HashMap<String, CelType>();
        for (int i = 0; i < refinedTypes.size(); i++)
          bind(n, signature.binding().arguments().get(i), refinedTypes.get(i), bindings);
        CelType next = substitute(signature.binding().result(), bindings);
        result = result == null ? next : CelType.join(result, next);
        ids.add(signature.id());
      }
      n.overloadIds = List.copyOf(ids);
      if (result != null) return result;
      require(n, FunctionOverloads.standard(n.name), "no matching overload: " + n.name);
    }
    var custom = n.customOverloads ? null : env.functions.get(n.name);
    // A single-global host binding whose name dispatches to a standard builtin or extension first
    // never reaches the host binding at runtime, so the host declaration must not drive static
    // argument checking or the exported result type.  first/last are the exception: the runtime
    // keeps an existing host binding ahead of the new optional list helpers (extensionCall = false
    // below), so the host declaration is authoritative for those two names.  Mirrors
    // Optimizer.hostOverload.
    if (custom != null
        && !Optimizer.STANDARD.contains(n.name)
        && !n.name.startsWith("get")
        && (!ExtensionFunctions.supports(n.name)
            || n.name.equals("first")
            || n.name.equals("last"))) {
      n.overloadIds = List.of(signatures.get(0).id());
      // New optional list helpers must not take over existing host functions.
      if (n.name.equals("first") || n.name.equals("last")) n.extensionCall = false;
      require(n, types.size() == custom.arguments().size(), "incorrect argument count");
      var bindings = new HashMap<String, CelType>();
      if (types.size() == custom.arguments().size())
        for (int i = 0; i < types.size(); i++)
          bind(n, custom.arguments().get(i), types.get(i), bindings);
      return substitute(custom.result(), bindings);
    }
    int count = types.size();
    env.libraryPolicy.library(n.name, types.isEmpty() ? CelType.DYN : types.get(0), n.offset);
    CelType a = count > 0 ? types.get(0).unwrapped() : CelType.DYN,
        b = count > 1 ? types.get(1).unwrapped() : CelType.DYN;
    CelType extension = ExtensionFunctions.check(n.name, types, strict, n.offset);
    if (extension != null) return extension;
    switch (n.name) {
      case "value", "hasValue", "or", "orValue":
        require(
            n,
            count == (n.name.startsWith("or") ? 2 : 1)
                && (a.isDyn() || a.name().equals("optional_type")),
            "invalid optional arguments");
        if (n.name.equals("hasValue")) return CelType.BOOL;
        if (n.name.equals("or")) {
          require(n, a.accepts(b), "optional fallback type mismatch");
          return CelType.join(a, b);
        }
        if (n.name.equals("orValue")) {
          require(n, parameter(a, 0).accepts(b), "optional fallback type mismatch");
          return CelType.join(parameter(a, 0), b);
        }
        return parameter(a, 0);
      case "@not_strictly_false":
        require(n, count == 1, "invalid condition helper");
        return CelType.BOOL;
      case "&&", "||":
        require(
            n,
            count == 2 && CelType.BOOL.accepts(a) && CelType.BOOL.accepts(b),
            "logical operands must be bool");
        return CelType.BOOL;
      case "!":
        require(n, count == 1 && CelType.BOOL.accepts(a), "negation requires bool");
        return CelType.BOOL;
      case "neg":
        require(
            n,
            count == 1 && (a.isDyn() || a.equals(CelType.INT) || a.equals(CelType.DOUBLE)),
            "negation requires int or double");
        return a;
      case "==", "!=":
        require(
            n,
            count == 2
                && ((a.name().equals("type") && b.name().equals("type"))
                    || a.accepts(b)
                    || (a.isNumeric() && b.isNumeric())
                    || a.equals(CelType.NULL)
                    || b.equals(CelType.NULL)),
            "incompatible equality operands");
        return CelType.BOOL;
      case "<", "<=", ">", ">=":
        require(
            n,
            count == 2
                && (a.isDyn()
                    || b.isDyn()
                    || (a.isNumeric() && b.isNumeric())
                    || (a.equals(b)
                        && Set.of(
                                CelType.STRING,
                                CelType.BYTES,
                                CelType.BOOL,
                                CelType.TIMESTAMP,
                                CelType.DURATION)
                            .contains(a))),
            "incompatible comparison operands");
        return CelType.BOOL;
      case "in":
        require(
            n,
            count == 2 && (b.isDyn() || b.name().equals("list") || b.name().equals("map")),
            "membership requires list or map");
        return CelType.BOOL;
      case "+", "-", "*", "/", "%":
        {
          require(n, count == 2, "binary operator requires two arguments");
          if (a.isDyn() || b.isDyn()) return CelType.DYN;
          if (n.name.equals("+") && a.equals(CelType.DURATION) && b.equals(CelType.TIMESTAMP))
            return CelType.TIMESTAMP;
          if ((n.name.equals("+") || n.name.equals("-"))
              && a.equals(CelType.TIMESTAMP)
              && b.equals(CelType.DURATION)) return CelType.TIMESTAMP;
          if (n.name.equals("-") && a.equals(CelType.TIMESTAMP) && b.equals(CelType.TIMESTAMP))
            return CelType.DURATION;
          if (n.name.equals("+") && a.name().equals("list") && b.name().equals("list"))
            return CelType.join(a, b);
          boolean valid =
              a.equals(b)
                  && ((a.isNumeric() && (!n.name.equals("%") || !a.equals(CelType.DOUBLE)))
                      || (n.name.equals("+")
                          && (a.equals(CelType.STRING) || a.equals(CelType.BYTES)))
                      || ((n.name.equals("+") || n.name.equals("-"))
                          && a.equals(CelType.DURATION)));
          require(n, valid, "no matching overload: " + n.name);
          return a;
        }
      case "optional.none":
        require(n, count == 0, "optional.none takes no arguments");
        return new CelType("optional_type", List.of(CelType.UNBOUND));
      case "optional.of", "optional.ofNonZeroValue":
        require(n, count == 1, "optional.of takes one argument");
        return new CelType("optional_type", List.of(a));
      case "dyn":
        require(n, count == 1, "dyn requires one argument");
        return CelType.DYN;
      case "type":
        require(n, count == 1, "type requires one argument");
        return CelType.type(a);
      case "size":
        require(
            n,
            count == 1
                && (a.isDyn() || Set.of("string", "bytes", "list", "map").contains(a.name())),
            "size requires string, bytes, list, or map");
        return CelType.INT;
      case "contains", "startsWith", "endsWith", "matches":
        require(
            n,
            count == 2 && CelType.STRING.accepts(a) && CelType.STRING.accepts(b),
            "string function requires strings");
        return CelType.BOOL;
      case "int", "uint", "double", "bool", "string", "bytes", "timestamp", "duration":
        require(n, count == 1, "conversion requires one argument");
        Set<CelType> accepted =
            switch (n.name) {
              case "int" ->
                  Set.of(
                      CelType.INT, CelType.UINT, CelType.DOUBLE, CelType.STRING, CelType.TIMESTAMP);
              case "uint", "double" ->
                  Set.of(CelType.INT, CelType.UINT, CelType.DOUBLE, CelType.STRING);
              case "bool" -> Set.of(CelType.BOOL, CelType.STRING);
              case "string" ->
                  Set.of(
                      CelType.BOOL,
                      CelType.INT,
                      CelType.UINT,
                      CelType.DOUBLE,
                      CelType.STRING,
                      CelType.BYTES,
                      CelType.TIMESTAMP,
                      CelType.DURATION,
                      CelType.of("net.IP"),
                      CelType.of("net.CIDR"));
              case "bytes" -> Set.of(CelType.BYTES, CelType.STRING);
              case "timestamp" -> Set.of(CelType.TIMESTAMP, CelType.INT, CelType.STRING);
              default -> Set.of(CelType.DURATION, CelType.STRING);
            };
        require(n, a.isDyn() || accepted.contains(a), "invalid conversion input: " + a);
        return switch (n.name) {
          case "timestamp" -> CelType.TIMESTAMP;
          case "duration" -> CelType.DURATION;
          // The remaining conversion names are all builtin types.
          default -> Objects.requireNonNull(Environment.builtinType(n.name));
        };
      case "getFullYear",
      "getMonth",
      "getDayOfYear",
      "getDayOfMonth",
      "getDate",
      "getDayOfWeek",
      "getHours",
      "getMinutes",
      "getSeconds",
      "getMilliseconds":
        require(
            n,
            (count == 1 || (count == 2 && CelType.STRING.accepts(b)))
                && (a.isDyn() || a.equals(CelType.TIMESTAMP) || a.equals(CelType.DURATION)),
            "invalid date/time function arguments");
        return CelType.INT;
      default:
        require(n, false, "undeclared function: " + n.name);
        return CelType.DYN;
    }
  }

  private static CelType optional(CelType type) {
    return new CelType("optional_type", List.of(type));
  }

  private CelType entryType(ExprNode n, Map<String, CelType> locals) {
    CelType type = check(n, locals);
    if (!n.optionalEntry) return type;
    require(
        n,
        type.isDyn() || type.name().equals("optional_type"),
        "optional entry requires optional value");
    return parameter(type, 0);
  }

  private void bind(ExprNode n, CelType expected, CelType actual, Map<String, CelType> bindings) {
    if (expected.name().startsWith("$")) {
      CelType existing = bindings.get(expected.name());
      if (existing == null || existing.accepts(actual) || actual.accepts(existing)) {
        bindings.merge(expected.name(), actual, CelType::join);
        return;
      }
      if (existing.isNumeric() && actual.isNumeric()) {
        bindings.merge(expected.name(), actual, (a, b) -> CelType.DYN);
        return;
      }
      require(n, false, "function argument type mismatch");
      return;
    }
    require(n, expected.accepts(actual), "function argument type mismatch");
    if (actual.isDyn()) {
      for (CelType child : expected.parameters()) bind(n, child, CelType.DYN, bindings);
      return;
    }
    for (int i = 0; i < expected.parameters().size(); i++)
      bind(n, expected.parameters().get(i), parameter(actual, i), bindings);
  }

  private static CelType substitute(CelType type, Map<String, CelType> bindings) {
    if (type.name().startsWith("$")) return bindings.getOrDefault(type.name(), CelType.UNBOUND);
    return new CelType(
        type.name(), type.parameters().stream().map(t -> substitute(t, bindings)).toList());
  }

  static CelType parameter(CelType type, int index) {
    return type.parameters().size() > index ? type.parameters().get(index) : CelType.DYN;
  }

  private void require(ExprNode n, boolean condition, String message) {
    if (strict && !condition) report(n.issue(CelException.Code.TYPE, message));
  }

  private void report(CelException.Issue issue) {
    if (issues == null) issues = new ArrayList<>();
    if (issues.size() < CelException.MAX_ISSUES && !issues.contains(issue)) issues.add(issue);
  }

  private static CelException failure(ExprNode n, String message) {
    return new CelException(List.of(n.issue(CelException.Code.TYPE, message)));
  }
}
