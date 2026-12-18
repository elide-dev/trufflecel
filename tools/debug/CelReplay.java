/* Copyright (c) 2026 Elide Technologies, Inc. and TruffleCEL contributors
 * SPDX-License-Identifier: Apache-2.0 OR MIT */
package dev.trufflecel.tools.debug;

import com.oracle.truffle.api.debug.SuspendedEvent;
import com.oracle.truffle.tools.dap.replay.ReplayController;
import com.oracle.truffle.tools.replay.ReplayExecution;
import java.io.File;
import org.graalvm.polyglot.Engine;
import org.graalvm.polyglot.Source;

/** Loopback debugger for closed, deterministic CEL expressions. */
@org.jspecify.annotations.NullMarked
public final class CelReplay implements ReplayController {
  private final ReplayExecution execution;

  CelReplay(Engine engine) {
    execution = new ReplayExecution(engine, 4096);
  }

  @Override
  public boolean prepareSeek(Command command, int threadId, SuspendedEvent event) {
    return switch (command) {
      case STEP_BACK -> execution.stepBack(event);
      case REVERSE_CONTINUE -> execution.reverseContinue(event);
    };
  }

  @Override
  public boolean shouldStop(SuspendedEvent event) {
    return execution.shouldStop(event);
  }

  void run(Source source) {
    execution.run(source);
  }

  static Launcher launcher(Engine engine) {
    var dap = engine.getInstruments().get("dap");
    if (dap == null) throw new IllegalStateException("Missing GraalVM DAP instrument");
    return dap.lookup(Launcher.class);
  }

  public static void main(String[] args) throws Exception {
    if (args.length != 1) throw new IllegalArgumentException("Expected a CEL file");
    var source = Source.newBuilder("cel", new File(args[0]).getCanonicalFile()).build();
    try (var engine = Engine.create()) {
      var replay = new CelReplay(engine);
      var launcher = launcher(engine);
      launcher.start("127.0.0.1:4711", replay);
      replay.run(source);
    }
  }
}
