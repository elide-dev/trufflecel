package dev.trufflecel;

import java.util.NoSuchElementException;
import org.jspecify.annotations.NullMarked;

/**
 * Stackless forms of the JDK exceptions that guest-reachable helpers throw for invalid input.
 *
 * <p>Function bindings, conversions, codecs and network values report bad arguments with these JDK
 * types, and a {@code @TruffleBoundary} caller translates them into CEL errors by type and message
 * ({@code Functions.applyHost}, {@code ExtensionFunctions.apply}, {@code FunctionOverloads.invoke},
 * {@code ProtobufType.construct}); some callers test for them as control flow ({@code isIP}). These
 * subclasses keep the supertype and message those handlers depend on, but skip the stack walk:
 * invalid input is an ordinary guest outcome, and {@code Throwable.fillInStackTrace} is on Native
 * Image's runtime-compilation blocklist.
 */
@NullMarked
final class Stackless {
  private Stackless() {}

  static IllegalArgumentException illegalArgument(String message) {
    return new IllegalArgument(message);
  }

  static IllegalArgumentException illegalArgument(String message, Throwable cause) {
    return new IllegalArgument(message, cause);
  }

  /** Like {@code new IllegalArgumentException(cause)}: the message is the cause's description. */
  static IllegalArgumentException illegalArgument(Throwable cause) {
    return new IllegalArgument(cause.toString(), cause);
  }

  /** Like {@code new ArithmeticException()}: an unspecified range failure, reported as overflow. */
  static ArithmeticException arithmetic() {
    return new Arithmetic();
  }

  static NoSuchElementException noSuchElement() {
    return new NoSuchElement();
  }

  private static final class IllegalArgument extends IllegalArgumentException {
    IllegalArgument(String message) {
      super(message);
    }

    IllegalArgument(String message, Throwable cause) {
      super(message, cause);
    }

    @Override
    public Throwable fillInStackTrace() {
      return this;
    }
  }

  private static final class Arithmetic extends ArithmeticException {
    @Override
    public Throwable fillInStackTrace() {
      return this;
    }
  }

  private static final class NoSuchElement extends NoSuchElementException {
    @Override
    public Throwable fillInStackTrace() {
      return this;
    }
  }
}
