package dev.trufflecel;

import static dev.trufflecel.CanonicalAst.*;
import static org.junit.Assert.*;

import com.google.protobuf.*;
import java.util.*;
import org.junit.Test;

/** Runtime container-qualified binding resolution for unchecked/parsed evaluation. */
// jspecify is not a direct test dependency (Gazelle drops it), so this class is not @NullMarked;
// see docs/TRUFFLECHECK_BASELINE.md and NumericKeyDoSRegressionTest.
@SuppressWarnings("RequireExplicitNullMarking")
public final class ContainerResolutionTest {
  private static Program parsedProgram(String source, String container) {
    Environment environment = Cel.newBuilder().container(container).inferVariables(true).build();
    Message parsed = CanonicalAst.parse(environment, source);
    return CanonicalAst.program(environment, parsed);
  }

  @Test
  public void containerQualifiedBindingWinsOverBareForParsedIdent() {
    Program program = parsedProgram("y", "x");
    assertEquals(Boolean.TRUE, program.evaluateInternal(Map.of("x.y", true, "y", "false")));
    assertEquals(Boolean.TRUE, program.evaluate(Map.of("x.y", true, "y", "false")));
  }

  @Test
  public void containerQualifiedBindingAloneResolvesForParsedIdent() {
    Program program = parsedProgram("y", "x");
    assertEquals(Boolean.TRUE, program.evaluateInternal(Map.of("x.y", true)));
  }

  @Test
  public void bareBindingStillResolvesWhenNoContainerQualifiedKeyExists() {
    Program program = parsedProgram("y", "x");
    assertEquals("false", program.evaluateInternal(Map.of("y", "false")));
  }

  @Test
  public void genuinelyMissingIdentifierStillErrorsAfterContainerWalk() {
    Program program = parsedProgram("y", "x");
    assertEquals(
        CelException.Code.UNDECLARED,
        assertThrows(CelException.class, () -> program.evaluateInternal(Map.of("z", 1))).code());
  }

  @Test
  public void nestedContainerWalksInnermostFirst() {
    Program program = parsedProgram("y", "a.b");
    assertEquals(1L, program.evaluateInternal(Map.of("a.b.y", 1L, "a.y", 2L, "y", 3L)));
    assertEquals(2L, program.evaluateInternal(Map.of("a.y", 2L, "y", 3L)));
    assertEquals(3L, program.evaluateInternal(Map.of("y", 3L)));
    assertEquals(1L, program.evaluateInternal(Map.of("a.b.y", 1L, "y", 3L)));
  }

  @Test
  public void multipleRootsEachResolveThroughContainer() {
    Program program = parsedProgram("y + z", "x");
    assertEquals(3L, program.evaluateInternal(Map.of("x.y", 1L, "x.z", 2L, "y", 10L, "z", 20L)));
  }

  @Test
  public void absoluteReferenceSkipsContainerWalk() {
    Program program = parsedProgram(".y", "x");
    assertEquals(2L, program.evaluateInternal(Map.of("x.y", 1L, "y", 2L)));
  }

  @Test
  public void checkedPathRemainsUnchangedByContainerResolution() {
    Environment env =
        Cel.newBuilder()
            .container("x")
            .variable("x.y", CelType.BOOL)
            .variable("y", CelType.STRING)
            .build();
    Message parsed = CanonicalAst.parse(env, "y");
    Message checked = CanonicalAst.check(env, parsed);
    Program program = CanonicalAst.program(env, checked);
    assertEquals(Boolean.TRUE, program.evaluateInternal(Map.of("x.y", true, "y", "false")));
  }

  @Test
  public void emptyContainerFallsBackToBareNameOnly() {
    Program program = parsedProgram("y", "");
    assertEquals("false", program.evaluateInternal(Map.of("y", "false")));
    assertEquals(
        CelException.Code.UNDECLARED,
        assertThrows(CelException.class, () -> program.evaluateInternal(Map.of("x.y", true)))
            .code());
  }

