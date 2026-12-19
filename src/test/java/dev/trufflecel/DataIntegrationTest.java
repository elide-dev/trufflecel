package dev.trufflecel;

import static java.util.Objects.requireNonNull;
import static org.junit.Assert.*;

import com.oracle.truffle.api.interop.TruffleObject;
import dev.elide.truffledata.*;
import dev.elide.truffledata.jdbc.JdbcSource;
import java.math.BigDecimal;
import java.util.*;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.Test;

public class DataIntegrationTest {
  @Test
  public void nativeRowsAndPresence() {
    Schema schema =
        Schema.of(
            Field.requiredLong("id"),
            new Field("optional", Field.Kind.STRING, true, true),
            new Field("flag", Field.Kind.BOOLEAN, false, false),
            new Field("ratio", Field.Kind.FLOAT64, false, false),
            new Field("items", Field.Kind.ANY, false, false));
    DataType type = new DataType("Row", schema);
    Object row =
        type.construct(
            Map.of(
                "id",
                7L,
                "flag",
                true,
                "ratio",
                2.5,
                "items",
                new DataArray(new Object[] {1L, DataNull.INSTANCE})));
    Environment env = Cel.newBuilder().objectType(type).variable("r", CelType.of("Row")).build();
    assertTrue(
        env.compile(
                "r.id == 7 && !has(r.optional) && r.flag && r.ratio == 2.5 && r.items[1] == null")
            .test(Map.of("r", row)));
    assertTrue(type.accepts(row));
    assertFalse(type.accepts(1L));
    assertFalse(
        type.accepts(
            Batch.copyOf(
                    Schema.of(Field.requiredLong("id")),
                    Collections.singletonList(new Object[] {7L}),
                    Limits.DEFAULT)
                .row(0)));
    assertThrows(CelException.class, () -> type.get(row, "optional"));
    assertThrows(CelException.class, () -> type.has(row, "absent"));
    Map<String, Object> unknownField = Map.of("bad", 1L);
    assertThrows(CelException.class, () -> type.construct(unknownField));
    Schema ambiguousSchema = Schema.of(Field.requiredLong("x"), Field.requiredLong("x"));
    assertThrows(IllegalArgumentException.class, () -> new DataType("Bad", ambiguousSchema));
    Object nullable =
        type.construct(
            Map.of(
                "id",
                7L,
                "optional",
                CelNull.INSTANCE,
                "flag",
                false,
                "ratio",
                0.0,
                "items",
                new DataArray(new Object[] {})));
    assertTrue(type.has(nullable, "optional"));
    assertEquals(CelNull.INSTANCE, type.get(nullable, "optional"));
    assertSame(row, DataValues.from(row));
    assertEquals(4L, DataValues.from(new ExactNumber(new BigDecimal("4.0"))));
    ExactNumber fractional = new ExactNumber(new BigDecimal("0.1"));
    assertThrows(CelException.class, () -> DataValues.from(fractional));
    assertThrows(CelException.class, () -> DataValues.from(Missing.INSTANCE));
    assertEquals(2L, DataValues.from(2));
    assertEquals(CelNull.INSTANCE, DataValues.from(DataNull.INSTANCE));
  }

  @Test
  public void jdbcSnapshotSurvivesCursorClose() throws Exception {
    JdbcDataSource source = new JdbcDataSource();
    source.setURL("jdbc:h2:mem:cel");
    Object row;
    DataType type;
    try (var connection = source.getConnection();
        var cursor =
            JdbcSource.execute(
                connection,
                "select 42 as \"id\", cast(null as varchar) as \"name\"",
                List.of(),
                null,
                Limits.DEFAULT)) {
      type = new DataType("SqlRow", cursor.schema());
      row = requireNonNull(cursor.nextBatch()).row(0);
    }
    var env = Cel.newBuilder().objectType(type).variable("r", CelType.of("SqlRow")).build();
    assertTrue(env.compile("r.id == 42 && has(r.name) && r.name == null").test(Map.of("r", row)));
  }

