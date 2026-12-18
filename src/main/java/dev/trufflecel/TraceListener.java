package dev.trufflecel;

/**
 * Receives one completion event per executed expression, in evaluation order. Exceptions thrown by
 * the listener abort evaluation and propagate to the caller, including {@link CelException}.
 */
@FunctionalInterface
public interface TraceListener {
  void onEvent(TraceEvent event);
}
