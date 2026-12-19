package dev.trufflecel;

import static java.util.Objects.requireNonNull;
import static org.junit.Assert.*;
import org.junit.Test;

/**
 * Regression coverage for {@code ExtensionFunctions.text()} map ordering: entries must be sorted by
 * the formatted key only (mirroring cel-go {@code ext/formatting_v2.go}'s {@code
 * sort.SliceStable(... ents[x].key < ents[y].key)}), never by the full {@code "key: value"} string.
 */
// jspecify is not yet a dependency (dev.trufflecel is not @NullMarked package-by-package;
// see docs/TRUFFLECHECK_BASELINE.md), so this top-level test class is not @NullMarked.
@SuppressWarnings("RequireExplicitNullMarking")
public class FormatMapSortReproTest {

  /** Format a single map argument through the {@code %s} clause of the format extension. */
  private static String fmt(String expr) {
    return requireNonNull((String) Cel.compile(expr).evaluate());
  }

  /** The headline reproduction: {@code "a"} is a prefix of {@code "a0"}. */
  @Test
  public void prefixStringKeysSortedByKey() {
    assertEquals("{a: 1, a0: 2}", fmt("'%s'.format([{'a': 1, 'a0': 2}])"));
  }

  /** Numeric keys whose formatted form is a digit-prefix ({@code 1} vs {@code 10} vs {@code 2}). */
  @Test
  public void numericKeysWithDigitPrefixSortedByKey() {
    assertEquals("{1: a, 10: b, 2: c}", fmt("'%s'.format([{1: 'a', 10: 'b', 2: 'c'}])"));
  }

  /**
   * The value must never influence ordering: for prefix keys {@code a}/{@code a0}, swapping the
   * values does not change that {@code a} precedes {@code a0}. Guards against any key-then-value
   * (or full {@code "key: value"}) sort regression.
   */
  @Test
  public void valueDoesNotInfluenceOrder() {
    assertEquals("{a: 9, a0: 1}", fmt("'%s'.format([{'a': 9, 'a0': 1}])"));
    assertEquals("{a: 1, a0: 9}", fmt("'%s'.format([{'a0': 9, 'a': 1}])"));
  }
}