  @Test
  public void polyglotNativeRowsKeepNamesAndPresence() throws Exception {
    Schema schema =
        Schema.of(Field.requiredLong("id"), new Field("absent", Field.Kind.STRING, false, true));
    var row =
        Batch.copyOf(
                schema,
                Collections.singletonList(new Object[] {7L, Missing.INSTANCE}),
                Limits.DEFAULT)
            .row(0);
    assertEquals(Map.of("id", 7L), GuestValue.unwrap(row, 0));
    assertEquals(4L, GuestValue.unwrap(new ExactNumber(new BigDecimal("4")), 0));
    assertThrows(CelException.class, () -> GuestValue.unwrap(Missing.INSTANCE, 0));
    Schema duplicates = Schema.of(Field.requiredLong("id"), Field.requiredLong("id"));
    var ambiguous =
        Batch.copyOf(duplicates, Collections.singletonList(new Object[] {1L, 2L}), Limits.DEFAULT)
            .row(0);
    assertThrows(CelException.class, () -> GuestValue.unwrap(ambiguous, 0));
    DataType type = new DataType("R", schema);
    Object same = type.construct(Map.of("id", 7L));
    assertTrue(type.equal(row, same));
    assertFalse(type.equal(row, type.construct(Map.of("id", 8L))));
    assertFalse(type.equal(row, type.construct(Map.of("id", 7L, "absent", "yes"))));

    Map<String, Object> missingRequired = Map.of();
    assertThrows(CelException.class, () -> type.construct(missingRequired));
    Object[] foreignElements = {new TruffleObject() {}};
    assertThrows(ContractViolation.class, () -> new DataArray(foreignElements));
  }

  @Test
  public void alpha2SchemaConstraintsPreserveUnsignedIdentity() {
    Schema childSchema = new Schema("Child", List.of(Field.requiredLong("id")));
    var childType = new DataType("Child", childSchema);
    Object child = childType.construct(Map.of("id", 7L));
    Schema schema =
        Schema.of(
            Field.integer("u32", 32, false, false, false),
            Field.integer("u64", 64, false, false, false),
            Field.integer("signed", 32, true, false, false),
            new Field("array", Field.Kind.ARRAY, false, false),
            new Field(
                "record",
                Field.Kind.RECORD,
                false,
                false,
                Constraints.NONE.withRecordType("Child")),
            new Field("dynamicRecord", Field.Kind.RECORD, false, false),
            new Field("decimal", Field.Kind.EXACT, false, false),
            Field.integer("nullable", 64, false, true, false));
    var type = new DataType("Native", schema);
    var row =
        type.construct(
            Map.of(
                "u32",
                UInt.parse("4294967295"),
                "u64",
                new UInt(-1),
                "signed",
                -7L,
                "array",
                new DataArray(new Object[] {1L}),
                "record",
                child,
                "dynamicRecord",
                child,
                "decimal",
                new ExactNumber(new BigDecimal("4")),
                "nullable",
                CelNull.INSTANCE));
    assertEquals(CelType.UINT, type.fields().get("u64"));
    assertEquals(new UInt(-1), type.get(row, "u64"));
    assertEquals(CelNull.INSTANCE, type.get(row, "nullable"));
    var env =
        Cel.newBuilder()
            .objectType(childType)
            .objectType(type)
            .variable("r", CelType.of("Native"))
            .build();
    assertTrue(
        env.compile(
                "r.u32 == 4294967295u && r.u64 == 18446744073709551615u && r.signed == -7 && r.record.id == 7 && r.array == [1] && r.decimal == 4")
            .test(Map.of("r", row)));
  }

  @Test
  public void unsignedValuesAreRejectedBySignedColumns() {
    var type = new DataType("Signed", Schema.of(Field.requiredLong("value")));
    assertEquals(
        CelException.Code.INVALID_ARGUMENT,
        assertThrows(CelException.class, () -> type.construct(Map.of("value", new UInt(1))))
            .code());
  }

