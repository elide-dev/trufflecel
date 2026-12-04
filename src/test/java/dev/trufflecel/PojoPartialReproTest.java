package dev.trufflecel;

import static org.junit.Assert.*;

import java.util.Map;
import java.util.Set;
import org.junit.Test;

/**
 * Regression test for the resolve-and-retry bypass on partially constructed POJO values.
 *
 * <p>A {@link PojoType} built via {@code construct} may omit declared fields; {@code get} then
 * throws {@code NO_SUCH_KEY} for the omitted field. Before the fix, the plain (non-presence,
 * non-lifted) select path in {@code ExprNode.selectValue} let that throw escape without entering
 * {@code ctx.missing}, so a deep unknown {@link AttributePattern} (deeper than the missing hop)
 * dead-ended on a hard {@code NO_SUCH_KEY} with no resolvable unknown attributes. The existing
 * {@link DeepPatternReproTest} exercised this shape only with protobuf values, whose adapter never
 * throws for declared fields (unset fields materialize defaults), so the throwing-adapter gap went
 * undetected. These cases pin the POJO path against the same carry protocol as maps.
 */
// jspecify is not yet a dependency (dev.trufflecel is not @NullMarked package-by-package;
// see docs/TRUFFLECHECK_BASELINE.md), so this top-level test class is not @NullMarked.
@SuppressWarnings("RequireExplicitNullMarking")
public class PojoPartialReproTest {

  private static final AttributePattern STATE_DEEP =
      AttributePattern.of("u").qualify("state").qualify("deep");

  private static Environment userEnv() {
    var type = PojoFixtures_UserCel.INSTANCE;
    return PojoFixtures_AddressCel.INSTANCE
        .register(type.register(Cel.newBuilder()))
        .variable("u", CelType.of(type.name()))
        .build();
  }

  private static Object partialUser() {
    return PojoFixtures_UserCel.INSTANCE.construct(Map.of("id", 1L));
  }

  /**
   * A declared-but-omitted field under a deeper pattern yields a resolvable {@link Unknown} on a
   * POJO, exactly as the identical map shape already does. Before the fix this raised a hard {@code
   * NO_SUCH_KEY} with the bare field name and no resolvable unknown attributes.
   */
  @Test
  public void deepPatternOnPartialPojoMissingFieldYieldsUnknownLikeMap() {
    var env = userEnv();
    var pojo =
        env.compile("dyn(u).state.deep")
            .partialEvaluate(PartialActivation.of(Map.of("u", partialUser()), STATE_DEEP));
    assertNull("POJO should not hard-fail under a deep pattern", pojo.error());
    assertEquals(
        "POJO should surface the same Unknown as a map", Unknown.of("u.state.deep"), pojo.value());
    assertFalse(pojo.isComplete());
    assertEquals(Set.of("u.state.deep"), pojo.unknownAttributes());

    var mapActivation =
        PartialActivation.of(
            Map.of("m", Map.of()), AttributePattern.of("m").qualify("secret").qualify("deep"));
    assertEquals(
        "map control must behave identically",
        Unknown.of("m.secret.deep"),
        Cel.compile("m.secret.deep").partialEvaluate(mapActivation).value());
  }

  /** The missing intermediate hop itself surfaces an {@link Unknown} at its read path. */
  @Test
  public void intermediateReadOnPartialPojoYieldsUnknown() {
    var env = userEnv();
    var activation = PartialActivation.of(Map.of("u", partialUser()), STATE_DEEP);
    assertEquals(
        Unknown.of("u.state"), env.compile("dyn(u).state").partialEvaluate(activation).value());
  }

  /**
   * A disjoint sibling keeps its {@code NO_SUCH_KEY} error (carry only applies to overlapping
   * paths), with the consistent {@code "no such key: <name>"} message used by the map branch.
   */
  @Test
  public void disjointSiblingKeepsNoSuchKeyError() {
    var env = userEnv();
    var activation = PartialActivation.of(Map.of("u", partialUser()), STATE_DEEP);
    var partial = env.compile("dyn(u).groups").partialEvaluate(activation);
    var error = partial.error();
    assertNotNull("disjoint sibling should keep NO_SUCH_KEY", error);
    assertEquals(CelException.Code.NO_SUCH_KEY, error.code());
    assertEquals(Set.of(), partial.unknownAttributes());
    var message = error.getMessage();
    assertNotNull("message should be present", message);
    assertTrue(
        "message should be consistent with maps",
        message.contains("no such key: groups"));
  }

  /** Resolving the unknown leaf and retrying completes evaluation via resolve-and-retry. */
  @Test
  public void resolveExactLeafCompletesForPartialPojo() {
    var env = userEnv();
    var partial =
        env.compile("dyn(u).state.deep")
            .partialEvaluate(PartialActivation.of(Map.of("u", partialUser()), STATE_DEEP));
    assertTrue(partial.value() instanceof Unknown);
    var advanced =
        partial.advanceEvaluation(Map.of(Attribute.of("u").qualify("state").qualify("deep"), 9L));
    assertTrue("resolving the deep leaf should complete evaluation", advanced.isComplete());
    assertEquals(9L, advanced.value());
    assertEquals(Set.of(), advanced.unknownAttributes());
  }
}
