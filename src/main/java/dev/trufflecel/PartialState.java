package dev.trufflecel;

import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import java.util.List;
import org.jspecify.annotations.Nullable;

/** Attribute metadata is per evaluation and never stored in program or caller values. */
final class PartialState {
  /**
   * Result of {@link #override} when no resolution or pattern applies. An enum constant, like
   * {@link CelNull#INSTANCE}, so identity comparison is its value equality.
   */
  enum NoOverride {
    NONE
  }

  static final NoOverride NONE = NoOverride.NONE;

  record Slot(Object value, Attribute attribute) {}

  /**
   * A failed attribute read carried through later SELECT/INDEX hops while its path may still reach
   * an unknown pattern. Only the final read decides: an overlapping path becomes an {@link Unknown}
   * (via {@link #consume}, or directly for presence tests), a disjoint one rethrows {@code error}.
   */
  record Missing(CelException error) {
    @TruffleBoundary
    static Missing attribute(Attribute path) {
      return new Missing(
          Values.error(CelException.Code.UNDECLARED, "no value for attribute: " + path));
    }
  }

  private final PartialActivation activation;
  private final String container;
  // Whether the most recent root read walked the container. Set by EvalContext.rootBinding; field
  // accesses retain the root read's value. Absolute (".x") and checker-resolved reads don't walk,
  // so their candidate list is the bare name alone, matching plain (non-container) evaluation.
  boolean walked;
  @Nullable Attribute attribute;

  PartialState(PartialActivation activation, String container) {
    this.activation = activation;
    this.container = container;
  }

  /**
   * Container-resolution candidate names of an attribute's root variable, mirroring {@link
   * EvalContext}'s container walk for value lookup — but only when the root read actually walked
   * the container. A parse-only bare name walks, so a pattern in either the bare or
   * container-qualified form matches the same read; an absolute (".x") or checker-resolved name
   * reads exactly the selected declaration, so only the bare name is a candidate.
   */
  private List<String> candidates(Attribute path) {
    return walked
        ? AttributePattern.candidateNames(path.variable(), container)
        : List.of(path.variable());
  }

  /**
   * Whether a stored resolution key covers a read path: the key's root variable is a
   * container-resolution candidate name of the read path's root variable (or the bare name when the
   * read did not walk the container) and the key's qualifiers prefix the path's qualifiers. Mirrors
   * {@link Attribute#prefixOf} but is candidate-aware on the binding side, matching the
   * container-candidate acceptance in {@link PartialActivation#resolve} and {@link #candidates}, so
   * a resolution supplied under any accepted spelling (bare or container-qualified) binds a
   * parse-only read whose root variable stays bare rather than silently no-op-ing the retry loop.
   */
  private static boolean covers(
      Attribute candidate, Attribute path, List<String> candidateVariables) {
    if (!candidateVariables.contains(candidate.variable())
        || candidate.qualifiers().size() > path.qualifiers().size()) return false;
    for (int i = 0; i < candidate.qualifiers().size(); i++)
      if (!Attribute.same(candidate.qualifiers().get(i), path.qualifiers().get(i))) return false;
    return true;
  }

  @TruffleBoundary
  Object override(@Nullable Attribute path, boolean presence) {
    attribute = path;
    if (path == null) return NONE;
    // Computed once: the candidate names a resolution key's root variable may be spelled under
    // for the read path, mirroring the acceptance side so accepted supplies (bare or
    // container-qualified) bind a parse-only read whose root variable stays bare.
    List<String> candidateVariables = candidates(path);
    Attribute parent = null;
    // Resolution insertion order places ancestors before any retained child refinements.
    for (Attribute candidate : activation.resolutions.keySet())
      if (covers(candidate, path, candidateVariables)) parent = candidate;
    // A resolved ancestor has already supplied the receiver to its selector. Let the normal
    // selector read it once, preserving optional access, presence and adapter callback semantics.
    if (parent != null)
      return parent.qualifiers().size() == path.qualifiers().size()
          ? presence ? true : Values.present(activation.resolutions, parent)
          : NONE;
    Unknown unknown = null;
    for (AttributePattern pattern : activation.patterns)
      if (pattern.matches(path, candidateVariables)) {
        var root =
            new Attribute(
                path.variable(), path.qualifiers().subList(0, pattern.qualifiers().size()));
        Unknown next = Unknown.of(root.toString());
        unknown = unknown == null ? next : unknown.merge(next);
      }
    return unknown == null ? NONE : unknown;
  }

  /**
   * Carries a failed read at {@code path} (a missing root, map key, list index or message field)
   * when a deeper unknown pattern overlaps it, so deep patterns with missing ancestors surface an
   * {@link Unknown} for resolve-and-retry instead of a hard error. The carry is not yet an Unknown:
   * later hops re-test their complete path and rethrow {@code error} once it leaves every pattern,
   * so a missing ancestor never masks a disjoint sibling. A presence test is itself the final read
   * and yields the Unknown directly. Without overlap, or when a resolution supplies (or has
   * supplied) an ancestor of the path, the original failure is thrown.
   */
  @TruffleBoundary(transferToInterpreterOnException = false)
  Object missing(@Nullable Attribute path, CelException error, boolean presence) {
    if (path != null && !resolved(path)) {
      List<String> candidateVariables = candidates(path);
      for (AttributePattern pattern : activation.patterns)
        if (pattern.intersects(path, candidateVariables))
          return presence ? Unknown.of(path.toString()) : new Missing(error);
    }
    throw error;
  }

  private boolean resolved(Attribute path) {
    List<String> candidateVariables = candidates(path);
    for (Attribute candidate : activation.resolutions.keySet())
      if (covers(candidate, path, candidateVariables)) return true;
    return false;
  }

  /**
   * A failed presence test on a present container is authoritative only when the queried path has
   * already been resolved or no declared unknown pattern overlaps it. When the path is unresolved
   * and a pattern intersects it, a later {@link PartialActivation#resolve} could supply the key, so
   * the presence test is not yet definitive and yields an {@link Unknown}; otherwise this returns
   * {@code null} so the caller keeps the definitive boolean (plain evaluation, resolved ancestors
   * and disjoint paths alike). This mirrors {@link #missing} for the presence fast path, but never
   * throws: a resolved or disjoint failed presence keeps its {@code false}.
   */
  @TruffleBoundary
  @Nullable Object unknownPresence(@Nullable Attribute path) {
    if (path == null || resolved(path)) return null;
    for (AttributePattern pattern : activation.patterns)
      if (pattern.intersects(path)) return Unknown.of(path.toString());
    return null;
  }

  @TruffleBoundary
  Object consume(Object value) {
    Attribute path = attribute;
    if (path == null || value instanceof Unknown || resolved(path)) return value;
    List<String> candidateVariables = candidates(path);
    for (AttributePattern pattern : activation.patterns)
      if (pattern.intersects(path, candidateVariables)) return Unknown.of(path.toString());
    return value;
  }

  @TruffleBoundary
  boolean containsUnknown(Attribute path) {
    List<String> candidateVariables = candidates(path);
    for (AttributePattern pattern : activation.patterns)
      if (pattern.intersects(path, candidateVariables)) return true;
    return false;
  }
}