  @Test
  public void unsignedArrayElementsPreserveIdentity() {
    Schema schema =
        Schema.of(
            new Field(
                "u64",
                Field.Kind.ARRAY,
                false,
                false,
                Constraints.NONE.withElement(Field.integer("e", 64, false, false, false))),
            new Field(
                "u32",
                Field.Kind.ARRAY,
                false,
                false,
                Constraints.NONE.withElement(Field.integer("e", 32, false, false, false))),
            new Field(
                "signed",
                Field.Kind.ARRAY,
                false,
                false,
                Constraints.NONE.withElement(Field.integer("e", 64, true, false, false))));
    var type = new DataType("Native", schema);
    assertEquals(CelType.list(CelType.UINT), type.fields().get("u64"));
    assertEquals(CelType.list(CelType.UINT), type.fields().get("u32"));
    assertEquals(CelType.list(CelType.DYN), type.fields().get("signed"));
    Object row =
        type.construct(
            Map.of(
                "u64",
                new DataArray(
                    new Object[] {new ExactNumber(new BigDecimal("18446744073709551615"))}),
                "u32",
                new DataArray(new Object[] {4294967295L}),
                "signed",
                new DataArray(new Object[] {5L})));
    assertEquals(new UInt(-1), ((List<?>) type.get(row, "u64")).get(0));
    assertEquals(new UInt(4294967295L), ((List<?>) type.get(row, "u32")).get(0));
    assertEquals(5L, ((List<?>) type.get(row, "signed")).get(0));
    var env = Cel.newBuilder().objectType(type).variable("r", CelType.of("Native")).build();
    assertTrue(
        env.compile(
                "r.u64[0] == 18446744073709551615u && r.u32[0] == 4294967295u && r.signed[0] == 5"
                    + " && type(r.u64[0]) == type(1u) && type(r.u32[0]) == type(1u)"
                    + " && type(r.signed[0]) == type(0)")
            .test(Map.of("r", row)));
  }

  @Test
  public void unsignedArrayElementsConstructFromList() {
    Schema schema =
        Schema.of(
            new Field(
                "u64",
                Field.Kind.ARRAY,
                false,
                false,
                Constraints.NONE.withElement(Field.integer("e", 64, false, false, false))),
            new Field(
                "u32",
                Field.Kind.ARRAY,
                false,
                false,
                Constraints.NONE.withElement(Field.integer("e", 32, false, false, false))));
    var type = new DataType("Native", schema);
    Object row =
        type.construct(
            Map.of(
                "u64",
                List.of(UInt.parse("18446744073709551615"), UInt.parse("0")),
                "u32",
                List.of(UInt.parse("4294967295"), UInt.parse("1"))));
    assertEquals(new UInt(-1), ((List<?>) type.get(row, "u64")).get(0));
    assertEquals(new UInt(0), ((List<?>) type.get(row, "u64")).get(1));
    assertEquals(new UInt(4294967295L), ((List<?>) type.get(row, "u32")).get(0));
    assertEquals(new UInt(1), ((List<?>) type.get(row, "u32")).get(1));
    var env = Cel.newBuilder().objectType(type).variable("r", CelType.of("Native")).build();
    assertTrue(
        env.compile(
                "r.u64[0] == 18446744073709551615u && r.u32[0] == 4294967295u && r.u32[1] == 1u")
            .test(Map.of("r", row)));
  }

  @Test
  public void unsignedArrayElementsPreserveEquality() {
    Schema schema =
        Schema.of(
            new Field(
                "arr",
                Field.Kind.ARRAY,
                false,
                false,
                Constraints.NONE.withElement(Field.integer("e", 64, false, false, false))));
    var type = new DataType("Native", schema);
    Object row =
        type.construct(
            Map.of(
                "arr",
                new DataArray(
                    new Object[] {
                      new ExactNumber(new BigDecimal("4294967296")),
                      new ExactNumber(new BigDecimal("18446744073709551615"))
                    })));
    var env = Cel.newBuilder().objectType(type).variable("r", CelType.of("Native")).build();
    assertTrue(
        env.compile(
                "r.arr[0] == 4294967296u && r.arr[1] == 18446744073709551615u"
                    + " && type(r.arr[0]) == type(1u) && type(r.arr[1]) == type(1u)"
                    + " && !(type(r.arr[0]) == type(0))")
            .test(Map.of("r", row)));
    assertTrue(
        type.equal(
            row, type.construct(Map.of("arr", List.of(UInt.parse("4294967296"), new UInt(-1))))));
  }

