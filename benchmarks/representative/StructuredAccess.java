package dev.trufflecel;

import static java.util.Objects.requireNonNull;

import dev.trufflecel.bench.proto.PolicySchema.Request;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.jspecify.annotations.Nullable;
import org.openjdk.jmh.annotations.*;

/**
 * Diagnostic size/selectivity matrix plus the cost paid before evaluation; not ingestion timing.
 */
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(
    value = 3,
    jvmArgsAppend = {"--enable-native-access=ALL-UNNAMED"})
@State(Scope.Thread)
public class StructuredAccess {
  @Param({"truffle-interpreter", "truffle-jit"})
  // JMH injects this parameter before trial setup.
  @SuppressWarnings("NullAway.Init")
  public String engine;

  @Param({"0", "1", "16", "128", "1024"})
  public int length;

  @Param({"0", "50", "100"})
  public int selectedPercent;

  // JMH invokes setup before the first benchmark iteration.
  @SuppressWarnings("NullAway.Init")
  private Engines engines;

  // JMH invokes setup before the first benchmark iteration.
  @SuppressWarnings("NullAway.Init")
  private String source;

  // JMH invokes setup before the first benchmark iteration.
  @SuppressWarnings("NullAway.Init")
  private PreparedProgram template;

  // JMH invokes setup before the first benchmark iteration.
  @SuppressWarnings("NullAway.Init")
  private Activation input;

  @Setup(Level.Trial)
  public void setup() throws Exception {
    engines = new Engines(engine);
    int cutoff = length - length * selectedPercent / 100;
    source = "request.amounts.filter(v, v >= " + cutoff + ").map(v, v * 2)";
    var request = Request.newBuilder();
    var expected = new ArrayList<Long>();
    for (long i = 0; i < length; i++) {
      request.addAmounts(i);
      if (i >= cutoff) expected.add(i * 2);
    }
    input = Activation.snapshot(Map.of("request", Workloads.Native.ADAPTER.input(request.build())));
    template = requireNonNull(engines.environment).prepare(source);
    engines.truffle = template.instantiate();
    if (!expected.equals(requireNonNull(engines.truffle).evaluate(input)))
      throw new AssertionError(source);
    engines.peak(i -> requireNonNull(engines.truffle).evaluate(input));
  }

  @Benchmark
  public @Nullable Object evaluate() {
    return requireNonNull(engines.truffle).evaluate(input);
  }

  @Benchmark
  public Object prepare() {
    return requireNonNull(engines.environment).prepare(source);
  }

  @Benchmark
  public Object instantiate() {
    return template.instantiate();
  }

  @TearDown(Level.Trial)
  public void teardown() {
    engines.verifyTier(true);
    engines.close();
  }
}
