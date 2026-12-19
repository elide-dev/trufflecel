package dev.trufflecel;

import static java.util.Objects.requireNonNull;
import static org.junit.Assert.*;
import com.oracle.truffle.api.frame.VirtualFrame;
import com.oracle.truffle.api.instrumentation.*;
import com.oracle.truffle.api.source.Source;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.graalvm.polyglot.Context;
import org.junit.Test;

/**
 * Regression test for the instrument-on/instrument-off evaluation divergence where a canonical
 * comprehension whose loop step is a {@code Kind.CONDITIONAL} node loses the per-iteration {@link
 * Unknown} merge whenever a Truffle instrument splices {@code ExprNodeWrapper} instances into the
 * parent's {@code @Children} array.
 *
 * <p>{@code ExprNode.createWrapper} previously propagated only {@code optionalEntry} to the
 * wrapper; the wrapper inherited {@code kind = Kind.CONSTANT} (plus {@code name = ""}, {@code value
 * = null}) from the no-arg {@code ExprNode()} constructor. {@code
 * ComprehensionNode.executeComprehension} reads {@code children[3].kind == Kind.CONDITIONAL}
 * directly through the (possibly wrapped) array, so under any attached instrument the carve-out
 * never fired, the {@link Unknown} yielded by a conditional step was not merged into the
 * cross-iteration carry, and a later iteration that returned a concrete value overwrote the
 * accumulator. The comprehension then returned a definite, complete-looking result ({@code [3]})
 * instead of the merged {@link Unknown}, silently diverging from the uninstrumented result.
 *
 * <p>The fix propagates {@code kind}, {@code name} and {@code value} onto the wrapper in {@code
 * createWrapper}, mirroring the existing {@code optionalEntry} copy so direct field reads through a
 * wrapped child see the delegate's construction-time metadata rather than the {@code
 * Kind.CONSTANT}/empty defaults.
 */
// jspecify is not yet a dependency of the top-level test suite (the dev.trufflecel package is not
// @NullMarked package-by-package; see docs/TRUFFLECHECK_BASELINE.md).
@SuppressWarnings("RequireExplicitNullMarking")
public class InstrumentedConditionalStepUnknownReproTest {

  /** Rows where row 2's {@code secret} is an unresolved {@link Unknown} value (plain binding). */
  private static final Map<String, Object> ROWS_WITH_UNKNOWN =
      Map.of(
          "rows",
          List.of(
              Map.of("flag", true, "secret", 1L),
              Map.of("flag", true, "secret", Unknown.of("rows[1].secret")),
              Map.of("flag", true, "secret", 3L)));

  /** The same rows fully resolved: the comprehension returns the last row's singleton list. */
  private static final Map<String, Object> CONCRETE_ROWS =
      Map.of(
          "rows",
          List.of(
              Map.of("flag", true, "secret", 1L),
              Map.of("flag", true, "secret", 2L),
              Map.of("flag", true, "secret", 3L)));

  private static Ast.Node flag(String iter) {
    return Ast.Node.select(Ast.Node.identifier(iter), "flag", false);
  }

  private static Ast.Node secret(String iter) {
    return Ast.Node.select(Ast.Node.identifier(iter), "secret", false);
  }

  /**
   * Builds {@code collectFlagged(rows)} → {@code acc = []; for r in rows: if r.flag: acc = r.flag ?
   * [r.secret] : acc; return acc}. The loop step is a bare ternary whose true branch {@code
   * [r.secret]} does NOT depend on {@code acc}, so a later iteration that yields a concrete value
   * overwrites an {@link Unknown} accumulator; only the per-iteration {@code children[3].kind ==
   * Kind.CONDITIONAL} carve-out preserves the {@link Unknown} in the cross-iteration carry returned
   * at the final gate.
   */
  private static Environment flagEnv() {
    Macro loop =
        Macro.global(
            "collectFlagged",
            1,
            (ctx, target, args) -> {
              String acc = ctx.freshName();
              String iter = ctx.freshName();
              Ast.Node step =
                  Ast.Node.conditional(
                      flag(iter), Ast.Node.list(secret(iter)), Ast.Node.identifier(acc));
              return Ast.Node.comprehension(
                  acc,
                  iter,
                  "",
                  args.get(0),
                  Ast.Node.list(),
                  flag(iter),
                  step,
                  Ast.Node.identifier(acc));
            });
    return Cel.newBuilder().variable("rows", CelType.DYN).macro(loop).build();
  }