  @Test
  public void unsignedArrayElementEdges() {
    // CelNull list elements thread through to native DataNull on construct and read
    // back as CEL null identity. The element is nullable so DataNull is permitted.
    Schema nullableSchema =
        Schema.of(
            new Field(
                "vals",
                Field.Kind.ARRAY,
                false,
                false,
                Constraints.NONE.withElement(Field.integer("e", 64, false, true, false))));
    var nullableType = new DataType("Native", nullableSchema);
    Object nullRow = nullableType.construct(Map.of("vals", List.of(CelNull.INSTANCE)));
    assertEquals(CelNull.INSTANCE, ((List<?>) nullableType.get(nullRow, "vals")).get(0));

    // Non-UInt, non-CelNull list items (e.g. Long) pass through unchanged on the
    // construct path for an INT64 unsigned element and read back as UInt.
    Schema int64Schema =
        Schema.of(
            new Field(
                "vals",
                Field.Kind.ARRAY,
                false,
                false,
                Constraints.NONE.withElement(Field.integer("e", 32, false, false, false))));
    var int64Type = new DataType("Native", int64Schema);
    Object longRow = int64Type.construct(Map.of("vals", List.of(UInt.parse("0"), 9L)));
    var longRead = (List<?>) int64Type.get(longRow, "vals");
    assertEquals(new UInt(0), longRead.get(0));
    assertEquals(new UInt(9L), longRead.get(1));
  }

  @Test
  public void unsignedArrayBareJavaNullElement() {
    // A host binding raw Java data (e.g. a JDBC-style batch) may pass a mutable
    // List containing a bare Java null for an unsigned-element ARRAY column.
    // That null must be normalized to the same handling as CelNull.INSTANCE
    // (DataNull in the native row) so DataArray never sees a Java null and no
    // raw NullPointerException escapes past the ContractViolation -> CelException
    // conversion in construct.

    // Nullable unsigned element: a bare Java null threads through to DataNull
    // and reads back as CelNull.INSTANCE, matching CelNull.INSTANCE input.
    Schema nullableSchema =
        Schema.of(
            new Field(
                "vals",
                Field.Kind.ARRAY,
                false,
                false,
                Constraints.NONE.withElement(Field.integer("e", 64, false, true, false))));
    var nullableType = new DataType("Native", nullableSchema);
    var nullableEnv = Cel.newBuilder().objectType(nullableType).build();
    assertEquals(CelType.list(CelType.wrapper(CelType.UINT)), nullableType.fields().get("vals"));
    assertTrue(nullableEnv.compile("Native{vals: [null]}.vals[0] == null").test(Map.of()));
    var nullableList = new ArrayList<Object>();
    nullableList.add(null);
    nullableList.add(CelNull.INSTANCE);
    nullableList.add(UInt.parse("7"));
    Object nullRow = nullableType.construct(Map.of("vals", nullableList));
    var nullRead = (List<?>) nullableType.get(nullRow, "vals");
    assertEquals(CelNull.INSTANCE, nullRead.get(0));
    assertEquals(CelNull.INSTANCE, nullRead.get(1));
    assertEquals(new UInt(7), nullRead.get(2));

    // Non-nullable unsigned element: a bare Java null must surface as a clean
    // CelException (INVALID_ARGUMENT via ContractViolation), not a raw NPE.
    Schema requiredSchema =
        Schema.of(
            new Field(
                "vals",
                Field.Kind.ARRAY,
                false,
                false,
                Constraints.NONE.withElement(Field.integer("e", 64, false, false, false))));
    var requiredType = new DataType("Native", requiredSchema);
    var requiredEnv = Cel.newBuilder().objectType(requiredType).build();
    assertEquals(
        CelException.Code.TYPE,
        assertThrows(CelException.class, () -> requiredEnv.compile("Native{vals: [null]}")).code());
    var requiredList = new ArrayList<Object>();
    requiredList.add(null);
    assertEquals(
        CelException.Code.INVALID_ARGUMENT,
        assertThrows(CelException.class, () -> requiredType.construct(Map.of("vals", requiredList)))
            .code());
  }

