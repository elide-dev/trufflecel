package dev.trufflecel;

import java.util.*;

/** A qualified unknown-attribute pattern; a wildcard matches exactly one field or index. */
public record AttributePattern(String variable, List<Object> qualifiers) {
  public enum Wildcard {
    ANY
  }

  // Embedder-facing validation of unknown patterns, which are built only by host callers.
  @SuppressWarnings("TruffleStackfulException")
  public AttributePattern {
    if (Objects.requireNonNull(variable).isEmpty())
      throw new IllegalArgumentException("empty variable");
    var normalized = new ArrayList<Object>();
    for (Object qualifier : qualifiers)
      normalized.add(qualifier == Wildcard.ANY ? qualifier : Attribute.normalize(qualifier));
    qualifiers = List.copyOf(normalized);
  }

  public static AttributePattern of(String variable) {
    return new AttributePattern(variable, List.of());
  }

  public AttributePattern qualify(Object qualifier) {
    var path = new ArrayList<>(qualifiers);
    path.add(qualifier);
    return new AttributePattern(variable, path);
  }

  public AttributePattern wildcard() {
    return qualify(Wildcard.ANY);
  }

  /** True when the pattern names this attribute or one of its ancestors. */
  public boolean matches(Attribute attribute) {
    return qualifiers.size() <= attribute.qualifiers().size() && intersects(attribute);
  }

  /** True when this attribute or a descendant may be unknown. */
  public boolean intersects(Attribute attribute) {
    if (!variable.equals(attribute.variable())) return false;
    return qualifiersOverlap(attribute);
  }

  /**
   * Container-resolved candidate names by which an attribute's root variable may be addressed,
   * mirroring {@code EvalContext}'s container walk for value lookup: each container-prefixed form
   * (longest container prefix first), then the bare name. Partial-evaluation pattern matching tries
   * every candidate, so a pattern spelled in either the bare or the container-qualified form
   * matches the same read of a parse-only program in a container.
   */
  static List<String> candidateNames(String variable, String container) {
    var names = new ArrayList<String>();
    String prefix = container;
    while (!prefix.isEmpty()) {
      names.add(prefix + "." + variable);
      int dot = prefix.lastIndexOf('.');
      prefix = dot < 0 ? "" : prefix.substring(0, dot);
    }
    names.add(variable);
    return names;
  }

  /** Candidate-aware variant of {@link #matches}; the pattern variable may be any candidate. */
  boolean matches(Attribute attribute, List<String> candidateVariables) {
    return qualifiers.size() <= attribute.qualifiers().size()
        && intersects(attribute, candidateVariables);
  }

  /** Candidate-aware variant of {@link #intersects}; the pattern variable may be any candidate. */
  boolean intersects(Attribute attribute, List<String> candidateVariables) {
    if (!candidateVariables.contains(variable)) return false;
    return qualifiersOverlap(attribute);
  }

  private boolean qualifiersOverlap(Attribute attribute) {
    for (int i = 0; i < Math.min(qualifiers.size(), attribute.qualifiers().size()); i++) {
      Object qualifier = qualifiers.get(i);
      if (qualifier != Wildcard.ANY && !Attribute.same(qualifier, attribute.qualifiers().get(i)))
        return false;
    }
    return true;
  }
}
