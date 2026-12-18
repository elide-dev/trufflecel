/* Copyright (c) 2026 Elide Technologies, Inc. and TruffleCEL contributors
 * SPDX-License-Identifier: Apache-2.0 OR MIT */
package dev.trufflecel.tools.debug;

import static org.junit.Assert.*;

import com.oracle.truffle.api.debug.Breakpoint;
import com.oracle.truffle.api.debug.Debugger;
import com.oracle.truffle.tools.dap.replay.ReplayController;
import java.util.ArrayList;
import java.util.List;
import org.graalvm.polyglot.Engine;
import org.graalvm.polyglot.Source;
import org.junit.Test;

@org.jspecify.annotations.NullMarked
public final class CelReplayTest {
  @Test
  public void seekAcrossIterations() throws Exception {
    var source = Source.newBuilder("cel", "[1,2,3].map(x,\n x + 1).size()", "loop.cel").build();
    var values = new ArrayList<String>();
    try (var engine = Engine.create()) {
      var replay = new CelReplay(engine);
      assertNotNull(engine.getInstruments().get("dap").lookup(ReplayController.Launcher.class));
      try (var session =
          Debugger.find(engine)
              .startSession(event -> {
                if (!replay.shouldStop(event)) return;
                values.add(
                    event.getTopStackFrame().getScope().getDeclaredValue("x").toDisplayString());
                if (values.size() == 2) {
                  assertTrue(replay.prepareSeek(ReplayController.Command.STEP_BACK, 1, event));
                }
                if (values.size() == 5) {
                  assertTrue(
                      replay.prepareSeek(ReplayController.Command.REVERSE_CONTINUE, 1, event));
                }
              })) {
        session.install(Breakpoint.newBuilder(source.getURI()).lineIs(2).build());
        replay.run(source);
      }
    }
    assertEquals(List.of("1", "2", "1", "2", "3", "2", "3"), values);
  }
}