  @Test
  public void singleEntryActivationResolvesContainerQualifiedKey() {
    Program program = parsedProgram("y", "x");
    assertEquals(Boolean.TRUE, program.evaluate(Activation.snapshot(Map.of("x.y", true))));
    assertEquals("false", program.evaluate(Activation.snapshot(Map.of("y", "false"))));
  }

  @Test
  public void singleEntryActivationMissingIdentifierErrorsAfterContainerWalk() {
    Program program = parsedProgram("y", "x");
    // Object[] fast path: a single String binding that matches neither the container-qualified
    // name nor the bare name must fall through to UNDECLARED after the container walk.
    assertEquals(
        CelException.Code.UNDECLARED,
        assertThrows(
                CelException.class, () -> program.evaluate(Activation.snapshot(Map.of("z", 1))))
            .code());
    // Scoped single-name path (options-driven evaluation): same container walk, no match.
    assertEquals(
        CelException.Code.UNDECLARED,
        assertThrows(
                CelException.class,
                () ->
                    program.evaluate(
                        Activation.snapshot(Map.of("z", 1)),
                        EvaluationOptions.newBuilder().build()))
            .code());
  }

  private static Environment declaredOnlyBare() {
    return Cel.newBuilder().container("x").variable("y", CelType.INT).build();
  }

  @Test
  public void checkedBareVariableIgnoresContainerQualifiedShadowBinding() {
    Environment env = declaredOnlyBare();
    Program program = env.compile("y");
    assertEquals(CelType.INT, program.resultType());
    Map<String, Object> both = Map.of("y", 1L, "x.y", "other");
    assertEquals(1L, program.evaluateInternal(both));
    assertEquals(1L, program.evaluate(both));
    assertEquals(1L, program.evaluate(Activation.snapshot(both)));
    assertEquals(1L, program.evaluate(both, EvaluationOptions.newBuilder().build()));
    // Single-binding fast paths must not accept the shadow key for the resolved name either.
    Map<String, Object> shadowOnly = Map.of("x.y", "other");
    assertEquals(
        CelException.Code.UNDECLARED,
        assertThrows(CelException.class, () -> program.evaluate(Activation.snapshot(shadowOnly)))
            .code());
    assertEquals(
        CelException.Code.UNDECLARED,
        assertThrows(
                CelException.class,
                () ->
                    program.evaluate(
                        Activation.snapshot(shadowOnly), EvaluationOptions.newBuilder().build()))
            .code());
    assertEquals(
        CelException.Code.UNDECLARED,
        assertThrows(CelException.class, () -> program.evaluateInternal(shadowOnly)).code());
  }

  @Test
  public void checkedProtobufImportIgnoresContainerQualifiedShadowBinding() {
    Environment env = declaredOnlyBare();
    Message checked = CanonicalAst.check(env, CanonicalAst.parse(env, "y"));
    Program program = CanonicalAst.program(env, checked);
    assertEquals(1L, program.evaluateInternal(Map.of("y", 1L, "x.y", "other")));
  }

  @Test
  public void uninferredUncheckedIdentStillResolvesContainerQualifiedBinding() {
    Environment env = Cel.newBuilder().container("x").build();
    Program program = CanonicalAst.program(env, CanonicalAst.parse(env, "y"));
    assertEquals(Boolean.TRUE, program.evaluateInternal(Map.of("x.y", true, "y", "false")));
  }

  @Test
  public void optionsDrivenEvaluationResolvesContainerQualifiedKey() {
    Program program = parsedProgram("y", "x");
    EvaluationOptions options = EvaluationOptions.newBuilder().build();
    // Scoped single-name path.
    assertEquals(Boolean.TRUE, program.evaluate(Activation.snapshot(Map.of("x.y", true)), options));
    // Scoped multi-binding path.
    Map<String, Object> both = Map.of("x.y", true, "y", "false");
    assertEquals(Boolean.TRUE, program.evaluate(both, options));
    assertEquals(Boolean.TRUE, program.evaluate(Activation.snapshot(both), options));
  }
}
