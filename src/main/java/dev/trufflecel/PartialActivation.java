package dev.trufflecel;

import java.util.*;

/** Owned bindings plus unknown patterns and immutable, incrementally supplied attribute values. */
public final class PartialActivation {
  final Activation activation;
  final List<AttributePattern> patterns;
  final Map<Attribute, Object> resolutions;

  private PartialActivation(
      Activation activation, List<AttributePattern> patterns, Map<Attribute, Object> resolutions) {
    this.activation = activation;
    this.patterns = patterns;
    this.resolutions = resolutions;
  }

  public static PartialActivation of(Map<String, ?> bindings, AttributePattern... unknowns) {
    return new PartialActivation(Activation.snapshot(bindings), List.of(unknowns), Map.of());
  }

  public List<AttributePattern> unknownPatterns() {
    return patterns;
  }

  private static void requireKnown(Object value) {
    if (value instanceof Unknown || value instanceof CelException)
      throw Stackless.illegalArgument("resolution must contain only known values");
    if (value instanceof List<?> list) for (Object element : list) requireKnown(element);
    else if (value instanceof Map<?, ?> map)
      for (var entry : map.entrySet()) {
        requireKnown(entry.getKey());
        requireKnown(entry.getValue());
      }
    else if (value instanceof OptionalValue optional && optional.present())
      requireKnown(optional.value());
  }

  /**
   * Whether either value can stand in for the other without an observable difference, so keeping
   * the first of two equivalent-key resolutions cannot depend on caller order. Stricter than {@link
   * Values#equal}: numeric types and signed zeros must match (type() and overload dispatch see
   * them), and map entries must match in iteration order (comprehensions observe it).
   */
  private static boolean interchangeable(Object a, Object b) {
    if (a instanceof Map<?, ?> x && b instanceof Map<?, ?> y)
      return interchangeable(entries(x), entries(y));
    if (a instanceof OptionalValue x && b instanceof OptionalValue y)
      return interchangeable(contents(x), contents(y));
    if (a instanceof List<?> x && b instanceof List<?> y) {
      if (x.size() != y.size()) return false;
      for (int i = 0; i < x.size(); i++) if (!interchangeable(x.get(i), y.get(i))) return false;
      return true;
    }
    // Leaf equals is type-sensitive: Long and UInt never match, Double distinguishes -0.0 and 0.0.
    return a.equals(b);
  }

  private static List<Object> entries(Map<?, ?> map) {
    var flat = new ArrayList<Object>(map.size() * 2);
    for (var entry : map.entrySet()) {
      flat.add(entry.getKey());
      flat.add(entry.getValue());
    }
    return flat;
  }

  private static List<Object> contents(OptionalValue optional) {
    return optional.present() ? List.of(optional.value()) : List.of();
  }

  /** Return a new snapshot; this activation remains unchanged and safe for concurrent reuse. */
  public PartialActivation resolve(Map<Attribute, ?> values) {
    return resolve(values, "");
  }

  /**
   * Rejects attributes outside the declared patterns, accepting any container-resolution candidate
   * name of an attribute's root variable (bare or container-qualified), mirroring pattern matching.
   * The container is supplied by the evaluating program so the resolve-and-retry loop accepts the
   * same candidate name forms that {@link PartialState} matches during partial evaluation.
   */
  PartialActivation resolve(Map<Attribute, ?> values, String container) {
    var resolved = new LinkedHashMap<>(resolutions);
    var supplied = new LinkedHashMap<Attribute, Object>();
    for (var entry : values.entrySet()) {
      Attribute attribute = Objects.requireNonNull(entry.getKey());
      boolean applicable = false;
      var candidateVariables = AttributePattern.candidateNames(attribute.variable(), container);
      for (AttributePattern pattern : patterns)
        applicable |= pattern.intersects(attribute, candidateVariables);
      if (!applicable)
        throw Stackless.illegalArgument("attribute is outside unknown patterns: " + attribute);
      Object value = Values.in(entry.getValue());
      requireKnown(value);
      // Attribute's record equality uses List.equals, which disagrees with same()/prefixOf() for a
      // non-negative Long and a UInt with equal bits: two such keys can coexist as distinct map
      // entries with one resolve() call. The size-based sort below cannot break that tie, and the
      // last one in caller iteration order would silently win. Collapse same()-equivalent supplies
      // to a single canonical entry; reject conflicting values so the outcome is caller-order
      // independent instead of silently dependent on insertion order.
      Map.Entry<Attribute, Object> duplicate = null;
      for (var suppliedEntry : supplied.entrySet()) {
        Attribute existing = suppliedEntry.getKey();
        if (attribute.prefixOf(existing) && existing.prefixOf(attribute)) {
          duplicate = suppliedEntry;
          break;
        }
      }
      if (duplicate != null) {
        if (!interchangeable(duplicate.getValue(), value))
          throw Stackless.illegalArgument(
              "conflicting resolutions for the same attribute: " + attribute);
        // Interchangeable value: keep the existing canonical key and discard the duplicate.
      } else supplied.put(attribute, value);
    }
    // A newly supplied parent replaces previous child resolutions. A child may refine a parent.
    // Drop only pre-existing resolutions covered by a supplied attribute, then insert the
    // supplied entries ancestors before descendants so the outcome is caller-order independent.
    for (Attribute attribute : supplied.keySet()) resolved.keySet().removeIf(attribute::prefixOf);
    supplied.entrySet().stream()
        .sorted(Comparator.comparingInt(e -> e.getKey().qualifiers().size()))
        .forEach(e -> resolved.put(e.getKey(), e.getValue()));
    return new PartialActivation(activation, patterns, Collections.unmodifiableMap(resolved));
  }
}
