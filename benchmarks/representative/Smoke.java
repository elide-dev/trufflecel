package dev.trufflecel;

import static java.util.Objects.requireNonNull;

public final class Smoke {
  public static void main(String[] args) throws Exception {
    for (String engine :
        new String[] {
          "truffle-interpreter",
          "truffle-jit",
          "cel-java",
          "cel-java-optimized",
          "cel-java-pratt-optimized"
        }) {
      try (var e = new Engines(engine)) {
        for (String workload : Workloads.NAMES) {
          var evaluate = e.evaluation(workload, e.prepare(Workloads.source(workload)));
          for (int i = 0; i < 4; i++) {
            Object actual = evaluate.run(i);
            if (!Workloads.expected(workload, i).equals(actual))
              throw new AssertionError(engine + "/" + workload + "/" + i + ": " + actual);
          }
          e.peak(evaluate);
          e.verifyTier(true);
          if (e.ours) {
            var snapshots = new Activation[4];
            for (int i = 0; i < 4; i++)
              snapshots[i] = Activation.snapshot(Workloads.input(workload, true, i));
            e.peak(i -> requireNonNull(e.truffle).evaluate(snapshots[i & 3]));
            for (int i = 0; i < 4; i++)
              if (!Workloads.expected(workload, i)
                  .equals(requireNonNull(e.truffle).evaluate(snapshots[i])))
                throw new AssertionError("prepared/" + engine + "/" + workload + "/" + i);
            e.verifyTier(true);
          }
        }
      }
    }
    System.out.println(
        "All 120 engine/workload/input combinations agree, including optimized ASTs.");
  }
}