  @Test
  public void plainListConstructsConstraintlessArrayField() {
    // A schema-driven list(dyn) ARRAY column with no element constraints is the most
    // common shape; a plain java.util.List (the form CEL literals and host callers
    // supply) must construct a row instead of failing in Batch.copyOf.
    Schema schema =
        Schema.of(Field.requiredLong("id"), new Field("arr", Field.Kind.ARRAY, false, false));
    var type = new DataType("Native", schema);
    assertEquals(CelType.list(CelType.DYN), type.fields().get("arr"));
    Object row = type.construct(Map.of("id", 1L, "arr", List.of(1L, 2L)));
    var read = (List<?>) type.get(row, "arr");
    assertEquals(2, read.size());
    assertEquals(1L, read.get(0));
    assertEquals(2L, read.get(1));
    var env = Cel.newBuilder().objectType(type).variable("r", CelType.of("Native")).build();
    assertTrue(env.compile("r.id == 1 && r.arr == [1, 2] && r.arr[0] == 1").test(Map.of("r", row)));
  }

  @Test
  public void plainListConstructsSignedElementArrayField() {
    // A signed-width element ARRAY column also lacks unsignedElement(f); the List
    // must still be converted to the native DataArray form.
    Schema schema =
        Schema.of(
            new Field(
                "arr",
                Field.Kind.ARRAY,
                false,
                false,
                Constraints.NONE.withElement(Field.integer("e", 64, true, false, false))));
    var type = new DataType("Native", schema);
    assertEquals(CelType.list(CelType.DYN), type.fields().get("arr"));
    Object row = type.construct(Map.of("arr", List.of(-3L, 4L)));
    var read = (List<?>) type.get(row, "arr");
    assertEquals(-3L, read.get(0));
    assertEquals(4L, read.get(1));
    var env = Cel.newBuilder().objectType(type).variable("r", CelType.of("Native")).build();
    assertTrue(env.compile("r.arr == [-3, 4] && r.arr[0] == -3").test(Map.of("r", row)));
  }

  @Test
  public void celLiteralConstructsConstraintlessArrayField() {
    // End-to-end: the CEL evaluator builds Values.OwnedList for list literals and
    // feeds it to DataType.construct; an unconstrained ARRAY column must round-trip.
    Schema schema =
        Schema.of(Field.requiredLong("id"), new Field("arr", Field.Kind.ARRAY, false, false));
    var type = new DataType("Native", schema);
    var env = Cel.newBuilder().objectType(type).variable("r", CelType.of("Native")).build();
    var program = env.compile("Native{arr: [1, 2], id: 1}");
    Object row = requireNonNull(program.evaluate(Map.of()));
    assertTrue(type.accepts(row));
    assertTrue(env.compile("r.id == 1 && r.arr == [1, 2] && r.arr[1] == 2").test(Map.of("r", row)));
  }

  @Test
  public void plainListWithCelNullConstructsArrayField() {
    // CelNull list elements thread through to native DataNull on the construct path
    // for non-unsigned element ARRAY columns (nullable element) and read back as
    // CEL null identity.
    Schema schema =
        Schema.of(
            new Field(
                "vals",
                Field.Kind.ARRAY,
                false,
                false,
                Constraints.NONE.withElement(Field.integer("e", 64, true, true, false))));
    var type = new DataType("Native", schema);
    Object row = type.construct(Map.of("vals", List.of(5L, CelNull.INSTANCE)));
    var read = (List<?>) type.get(row, "vals");
    assertEquals(5L, read.get(0));
    assertEquals(CelNull.INSTANCE, read.get(1));
  }

  @Test
  public void dataArrayListStillConstructsArrayField() {
    // A hand-built DataArray (the previously-required native form) must continue to
    // flow through construct unchanged for both unsigned and non-unsigned elements.
    Schema unsignedSchema =
        Schema.of(
            new Field(
                "u",
                Field.Kind.ARRAY,
                false,
                false,
                Constraints.NONE.withElement(Field.integer("e", 64, false, false, false))));
    var unsignedType = new DataType("Native", unsignedSchema);
    Object unsignedRow =
        unsignedType.construct(
            Map.of(
                "u", new DataArray(new Object[] {new ExactNumber(new BigDecimal("4294967296"))})));
    assertEquals(new UInt(4294967296L), ((List<?>) unsignedType.get(unsignedRow, "u")).get(0));

    Schema plainSchema =
        Schema.of(Field.requiredLong("id"), new Field("arr", Field.Kind.ARRAY, false, false));
    var plainType = new DataType("Native", plainSchema);
    Object plainRow =
        plainType.construct(
            Map.of("id", 9L, "arr", new DataArray(new Object[] {1L, DataNull.INSTANCE})));
    var read = (List<?>) plainType.get(plainRow, "arr");
    assertEquals(1L, read.get(0));
    assertEquals(CelNull.INSTANCE, read.get(1));
  }

