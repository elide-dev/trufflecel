package dev.trufflecel;

import java.util.Set;
import java.util.TreeSet;

/** Explicit unknown attributes. Unknowns propagate without turning into evaluation errors. */
public record Unknown(Set<String> attributes) {
  // Embedder-facing validation: a host-supplied empty attribute set produces an incomplete
  // PartialResult whose unknownAttributes() is empty, dead-ending the resolve-and-retry loop.
  // Engine-internal sites (Unknown.of, merge) always produce non-empty sets.
  @SuppressWarnings("TruffleStackfulException")
  public Unknown {
    attributes = Set.copyOf(attributes);
    if (attributes.isEmpty())
      throw new IllegalArgumentException("unknown requires at least one attribute");
  }

  public static Unknown of(String attribute) {
    return new Unknown(Set.of(attribute));
  }

  @com.oracle.truffle.api.CompilerDirectives.TruffleBoundary
  Unknown merge(Unknown other) {
    var merged = new TreeSet<>(attributes);
    merged.addAll(other.attributes);
    return new Unknown(merged);
  }
}
