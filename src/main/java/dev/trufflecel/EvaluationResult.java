package dev.trufflecel;

import org.jspecify.annotations.Nullable;

/** A value or CEL failure plus the successfully charged operation cost, including failed calls. */
public final class EvaluationResult {
  private final @Nullable Object value;
  private final @Nullable CelException error;
  private final long actualCost;

  EvaluationResult(@Nullable Object value, @Nullable CelException error, long actualCost) {
    this.value = value;
    this.error = error;
    this.actualCost = actualCost;
  }

  /** Return the owned result (null for CEL null), or raise the original located CEL failure. */
  public @Nullable Object value() {
    if (error != null) throw error;
    return value;
  }

  /** Null on success. */
  public @Nullable CelException error() {
    return error;
  }

  public long actualCost() {
    return actualCost;
  }
}