  @Test
  public void plainListBareJavaNullConstructsSignedArrayField() {
    // Host-built mutable lists may carry bare Java nulls for non-unsigned element ARRAY
    // columns too; they must normalize to DataNull like CelNull.INSTANCE (matching the
    // unsigned path) for nullable elements and fail cleanly for required elements.
    Schema nullableSchema =
        Schema.of(
            new Field(
                "vals",
                Field.Kind.ARRAY,
                false,
                false,
                Constraints.NONE.withElement(Field.integer("e", 64, true, true, false))));
    var nullableType = new DataType("Native", nullableSchema);
    var nullableList = new ArrayList<Object>();
    nullableList.add(5L);
    nullableList.add(null);
    var read =
        (List<?>) nullableType.get(nullableType.construct(Map.of("vals", nullableList)), "vals");
    assertEquals(5L, read.get(0));
    assertEquals(CelNull.INSTANCE, read.get(1));

    Schema requiredSchema =
        Schema.of(
            new Field(
                "vals",
                Field.Kind.ARRAY,
                false,
                false,
                Constraints.NONE.withElement(Field.integer("e", 64, true, false, false))));
    var requiredType = new DataType("Native", requiredSchema);
    var requiredList = new ArrayList<Object>();
    requiredList.add(null);
    assertEquals(
        CelException.Code.INVALID_ARGUMENT,
        assertThrows(CelException.class, () -> requiredType.construct(Map.of("vals", requiredList)))
            .code());
  }

  // A nested RECORD cell is an AbstractRow, and truffledata-core's AbstractRow/Batch$Row declare
  // no equals override. Before the fix, DataType.equal compared nested RECORD cells through the
  // registry-free Values.equal, which fell through to Object.equals (reference identity). Two
  // structurally identical rows whose nested RECORD cells were distinct-but-equal instances
  // compared unequal; the result flipped purely on object identity of the nested cell.
  @Test
  public void nestedRecordEqualityIsStructural() {
    Schema childSchema = new Schema("Child", List.of(Field.requiredLong("id")));
    var childType = new DataType("Child", childSchema);
    Schema parentSchema =
        Schema.of(
            Field.requiredLong("id"),
            new Field(
                "child", Field.Kind.RECORD, false, false, Constraints.NONE.withRecordType("Child")),
            new Field("dyn", Field.Kind.RECORD, false, false));
    var parentType = new DataType("Parent", parentSchema);

    // Two distinct but structurally equal child instances (each construct allocates a fresh row).
    Object childA = childType.construct(Map.of("id", 7L));
    Object childB = childType.construct(Map.of("id", 7L));
    assertNotSame(childA, childB);
    // Sanity: the child rows themselves compare equal through their own adapter.
    assertTrue(childType.equal(childA, childB));

    // Parent rows whose nested RECORD cells are distinct-but-equal instances.
    Object rowA = parentType.construct(Map.of("id", 1L, "child", childA, "dyn", childA));
    Object rowB = parentType.construct(Map.of("id", 1L, "child", childB, "dyn", childB));
    assertNotSame(rowA, rowB);
    assertNotSame(parentType.get(rowA, "child"), parentType.get(rowB, "child"));
    // The bug: this was false because the nested cell comparison used reference identity.
    assertTrue(parentType.equal(rowA, rowB));
    // Reflexivity (the case that worked before the fix).
    assertTrue(parentType.equal(rowA, rowA));
    // Sharing the same child instance must also compare equal.
    Object rowShared = parentType.construct(Map.of("id", 1L, "child", childA, "dyn", childA));
    assertTrue(parentType.equal(rowA, rowShared));
    // Differing nested content must still be unequal.
    Object childC = childType.construct(Map.of("id", 8L));
    Object rowC = parentType.construct(Map.of("id", 1L, "child", childC, "dyn", childC));
    assertFalse(parentType.equal(rowA, rowC));
    // Differing outer scalar must be unequal.
    Object rowD = parentType.construct(Map.of("id", 2L, "child", childA, "dyn", childA));
    assertFalse(parentType.equal(rowA, rowD));
    // Direct Values.equal on two distinct-but-equal AbstractRow cells must be structural.
    assertTrue(Values.equal(childA, childB));

    // End-to-end through the guest == / != / in operators.
    var env =
        Cel.newBuilder()
            .objectType(childType)
            .objectType(parentType)
            .variable("a", CelType.of("Parent"))
            .variable("b", CelType.of("Parent"))
            .build();
    var bindings = Map.<String, Object>of("a", rowA, "b", rowB);
    assertTrue(env.compile("a == b").test(bindings));
    assertFalse(env.compile("a != b").test(bindings));
    assertTrue(env.compile("a == a").test(bindings));
    assertTrue(env.compile("a.id == b.id").test(bindings));
    assertTrue(env.compile("a.child == b.child").test(bindings));
    assertTrue(env.compile("a.dyn == b.dyn").test(bindings));
    assertTrue(env.compile("a.child.id == b.child.id").test(bindings));
    assertTrue(env.compile("a in [b]").test(bindings));
    assertTrue(env.compile("a.child in [b.child]").test(bindings));
    assertFalse(env.compile("a == b").test(Map.of("a", rowA, "b", rowC)));
    assertTrue(env.compile("a != b").test(Map.of("a", rowA, "b", rowC)));
  }

