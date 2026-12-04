package dev.trufflecel;

import static org.junit.Assert.*;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.Test;

/**
 * Regression coverage for inferred variable declarations derived from absolute (leading-dot)
 * identifier spellings. Reported bug: {@link Environment}'s inference path kept the parser's raw
 * dotted spelling ({@code .xs}) in the declaration map and {@link Program#variables()}, while every
 * binding-lookup path (checker layout, evaluation fast path, {@link BorrowedBindings}) resolved
 * under the dot-stripped name ({@code xs}). Callers building a bindings map from {@link
 * Program#variables()} therefore hit an {@code UNDECLARED} error, and the checked {@code compile}
 * path rejected the reference.
 */
public class DottedInferenceTest {

  @Test
  public void dottedInferredVariableReportsStrippedName() {
    var program = Cel.newBuilder().inferVariables(true).build().parse(".xs[0]");
    assertEquals(Set.of("xs"), program.variables());
    assertFalse(program.variables().contains(".xs"));
  }

  @Test
  public void dottedInferredVariableEvaluatesWithAdvertisedKey() {
    var program = Cel.newBuilder().inferVariables(true).build().parse(".xs[0]");
    // Build the bindings map from the exact keys variables() advertises.
    Map<String, Object> bindings = new LinkedHashMap<>();
    for (String name : program.variables()) bindings.put(name, List.of(42L));
    assertEquals(42L, program.evaluate(bindings));
  }

  @Test
  public void dottedInferredVariableEvaluateWithDetails() {
    var program = Cel.newBuilder().inferVariables(true).build().parse(".xs[0]");
    var result =
        program.evaluateWithDetails(
            Map.of("xs", List.of(42L)), EvaluationOptions.newBuilder().build());
    assertNull(result.error());
    assertEquals(42L, result.value());
  }

  @Test
  public void checkedCompileAcceptsDottedReference() {
    var program = Cel.newBuilder().inferVariables(true).build().compile(".xs[0]");
    assertEquals(Set.of("xs"), program.variables());
    assertEquals(42L, program.evaluate(Map.of("xs", List.of(42L))));
  }

  @Test
  public void plainInferredVariableUnchangedByFix() {
    var program = Cel.newBuilder().inferVariables(true).build().parse("xs[0]");
    assertEquals(Set.of("xs"), program.variables());
    assertEquals(42L, program.evaluate(Map.of("xs", List.of(42L))));
  }
}
