package dev.trufflecel;

import static java.util.Objects.requireNonNull;

import java.util.concurrent.TimeUnit;
import org.jspecify.annotations.Nullable;
import org.openjdk.jmh.annotations.*;

/** Compare unchanged map entry, explicit reuse, and one-shot preparation plus evaluation. */
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(
    value = 3,
    jvmArgsAppend = {"--enable-native-access=ALL-UNNAMED"})
@State(Scope.Thread)
public class ActivationEvaluation {
  @Param({"truffle-interpreter", "truffle-jit"})
  // JMH injects this parameter before trial setup.
  @SuppressWarnings("NullAway.Init")
  public String engine;

  @Param({
    "scalar",
    "scalar-wide",
    "proto-policy",
    "proto-repeated",
    "map-regex",
    "optimizer-policy"
  })
  // JMH injects this parameter before trial setup.
  @SuppressWarnings("NullAway.Init")
  public String workload;

  // JMH invokes setup before the first benchmark iteration.
  @SuppressWarnings("NullAway.Init")
  private Engines engines;

  // JMH invokes setup before the first benchmark iteration.
  @SuppressWarnings("NullAway.Init")
  private Program program;

  // JMH invokes setup before the first benchmark iteration.
  @SuppressWarnings("NullAway.Init")
  private Activation[] snapshots;

  private int cursor;

  @Setup(Level.Trial)
  public void setup() throws Exception {
    engines = new Engines(engine);
    engines.evaluation(workload, engines.prepare(Workloads.source(workload)));
    program = requireNonNull(engines.truffle);
    snapshots = new Activation[4];
    for (int i = 0; i < 4; i++) {
      snapshots[i] = Activation.snapshot(Workloads.input(workload, true, i));
      if (!Workloads.expected(workload, i).equals(program.evaluate(snapshots[i])))
        throw new AssertionError(workload + "/" + i);
      if (!Workloads.expected(workload, i)
          .equals(program.evaluate(Workloads.input(workload, true, i))))
        throw new AssertionError("map/" + workload + "/" + i);
    }
    // Both entry paths reach the same target and see all four activations before compilation.
    engines.peak(i ->
        i % 2 == 0
            ? program.evaluate(snapshots[(i / 2) & 3])
            : program.evaluate(Workloads.input(workload, true, (i / 2) & 3)));
  }

  @Benchmark
  public @Nullable Object evaluateMap() {
    return program.evaluate(Workloads.input(workload, true, cursor++));
  }

  @Benchmark
  public @Nullable Object evaluateSnapshot() {
    return program.evaluate(snapshots[cursor++ & 3]);
  }

  @Benchmark
  public @Nullable Object snapshotAndEvaluate() {
    return program.evaluate(Activation.snapshot(Workloads.input(workload, true, cursor++)));
  }

  @TearDown(Level.Trial)
  public void teardown() {
    engines.verifyTier(true);
    engines.close();
  }
}