  // RECORD-inside-RECORD: the structural recursion must reach nested rows at arbitrary depth,
  // not just one level. Before the fix, each level fell through to Object.equals.
  @Test
  public void deeplyNestedRecordEqualityIsStructural() {
    Schema grandchildSchema = new Schema("Grandchild", List.of(Field.requiredLong("id")));
    var grandchildType = new DataType("Grandchild", grandchildSchema);
    Schema childSchema =
        new Schema(
            "Child",
            List.of(
                Field.requiredLong("id"),
                new Field(
                    "inner",
                    Field.Kind.RECORD,
                    false,
                    false,
                    Constraints.NONE.withRecordType("Grandchild"))));
    var childType = new DataType("Child", childSchema);
    Schema parentSchema =
        Schema.of(
            Field.requiredLong("id"),
            new Field(
                "child",
                Field.Kind.RECORD,
                false,
                false,
                Constraints.NONE.withRecordType("Child")));
    var parentType = new DataType("Parent", parentSchema);

    // Distinct but structurally equal grandchild instances, nested two levels deep.
    Object grandA = grandchildType.construct(Map.of("id", 99L));
    Object grandB = grandchildType.construct(Map.of("id", 99L));
    assertNotSame(grandA, grandB);
    Object childA = childType.construct(Map.of("id", 7L, "inner", grandA));
    Object childB = childType.construct(Map.of("id", 7L, "inner", grandB));
    assertNotSame(childA, childB);
    Object rowA = parentType.construct(Map.of("id", 1L, "child", childA));
    Object rowB = parentType.construct(Map.of("id", 1L, "child", childB));
    assertNotSame(rowA, rowB);

    var env =
        Cel.newBuilder()
            .objectType(grandchildType)
            .objectType(childType)
            .objectType(parentType)
            .variable("a", CelType.of("Parent"))
            .variable("b", CelType.of("Parent"))
            .build();
    var bindings = Map.<String, Object>of("a", rowA, "b", rowB);
    assertTrue(env.compile("a == b").test(bindings));
    assertFalse(env.compile("a != b").test(bindings));
    assertTrue(env.compile("a.child == b.child").test(bindings));
    assertTrue(env.compile("a.child.inner == b.child.inner").test(bindings));
    assertTrue(env.compile("a.child.inner.id == b.child.inner.id").test(bindings));
    // Differing deep content must fail == .
    Object grandC = grandchildType.construct(Map.of("id", 100L));
    Object childC = childType.construct(Map.of("id", 7L, "inner", grandC));
    Object rowC = parentType.construct(Map.of("id", 1L, "child", childC));
    assertFalse(env.compile("a == b").test(Map.of("a", rowA, "b", rowC)));
    assertTrue(parentType.equal(rowA, rowB));
    assertFalse(parentType.equal(rowA, rowC));
  }

