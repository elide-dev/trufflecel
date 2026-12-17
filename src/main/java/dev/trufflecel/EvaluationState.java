package dev.trufflecel;

import java.util.*;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;

/** Optional observable execution state; ordinary calls allocate none of this state. */
final class EvaluationState {
  final long budget;
  final EvaluationOptions.@Nullable Control control;
  final @Nullable TraceListener trace;
  final @Nullable PartialState partial;
  final Map<String, Function<List<Object>, Object>> functions;

  // Built by Program before the call target runs: an unknown late-bound id is an embedder option
  // mistake reported before evaluation, so the stack trace is the diagnostic.
  @SuppressWarnings("TruffleStackfulException")
  EvaluationState(Environment environment, EvaluationOptions options) {
    budget = options.budget == 0 ? environment.budget : options.budget;
    control = options.control();
    trace = options.trace;
    partial =
        options.partial == null ? null : new PartialState(options.partial, environment.container);
    functions = options.functions;
    for (String id : functions.keySet()) {
      boolean declared = false;
      for (var signatures : environment.overloads.values())
        for (var signature : signatures)
          if (signature.id().equals(id) && signature.lateBound()) declared = true;
      if (!declared)
        throw new IllegalArgumentException("not a declared late-bound overload: " + id);
    }
  }
}
