/* Copyright (c) 2026 Elide Technologies, Inc. and TruffleCEL contributors
 * SPDX-License-Identifier: Apache-2.0 OR MIT */
package dev.trufflecel.tools.debug;

import com.oracle.svm.truffle.checkpoint.GuestCheckpoint;
import dev.trufflecel.Cel;
import dev.trufflecel.CelType;
import java.nio.file.Path;
import java.util.List;
import org.graalvm.polyglot.Context;

/** Native smoke fixture. Restore the same suspended CEL call in independent processes. */
@org.jspecify.annotations.NullMarked
public final class CelCheckpoint {
  private static final String ID = "cel-pause-v1";
  private static final int LIMIT = 64 * 1024 * 1024;

  private static GuestCheckpoint create() {
    return GuestCheckpoint.create(
        "cel",
        engine -> {},
        Context.Builder::build,
        (context, pause) -> {
          var env =
              Cel.newBuilder()
                  .function(
                      "pause",
                      List.of(CelType.INT),
                      CelType.INT,
                      args -> pause.applyAsLong((Long) args.get(0)))
                  .build();
          return (Long)
              java.util.Objects.requireNonNull(env.compile("17 + pause(40 + 2)").evaluate());
        });
  }

  public static void main(String[] args) throws Exception {
    var file = Path.of(args[0]);
    boolean restoring = args.length == 2;
    try (var task = restoring ? GuestCheckpoint.restore(file, ID, LIMIT) : create()) {
      if (!restoring) {
        if (task.resume(0) != 42 || task.isDone()) throw new AssertionError("Missed pause");
        task.save(file, ID, LIMIT);
      }
      long input = restoring ? Long.parseLong(args[1]) : 99;
      // Re-entering from the start would suspend again instead of completing the pending sum.
      if (task.position() != 1
          || task.marker() != 42
          || task.resume(input) != 17 + input
          || !task.isDone()) {
        throw new AssertionError("Lost suspended CEL state");
      }
    }
  }
}