  // A nullable RECORD field must compare by presence/value, not assume the cell is present.
  // Two rows both missing a nullable nested record are equal; one-missing/one-present are not.
  @Test
  public void nullableNestedRecordEqualityHandlesPresence() {
    Schema childSchema = new Schema("Child", List.of(Field.requiredLong("id")));
    var childType = new DataType("Child", childSchema);
    Schema parentSchema =
        Schema.of(
            Field.requiredLong("id"),
            new Field(
                "child", Field.Kind.RECORD, false, true, Constraints.NONE.withRecordType("Child")));
    var parentType = new DataType("Parent", parentSchema);
    var env =
        Cel.newBuilder()
            .objectType(childType)
            .objectType(parentType)
            .variable("a", CelType.of("Parent"))
            .variable("b", CelType.of("Parent"))
            .build();
    // Two rows both missing the nullable nested record are structurally equal.
    Object noChildA = parentType.construct(Map.of("id", 1L));
    Object noChildB = parentType.construct(Map.of("id", 1L));
    assertNotSame(noChildA, noChildB);
    assertTrue(parentType.equal(noChildA, noChildB));
    assertTrue(env.compile("a == b").test(Map.of("a", noChildA, "b", noChildB)));
    // One present, one missing: unequal.
    Object childA = childType.construct(Map.of("id", 7L));
    Object withChild = parentType.construct(Map.of("id", 1L, "child", childA));
    assertFalse(parentType.equal(noChildA, withChild));
    assertFalse(env.compile("a == b").test(Map.of("a", noChildA, "b", withChild)));
    // Two rows with distinct-but-equal present nested records are equal.
    Object childB = childType.construct(Map.of("id", 7L));
    Object withChildB = parentType.construct(Map.of("id", 1L, "child", childB));
    assertNotSame(childA, childB);
    assertTrue(parentType.equal(withChild, withChildB));
    assertTrue(env.compile("a == b").test(Map.of("a", withChild, "b", withChildB)));
  }

  // Covers the AbstractRow branch's schema-mismatch path (Values.equal returns false when two
  // rows have different Schema instances) and the presence-mismatch path within a nested record
  // comparison. These paths live in the registry-free Values.equal that DataType.equal routes
  // field values through.
  @Test
  public void nestedRecordEqualityRejectsSchemaAndPresenceMismatch() {
    Schema childSchema = new Schema("Child", List.of(Field.requiredLong("id")));
    var childType = new DataType("Child", childSchema);
    Schema otherChildSchema = new Schema("Other", List.of(Field.requiredLong("id")));
    var otherChildType = new DataType("Other", otherChildSchema);
    // Two rows with equal content but distinct Schema instances: Values.equal's AbstractRow
    // branch must reject on schema identity (xs != ys), not fall through to Object.equals.
    Object childA = childType.construct(Map.of("id", 7L));
    Object childB = otherChildType.construct(Map.of("id", 7L));
    assertNotSame(childA, childB);
    assertFalse(Values.equal(childA, childB));
    // Sanity: same-schema rows still compare equal.
    Object childC = childType.construct(Map.of("id", 7L));
    assertTrue(Values.equal(childA, childC));
    // An AbstractRow compared against a non-row operand must short-circuit the AbstractRow
    // branch (a is a row, b is not) and fall through to Object.equals, which returns false.
    // This covers the AbstractRow instanceof sub-condition's false side on `b`.
    assertFalse(Values.equal(childA, 7L));

    // Presence mismatch inside a direct Values.equal of two AbstractRows: one nested field
    // present on one side, absent on the other. Use a schema with an optional field so a row
    // can be built missing it.
    Schema schema =
        Schema.of(Field.requiredLong("id"), new Field("opt", Field.Kind.STRING, false, true));
    var type = new DataType("Row", schema);
    Object present = type.construct(Map.of("id", 1L, "opt", "x"));
    // A second schema instance with the same shape lets us build a row that differs only in
    // presence of the optional field, exercising the present != isPresent(y, i) branch.
    Object absent = type.construct(Map.of("id", 1L));
    assertFalse(Values.equal(present, absent));
    // Two rows both missing the optional field compare equal.
    Object absentB = type.construct(Map.of("id", 1L));
    assertTrue(Values.equal(absent, absentB));
  }
}
