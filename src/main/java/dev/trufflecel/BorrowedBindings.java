package dev.trufflecel;

import java.util.*;
import org.jspecify.annotations.Nullable;

/**
 * Evaluation-local lazy normalization. The caller keeps the source stable until evaluation ends.
 */
final class BorrowedBindings {
  /** Caches an absent binding; a dedicated type keeps the sentinel comparison identity-only. */
  private enum Absent {
    MISSING
  }

  private static final Absent MISSING = Absent.MISSING;
  private final Map<String, ?> source;
  private final Map<String, Integer> layout;
  private @Nullable Object @Nullable [] normalized;

  BorrowedBindings(Map<String, ?> source, Map<String, Integer> layout) {
    this.source = source;
    this.layout = layout;
  }

  @Nullable Object get(@Nullable String name) {
    Integer slot = name == null ? null : layout.get(name);
    if (slot != null && normalized != null) {
      Object value = normalized[slot];
      if (value != null) return value == MISSING ? null : value;
    }
    Object raw = source.get(name);
    Object value = raw != null || source.containsKey(name) ? Values.in(raw) : MISSING;
    // Already canonical values need no conversion cache under the stable-input contract. Values.in
    // returns its argument when no conversion happens, so identity is the precise test here.
    @SuppressWarnings("ReferenceEquality")
    boolean canonical = value == raw;
    if (canonical) return value;
    if (slot != null) {
      if (normalized == null) normalized = new Object[layout.size()];
      normalized[slot] = value;
    }
    return value == MISSING ? null : value;
  }

  Map<String, @Nullable Object> visible() {
    var values = new LinkedHashMap<String, @Nullable Object>();
    for (String name : source.keySet()) values.put(name, get(name));
    return values;
  }
}
