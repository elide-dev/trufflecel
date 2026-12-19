package dev.trufflecel;

import static org.junit.Assert.*;

import java.util.*;
import org.junit.Test;

/**
 * Receiver calls whose namespace prefix is an alias must resolve to the single alias-expanded
 * candidate only (mirroring upstream cel-go/cel-java {@code ResolveCandidateNames}), never walking
 * the container. Identifier references already honor this short-circuit in {@link Environment};
 * these tests pin the same rule for function namespaces resolved through {@code Checker.call}.
 */
public final class AliasNamespaceReproTest {

  // --- Alias expansion yields a single candidate; the container walk never runs. ---

  @Test
  public void aliasIdentifierDoesNotResolveThroughContainer() {
    // Control: an identifier beginning with an alias root short-circuits to the expanded name
    // only, so `a.v` does not resolve through the container to `pkg.b.v`.
    var env =
        Cel.newBuilder().container("pkg").variable("pkg.b.v", CelType.INT).alias("a", "b").build();
    assertThrows(CelException.class, () -> env.compile("a.v"));
  }

  @Test
  public void aliasReceiverCallRejectedWhenOnlyContainerQualifiedFunctionExists() {
    // Container `pkg`, alias `a`->`b`, function declared only at `pkg.b.f`. The single alias
    // candidate is `b.f`, which is undeclared, so the call must be rejected at compile time.
    var env =
        Cel.newBuilder()
            .container("pkg")
            .function("pkg.b.f", List.of(CelType.INT), CelType.INT, a -> (Long) a.get(0) + 100)
            .alias("a", "b")
            .build();
    assertThrows(CelException.class, () -> env.compile("a.f(1)"));
  }

  @Test
  public void aliasReceiverCallBindsBareExpandedFunctionNotShadowingContainer() {
    // Both `b.f` (arg+1) and `pkg.b.f` (arg+100) exist. The alias candidate is `b.f` only, so
    // `a.f(1)` must bind to the bare `b.f` and return 2, not the container-prefixed `pkg.b.f`.
    var env =
        Cel.newBuilder()
            .container("pkg")
            .function("b.f", List.of(CelType.INT), CelType.INT, a -> (Long) a.get(0) + 1)
            .function("pkg.b.f", List.of(CelType.INT), CelType.INT, a -> (Long) a.get(0) + 100)
            .alias("a", "b")
            .build();
    assertEquals(2L, env.compile("a.f(1)").evaluate());
  }

  @Test
  public void aliasReceiverCallFindsBareExpandedFunctionWhenPresent() {
    // Alias `a`->`b` with a function at the bare expanded spelling `b.f`: the call resolves to
    // `b.f` and evaluates. Confirms alias expansion still finds the single candidate.
    var env =
        Cel.newBuilder()
            .container("pkg")
            .function("b.f", List.of(CelType.INT), CelType.INT, a -> (Long) a.get(0) + 1)
            .alias("a", "b")
            .build();
    assertEquals(2L, env.compile("a.f(1)").evaluate());
  }

  // --- Non-aliased receiver calls still walk the container (no regression). ---

  @Test
  public void nonAliasedReceiverCallWalksContainer() {
    // Control: no alias, function only at `pkg.g.f`. The plain container walk finds it.
    var env =
        Cel.newBuilder()
            .container("pkg")
            .function("pkg.g.f", List.of(CelType.INT), CelType.INT, a -> (Long) a.get(0) + 100)
            .build();
    assertEquals(101L, env.compile("g.f(1)").evaluate());
  }

  // --- Alias targets outside the container subtree keep resolving (no regression). ---

  @Test
  public void aliasTargetOutsideContainerStillResolves() {
    // The alias target lives outside the container; the container walk misses and `resolve`'s
    // bare-name fallback finds the function at the expanded spelling. This is unaffected by the
    // short-circuit because there is nothing in the container to shadow it.
    var env =
        Cel.newBuilder()
            .container("other")
            .variable("example.value", CelType.INT)
            .function(
                "example.doubleIt", List.of(CelType.INT), CelType.INT, a -> (Long) a.get(0) * 2)
            .alias("api", "example")
            .build();
    var input = Map.<String, Object>of("example.value", -3L);
    assertEquals(-6L, env.compile("api.doubleIt(api.value)").evaluate(input));
  }

  // --- Alias to an extension namespace still rewrites to the expanded extension name. ---

  @Test
  public void aliasToExtensionNamespaceRewritesToExpandedExtension() {
    // Alias `rg`->`regex`: the receiver call `rg.extract(...)` must rewrite to `regex.extract`,
    // which is the extension name, not be searched through the container.
    var env = Cel.newBuilder().container("pkg").alias("rg", "regex").build();
    assertEquals(
        true, env.compile("rg.extract('abc12', '[0-9]+') == optional.of('12')").evaluate());
  }

  @Test
  public void aliasToOptionalNamespaceRewritesToExpandedOptional() {
    // Alias `opt`->`optional`: `opt.of(1)` rewrites to the `optional.of` extension.
    var env = Cel.newBuilder().alias("opt", "optional").build();
    assertEquals(true, env.compile("opt.of(1).hasValue()").evaluate());
  }
}
