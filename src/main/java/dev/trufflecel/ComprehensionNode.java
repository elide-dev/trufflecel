package dev.trufflecel;

import com.oracle.truffle.api.frame.VirtualFrame;
import java.util.*;
import org.jspecify.annotations.Nullable;

/** Canonical CEL accumulator loops, including arbitrary non-macro comprehensions. */
final class ComprehensionNode extends ExprNode {
  ComprehensionNode(String[] names, ExprNode... children) {
    this(names, 0, children);
  }

  ComprehensionNode(String[] names, int offset, ExprNode... children) {
    super(Kind.COMPREHENSION, "", names, offset, children);
    bindings = bindingWriters(names, names[2].isEmpty() ? 2 : 3, offset);
  }

  void resolveComprehensionLocals(ArrayList<String> locals) {
    children[0].resolveLocals(locals, null);
    children[1].resolveLocals(locals, null);
    int outer = locals.size();
    String[] names = names();
    locals.add(names[0]);
    locals.add(names[1]);
    if (!names[2].isEmpty()) locals.add(names[2]);
    children[2].resolveLocals(locals, null);
    children[3].resolveLocals(locals, null);
    while (locals.size() > outer + 1) locals.remove(locals.size() - 1);
    children[4].resolveLocals(locals, null);
    locals.remove(locals.size() - 1);
  }

  @SuppressWarnings("NullAway") // The constructor always allocates bindings.
  Object executeComprehension(VirtualFrame frame, EvalContext ctx) {
    Object range = children[0].execute(frame, ctx);
    Attribute rangeAttribute = ctx.attribute();
    if (observe && range instanceof PartialState.Missing) return ctx.consume(range);
    if (range instanceof Unknown) return range;
    Object accumulator = children[1].execute(frame, ctx);
    Attribute accumulatorAttribute = ctx.attribute();
    Values.OwnedList items = HostCollections.range(range);
    if (!(range instanceof Values.OwnedList)) ctx.charge(items.size());
    String[] names = names();
    long index = 0;
    Unknown unknown = null;
    boolean shortCircuited = false;
    for (int position = 0; position < items.size(); position++) {
      Object item = items.get(position);
      ctx.tick();
      ctx.attribute(accumulatorAttribute);
      try {
        bindings[0].execute(frame, ctx, accumulator);
        ctx.attribute(
            range instanceof List<?> && names[2].isEmpty()
                ? ctx.qualify(rangeAttribute, index)
                : null);
        bindings[1].execute(
            frame,
            ctx,
            ctx.iterationValue(
                range instanceof List<?> && !names[2].isEmpty() ? index : item, ctx.attribute()));
        if (bindings.length == 3) {
          ctx.attribute(ctx.qualify(rangeAttribute, range instanceof Map<?, ?> ? item : index));
          bindings[2].execute(
              frame,
              ctx,
              ctx.iterationValue(
                  range instanceof Map<?, ?> map ? HostCollections.get(map, item) : item,
                  ctx.attribute()));
        }
        index++;
        Object condition = children[2].execute(frame, ctx);
        if (Boolean.FALSE.equals(condition)) {
          shortCircuited = true;
          break;
        }
        if (condition instanceof Unknown u) {
          unknown = unknown == null ? u : unknown.merge(u);
          continue;
        }
        if (!Boolean.TRUE.equals(condition)) throw Values.overload("comprehension condition");
        try {
          Object step = children[3].execute(frame, ctx);
          // A _?_:_ step may yield Unknown either from an undecided condition (the accumulator
          // was not updated) or from a decided condition selecting a branch whose value is itself a
          // declared-unknown Unknown (which IS the new accumulator). Assign the step in both cases
          // so a branch-derived Unknown becomes the accumulator; carry-merge the per-iteration
          // Unknown for the final report, mirroring ExprNode.macro's merge-and-continue.
          if (step instanceof Unknown u && children[3].kind == Kind.CONDITIONAL) {
            accumulator = step;
            accumulatorAttribute = ctx.attribute();
            unknown = unknown == null ? u : unknown.merge(u);
          } else {
            accumulator = step;
            accumulatorAttribute = ctx.attribute();
          }
        } catch (CelException e) {
          if (e.code() == CelException.Code.RESOURCE_EXHAUSTED) throw e;
          accumulator = e;
          accumulatorAttribute = null;
        }
      } finally {
        for (int i = bindings.length - 1; i >= 0; i--) bindings[i].clear(frame, ctx);
      }
    }
    if (unknown != null && !shortCircuited) return unknown;
    ctx.attribute(accumulatorAttribute);
    try {
      bindings[0].execute(frame, ctx, accumulator);
      return children[4].execute(frame, ctx);
    } finally {
      bindings[0].clear(frame, ctx);
    }
  }
}
