package dev.trufflecel;

import static java.util.Objects.requireNonNull;

import dev.cel.common.CelAbstractSyntaxTree;
import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.*;

/** Upstream stage diagnosis; do not label these individual stages as a cross-engine speedup. */
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(3)
@State(Scope.Thread)
public class FrontendStages {
  @Param({"cel-java-optimized", "cel-java-pratt-optimized"})
  // JMH injects this parameter before trial setup.
  @SuppressWarnings("NullAway.Init")
  public String engine;

  @Param({"true", "x * 2 + 1"})
  // JMH injects this parameter before trial setup.
  @SuppressWarnings("NullAway.Init")
  public String source;

  // JMH invokes setup before the first benchmark iteration.
  @SuppressWarnings("NullAway.Init")
  private Engines engines;

  // JMH invokes setup before the first benchmark iteration.
  @SuppressWarnings("NullAway.Init")
  private CelAbstractSyntaxTree parsed, checked, optimized;

  @Setup
  public void setup() throws Exception {
    engines = new Engines(engine);
    parsed = requireNonNull(engines.compiler).parse(source).getAst();
    checked = requireNonNull(engines.compiler).check(parsed).getAst();
    optimized = requireNonNull(engines.optimizer).optimize(checked);
  }

  @Benchmark
  public Object parse() throws Exception {
    return requireNonNull(engines.compiler).parse(source).getAst();
  }

  @Benchmark
  public Object check() throws Exception {
    return requireNonNull(engines.compiler).check(parsed).getAst();
  }

  @Benchmark
  public Object optimize() throws Exception {
    return requireNonNull(engines.optimizer).optimize(checked);
  }

  @Benchmark
  public Object plan() throws Exception {
    return requireNonNull(engines.runtime).createProgram(optimized);
  }

  @TearDown
  public void close() {
    engines.close();
  }
}