  /** A counting instrument that attaches an execution listener to every "cel" expression. */
  @TruffleInstrument.Registration(
      id = "cel-cond-step-repro",
      name = "CEL conditional step repro",
      services = EventCounter.class)
  public static final class CountingInstrument extends TruffleInstrument {
    @Override
    protected void onCreate(Env env) {
      var counter = new EventCounter();
      env.registerService(counter);
      env.getInstrumenter()
          .attachExecutionEventListener(
              SourceSectionFilter.newBuilder()
                  .tagIs(StandardTags.ExpressionTag.class)
                  .sourceIs(source -> "cel".equals(source.getLanguage()))
                  .build(),
              new ExecutionEventListener() {
                @Override
                public void onEnter(EventContext context, VirtualFrame frame) {
                  counter.entered.incrementAndGet();
                }

                @Override
                public void onReturnValue(
                    EventContext context, VirtualFrame frame, Object result) {}

                @Override
                public void onReturnExceptional(
                    EventContext context, VirtualFrame frame, Throwable failure) {}
              });
    }
  }

  static final class EventCounter {
    final AtomicInteger entered = new AtomicInteger();
  }

  /**
   * Control: with no {@link Source} attached (and therefore no {@link Context} or instrument), the
   * comprehension's {@code children[3]} is the real {@code Kind.CONDITIONAL} node, the carve-out
   * fires and the {@link Unknown} yielded by iteration 2's conditional step is merged into the
   * cross-iteration carry and returned. This path was correct before the fix and must not regress.
   */
  @Test
  public void uninstrumentedConditionalStepKeepsUnknownCarry() {
    Program program = flagEnv().compile("collectFlagged(rows)");
    assertEquals(Unknown.of("rows[1].secret"), program.evaluate(ROWS_WITH_UNKNOWN));
    assertEquals(List.of(3L), program.evaluate(CONCRETE_ROWS));
  }

  /**
   * The divergence: the same program compiled from a {@link Source} inside a {@link Context} with
   * an attached execution listener splices {@code ExprNodeWrapper} instances into the
   * comprehension's {@code @Children} array, so {@code children[3].kind} reads the wrapper's field.
   * Before the fix that field defaulted to {@code Kind.CONSTANT}, the merge never fired and {@code
   * [3]} was returned; after the fix the wrapper carries {@code Kind.CONDITIONAL} and the merged
   * {@link Unknown} is returned, matching the uninstrumented control.
   */
  @Test
  public void instrumentedConditionalStepKeepsUnknownCarry() {
    try (Context context = Context.newBuilder("cel").build()) {
      EventCounter counter =
          requireNonNull(context.getEngine().getInstruments().get("cel-cond-step-repro"))
              .lookup(EventCounter.class);
      context.initialize("cel");
      context.enter();
      try {
        var source = Source.newBuilder("cel", "collectFlagged(rows)", "repro.cel").build();
        Program program = flagEnv().compile(source);
        Object result = program.evaluate(ROWS_WITH_UNKNOWN);
        // The listener must actually fire; otherwise no wrappers were spliced into the @Children
        // array and the instrumented path (the one exhibiting the bug) is not being exercised.
        assertTrue("execution listener must fire (wrappers spliced)", counter.entered.get() > 0);
        assertEquals(Unknown.of("rows[1].secret"), result);
        // Sanity: fully-resolved rows still return the last row's singleton under instrumentation.
        assertEquals(List.of(3L), program.evaluate(CONCRETE_ROWS));
      } finally {
        context.leave();
      }
    }
  }

  /**
   * The instrumented and uninstrumented forms must agree for both unresolved and fully-resolved
   * inputs; before the fix they diverged only for the unresolved case (the bug silently returned a
   * concrete-looking {@code [3]} under instrumentation).
   *
   * <p>The uninstrumented program is compiled without a {@link Source} and belongs to no polyglot
   * sharing layer, so it is evaluated before the {@link Context} is entered (reusing its call
   * target inside an active context would otherwise trip Truffle's AST-sharing guard).
   */
  @Test
  public void instrumentedAndUninstrumentedFormsAgree() {
    Program uninstrumented = flagEnv().compile("collectFlagged(rows)");
    Object uninstrumentedUnknown = uninstrumented.evaluate(ROWS_WITH_UNKNOWN);
    Object uninstrumentedConcrete = uninstrumented.evaluate(CONCRETE_ROWS);
    try (Context context = Context.newBuilder("cel").build()) {
      requireNonNull(context.getEngine().getInstruments().get("cel-cond-step-repro"))
          .lookup(EventCounter.class);
      context.initialize("cel");
      context.enter();
      try {
        var source = Source.newBuilder("cel", "collectFlagged(rows)", "repro.cel").build();
        Program instrumented = flagEnv().compile(source);
        assertEquals(uninstrumentedUnknown, instrumented.evaluate(ROWS_WITH_UNKNOWN));
        assertEquals(uninstrumentedConcrete, instrumented.evaluate(CONCRETE_ROWS));
      } finally {
        context.leave();
      }
    }
  }
}
