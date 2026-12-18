package dev.trufflecel;

import dev.elide.truffledata.*;
import java.util.*;
import org.jspecify.annotations.Nullable;

/** Explicit schema binding for native TruffleData rows, including JDBC batches. */
public final class DataType implements ObjectType {
  private final String name;
  private final Schema schema;
  private final Map<String, CelType> fields;

  // Embedder schema binding, validated when the adapter is created and before compilation.
  @SuppressWarnings("TruffleStackfulException")
  public DataType(String name, Schema schema) {
    this.name = Objects.requireNonNull(name);
    this.schema = Objects.requireNonNull(schema);
    var types = new LinkedHashMap<String, CelType>();
    for (int i = 0; i < schema.size(); i++) {
      Field f = schema.field(i);
      if (schema.indexOf(f.name()) != i)
        throw new IllegalArgumentException("Ambiguous column: " + f.name());
      CelType type =
          switch (f.kind()) {
            case INT64 -> CelType.INT;
            case FLOAT64 -> CelType.DOUBLE;
            case BOOLEAN -> CelType.BOOL;
            case STRING -> CelType.STRING;
            case ARRAY -> CelType.list(elementType(f));
            case RECORD ->
                f.constraints().recordType() == null
                    ? CelType.DYN
                    : CelType.of(f.constraints().recordType());
            case EXACT, ANY -> CelType.DYN;
          };
      if (unsigned(f)) type = CelType.UINT;
      types.put(f.name(), f.nullable() ? CelType.wrapper(type) : type);
    }
    fields = Map.copyOf(types);
  }

  private static boolean unsigned(Field field) {
    return field.constraints().integer() != null && !field.constraints().integer().signed();
  }

  private static @Nullable Field unsignedElement(Field field) {
    Field element = field.constraints().element();
    return element != null && unsigned(element) ? element : null;
  }

  private static CelType elementType(Field field) {
    Field element = unsignedElement(field);
    if (element == null) return CelType.DYN;
    return element.nullable() ? CelType.wrapper(CelType.UINT) : CelType.UINT;
  }

  @Override
  public String name() {
    return name;
  }

  @Override
  public Map<String, CelType> fields() {
    return fields;
  }

  @Override
  public boolean accepts(Object value) {
    return value instanceof AbstractRow row && row.schema() == schema;
  }

  @Override
  public boolean equal(Object a, Object b) {
    for (String field : fields.keySet()) {
      boolean present = has(a, field);
      if (present != has(b, field)) return false;
      if (present && !Values.equal(get(a, field), get(b, field))) return false;
    }
    return true;
  }

  private int index(String field) {
    int index = schema.indexOf(field);
    if (index < 0) throw Values.error(CelException.Code.NO_SUCH_KEY, field);
    return index;
  }

  @Override
  public Object get(Object value, String field) {
    Object result = DataLibrary.factory().getUncached().read(value, index(field));
    if (result == Missing.INSTANCE) throw Values.error(CelException.Code.NO_SUCH_KEY, field);
    Field f = schema.field(index(field));
    if (result != DataNull.INSTANCE && unsigned(f))
      return result instanceof ExactNumber number
          ? UInt.parse(number.decimal().toBigIntegerExact().toString())
          : new UInt((Long) result);
    if (result != DataNull.INSTANCE && f.kind() == Field.Kind.ARRAY && unsignedElement(f) != null)
      return unsignedArray((DataArray) result);
    return DataValues.from(result);
  }

  private static Object unsignedArray(DataArray array) {
    var list = new ArrayList<Object>(array.size());
    for (int i = 0; i < array.size(); i++) {
      Object element = array.get(i);
      if (element == DataNull.INSTANCE) list.add(CelNull.INSTANCE);
      else if (element instanceof ExactNumber number)
        list.add(UInt.parse(number.decimal().toBigIntegerExact().toString()));
      else list.add(new UInt((Long) element));
    }
    return List.copyOf(list);
  }

  @Override
  public boolean has(Object value, String field) {
    return DataLibrary.factory().getUncached().isPresent(value, index(field));
  }

  @Override
  public Object construct(Map<String, Object> values) {
    for (String field : values.keySet()) index(field);
    Object[] row = new Object[schema.size()];
    for (int i = 0; i < row.length; i++) {
      Field f = schema.field(i);
      String field = f.name();
      Object value = values.getOrDefault(field, Missing.INSTANCE);
      if (value instanceof UInt u && unsigned(f))
        value =
            f.kind() == Field.Kind.EXACT
                ? new ExactNumber(new java.math.BigDecimal(u.toBigInteger()))
                : u.bits();
      else if (f.kind() == Field.Kind.ARRAY && value instanceof List<?> list) {
        Field element = unsignedElement(f);
        value =
            element != null
                ? toUnsignedArray(list, element)
                : new DataArray(
                    list.stream()
                        .map(item ->
                            item == null || item == CelNull.INSTANCE ? DataNull.INSTANCE : item)
                        .toArray());
      }
      row[i] = value == CelNull.INSTANCE ? DataNull.INSTANCE : value;
    }
    try {
      return Batch.copyOf(schema, Collections.singletonList(row), Limits.DEFAULT).row(0);
    } catch (ContractViolation e) {
      throw Values.error(CelException.Code.INVALID_ARGUMENT, String.valueOf(e.getMessage()));
    }
  }

  private static DataArray toUnsignedArray(List<?> list, Field element) {
    boolean exact = element.kind() == Field.Kind.EXACT;
    var nativeValues = new ArrayList<Object>(list.size());
    for (Object item : list) {
      if (item == null || item == CelNull.INSTANCE) nativeValues.add(DataNull.INSTANCE);
      else if (item instanceof UInt u)
        nativeValues.add(
            exact ? new ExactNumber(new java.math.BigDecimal(u.toBigInteger())) : u.bits());
      else nativeValues.add(item);
    }
    return new DataArray(nativeValues.toArray());
  }
}
