package dev.trufflecel;

import static org.junit.Assert.*;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.Test;

/**
 * Regression coverage for explicit variable declarations supplied with a leading-dot (absolute)
 * spelling via {@link Environment.Builder#variable(String, CelType)} and {@link Cel#compile(String,
 * Set)}. Reported bug: the explicit-declaration path stored the raw dotted name ({@code .xs}) in
 * the declaration map and {@link Program#variables()}, while every resolution and binding path
 * stripped the dot before lookup. The checked {@code compile} path rejected the reference with a
 * misleading {@code undeclared reference: .xs}, and the unchecked {@code parse} path advertised
 * {@code .xs} while only ever binding under {@code xs}, so callers building bindings from {@link
 * Program#variables()} hit an {@code UNDECLARED} error. The fix canonicalizes declaration keys in
 * {@link Environment.Builder#variable}, mirroring the inference path fixed in #257.
 */
public class DottedDeclarationTest {

  @Test
  public void checkedCompileAcceptsDottedDeclaration() {
    var program = Cel.compile(".xs[0]", Set.of(".xs"));
    assertEquals(Set.of("xs"), program.variables());
    assertFalse(program.variables().contains(".xs"));
    assertEquals(42L, program.evaluate(Map.of("xs", List.of(42L))));
  }

  @Test
  public void checkedBuilderVariableAcceptsDottedDeclaration() {
    var program = Cel.newBuilder().variable(".xs", CelType.DYN).build().compile(".xs[0]");
    assertEquals(Set.of("xs"), program.variables());
    assertFalse(program.variables().contains(".xs"));
    assertEquals(42L, program.evaluate(Map.of("xs", List.of(42L))));
  }

  @Test
  public void uncheckedParseAdvertisesCanonicalKey() {
    var program = Cel.newBuilder().variable(".xs", CelType.DYN).build().parse(".xs[0]");
    assertEquals(Set.of("xs"), program.variables());
    assertFalse(program.variables().contains(".xs"));
    assertEquals(42L, program.evaluate(Map.of("xs", List.of(42L))));
  }

  @Test
  public void bindingsBuiltFromAdvertisedVariablesEvaluate() {
    var program = Cel.newBuilder().variable(".xs", CelType.DYN).build().compile(".xs[0]");
    // Build the bindings map from the exact keys variables() advertises.
    Map<String, Object> bindings = new LinkedHashMap<>();
    for (String name : program.variables()) bindings.put(name, List.of(42L));
    assertEquals(42L, program.evaluate(bindings));
  }

  @Test
  public void dottedDeclarationEvaluatesWithDetails() {
    var program = Cel.compile(".xs[0]", Set.of(".xs"));
    var result =
        program.evaluateWithDetails(
            Map.of("xs", List.of(42L)), EvaluationOptions.newBuilder().build());
    assertNull(result.error());
    assertEquals(42L, result.value());
  }

  @Test
  public void dottedDeclarationResolvesPlainReference() {
    // A declaration spelled with a leading dot must also resolve a non-dotted reference.
    var program = Cel.newBuilder().variable(".xs", CelType.DYN).build().compile("xs[0]");
    assertEquals(Set.of("xs"), program.variables());
    assertEquals(42L, program.evaluate(Map.of("xs", List.of(42L))));
  }

  @Test
  public void plainDeclarationUnchangedByFix() {
    var program = Cel.newBuilder().variable("xs", CelType.DYN).build().parse("xs[0]");
    assertEquals(Set.of("xs"), program.variables());
    assertEquals(42L, program.evaluate(Map.of("xs", List.of(42L))));
  }

  @Test
  public void plainDeclarationResolvesDottedReferenceUnchanged() {
    var program = Cel.newBuilder().variable("xs", CelType.DYN).build().compile(".xs[0]");
    assertEquals(Set.of("xs"), program.variables());
    assertEquals(42L, program.evaluate(Map.of("xs", List.of(42L))));
  }
}
