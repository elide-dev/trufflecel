package dev.trufflecel;

import com.google.protobuf.*;
import com.google.protobuf.Descriptors.*;
import dev.elide.truffledata.*;
import dev.elide.truffledata.protobuf.*;
import java.util.*;
import org.jspecify.annotations.Nullable;

/** Descriptor-compiled CEL binding backed by published TruffleData protobuf snapshots. */
public final class ProtobufType implements ObjectType, FieldPlan.Provider {
  private static final Map<String, ObjectType> WELL_KNOWN = Cel.newBuilder().build().objectTypes;

  private final Descriptor descriptor;
  private final ProtoPlan plan;
  private final boolean normalizeWire;
  private final Map<String, CelType> fields;
  private final Map<Descriptor, ProtobufType> graph;
  private final Map<String, FieldDescriptor> descriptors;
  private final Map<FieldDescriptor, Integer> ordinals;
  private final List<FieldDescriptor> extensions;
  private final Map<String, CelType> extensionTypes;
  private final ExtensionRegistry registry;

  /** A lossless native protobuf value; no protobuf Message is retained. */
  public static final class Value implements Values.NamedValue {
    private final ProtobufType type;
    private final ProtoRow row;

    private Value(ProtobufType type, ProtoRow row) {
      this.type = type;
      this.row = row;
    }

    @Override
    public boolean equals(@Nullable Object other) {
      // Interpret both sides under one operand-order-independent registry (see comparisonRegistry)
      // so equality is symmetric across sibling adapters with different extension sets.
      if (!(other instanceof Value v) || type.descriptor != v.type.descriptor) return false;
      ExtensionRegistry registry = comparisonRegistry(type, v.type);
      return parseUnder(this, registry).equals(parseUnder(v, registry));
    }

    @Override
    public int hashCode() {
      // Hash only what every comparison registry decodes identically: the declared non-message
      // fields. Extensions and unknown fields are skipped, and so are message-typed fields, whose
      // nested extensions and unknown fields cannot be separated from their decoded value. Values
      // equal under any registry agree on this projection, including when a known extension
      // normalizes distinct unknown encodings (for example a repeated singular extension).
      int hash = type.descriptor.hashCode();
      for (var field :
          parseUnder(this, ExtensionRegistry.getEmptyRegistry()).getAllFields().entrySet())
        if (field.getKey().getJavaType() != FieldDescriptor.JavaType.MESSAGE)
          hash = 31 * hash + field.hashCode();
      return hash;
    }

    /** Explicit host export. Binary ingestion and CEL field access use the native row directly. */
    public Message message() {
      return parseUnder(this, type.registry);
    }

    /**
     * Parse {@code value}'s wire bytes under {@code registry}. The catch only fires on a corrupt
     * native row, which host snapshotting cannot produce, so the stack walk is diagnostic-only and
     * never runs on a hot path.
     */
    @SuppressWarnings("TruffleStackfulException")
    private static Message parseUnder(Value value, ExtensionRegistry registry) {
      try {
        return DynamicMessage.parseFrom(
            value.type.descriptor, value.toBytes().toByteArray(), registry);
      } catch (InvalidProtocolBufferException e) {
        throw new IllegalStateException("Invalid native protobuf row", e);
      }
    }

    public Bytes toBytes() {
      return new Bytes(type.wire(type.plan.encode(row), false, 0));
    }

    public ProtoRow row() {
      return row;
    }

    /**
     * The registered protobuf type name this snapshot carries; mirrors {@link
     * PojoType.Value#typeName}.
     */
    @Override
    public String typeName() {
      return type.name();
    }
  }

  public ProtobufType(Descriptor descriptor, Descriptor... additionalTypes) {
    this(descriptor, List.of(), additionalTypes);
  }

  /** Register extensions explicitly; native rows store their values by wire field number. */
  public ProtobufType(
      Descriptor descriptor, List<FieldDescriptor> extensions, Descriptor... additionalTypes) {
    this(descriptor, extensions, Limits.DEFAULT, additionalTypes);
  }

  /** Explicit bounded structural limits for trusted schemas larger than the default. */
  public ProtobufType(
      Descriptor descriptor,
      List<FieldDescriptor> extensions,
      Limits limits,
      Descriptor... additionalTypes) {
    this(descriptor, extensions, limits, expandedTypes(descriptor, additionalTypes, extensions));
  }

  private ProtobufType(
      Descriptor descriptor,
      List<FieldDescriptor> extensions,
      Limits limits,
      List<Descriptor> additionalTypes) {
    this(
        descriptor,
        new IdentityHashMap<>(),
        model(
            descriptor,
            additionalTypes.toArray(Descriptor[]::new),
            extensions,
            Objects.requireNonNull(limits)),
        List.copyOf(extensions));
    for (Descriptor additional : additionalTypes)
      if (!graph.containsKey(additional))
        new ProtobufType(additional, graph, model, this.extensions);
  }

  private static List<Descriptor> expandedTypes(
      Descriptor root, Descriptor[] additional, List<FieldDescriptor> extensions) {
    var pending = new ArrayDeque<Descriptor>();
    pending.add(root);
    pending.addAll(Arrays.asList(additional));
    for (FieldDescriptor e : extensions)
      if (e.getJavaType() == FieldDescriptor.JavaType.MESSAGE) pending.add(e.getMessageType());
    var names = new HashSet<String>();
    while (!pending.isEmpty()) {
      Descriptor d = pending.remove();
      if (!names.add(d.getFullName())) continue;
      for (FieldDescriptor f : d.getFields())
        if (f.getJavaType() == FieldDescriptor.JavaType.MESSAGE) pending.add(f.getMessageType());
    }
    var result = new ArrayList<>(Arrays.asList(additional));
    if (names.contains("google.protobuf.Any"))
      for (Descriptor d :
          List.of(
              BoolValue.getDescriptor(),
              Int32Value.getDescriptor(),
              Int64Value.getDescriptor(),
              UInt32Value.getDescriptor(),
              UInt64Value.getDescriptor(),
              FloatValue.getDescriptor(),
              DoubleValue.getDescriptor(),
              StringValue.getDescriptor(),
              BytesValue.getDescriptor(),
              Timestamp.getDescriptor(),
              Duration.getDescriptor(),
              ListValue.getDescriptor(),
              Struct.getDescriptor(),
              com.google.protobuf.Value.getDescriptor()))
        if (!names.contains(d.getFullName())) result.add(d);
    return List.copyOf(result);
  }

  private final ProtoPlan.Model model;

  private static ProtoPlan.Model model(
      Descriptor descriptor,
      Descriptor[] additionalTypes,
      List<FieldDescriptor> extensions,
      Limits limits) {
    var roots = new ArrayList<Descriptor>();
    roots.add(descriptor);
    roots.addAll(Arrays.asList(additionalTypes));
    return new ProtoPlan.Model(
        null, extensionDefinitions(roots, extensions, limits), limits, 100, 8 * 1024 * 1024);
  }

  // Adapter construction from embedder descriptors, before any environment or program exists.
  @SuppressWarnings("TruffleStackfulException")
  private static List<ProtoPlan.Type> extensionDefinitions(
      List<Descriptor> roots, List<FieldDescriptor> extensions, Limits limits) {
    for (FieldDescriptor extension : extensions)
      if (!extension.isExtension())
        throw new IllegalArgumentException("Not an extension: " + extension.getFullName());
    var pending = new ArrayDeque<>(roots);
    var types = new LinkedHashMap<String, ProtoPlan.Type>();
    var used = new HashSet<FieldDescriptor>();
    while (!pending.isEmpty()) {
      Descriptor descriptor = pending.remove();
      if (types.containsKey(descriptor.getFullName())) continue;
      var fields = new ArrayList<>(descriptor.getFields());
      for (FieldDescriptor extension : extensions)
        if (extension.getContainingType() == descriptor) {
          fields.add(extension);
          used.add(extension);
        }
      limits.check(1, fields.size());
      if (types.size() >= limits.maxColumns())
        throw new ContractViolation("Protobuf descriptor graph budget exceeded");
      // Protobuf serializes both fields of a map entry, even for default keys and values.
      boolean mapEntry = descriptor.getOptions().getMapEntry();
      var plans = new ArrayList<ProtoPlan.FieldPlan>();
      for (FieldDescriptor field : fields) {
        var kind = ProtoPlan.Kind.valueOf(field.getType().name());
        ProtoPlan.EnumType enumeration = null;
        if (field.getJavaType() == FieldDescriptor.JavaType.ENUM) {
          var numbers = new LinkedHashMap<String, Integer>();
          for (EnumValueDescriptor value : field.getEnumType().getValues())
            numbers.put(value.getName(), value.getNumber());
          enumeration =
              new ProtoPlan.EnumType(
                  field.getEnumType().getFullName(), !field.getEnumType().isClosed(), numbers);
        }
        boolean message = field.getJavaType() == FieldDescriptor.JavaType.MESSAGE;
        if (message) pending.add(field.getMessageType());
        Object defaultValue;
        if (message) defaultValue = Missing.INSTANCE;
        else {
          Object value =
              field.isRepeated()
                  ? switch (field.getType()) {
                    case INT64, UINT64, SINT64, FIXED64, SFIXED64 -> 0L;
                    case FLOAT -> 0.0f;
                    case DOUBLE -> 0.0;
                    case BOOL -> false;
                    case STRING -> "";
                    case BYTES -> ByteString.EMPTY;
                    case ENUM -> field.getEnumType().getValues().get(0);
                    default -> 0;
                  }
                  : field.getDefaultValue();
          defaultValue =
              switch (field.getType()) {
                case BYTES -> DataArray.copyOfBytes(((ByteString) value).toByteArray());
                case ENUM -> (long) ((EnumValueDescriptor) value).getNumber();
                case UINT32, FIXED32 -> Integer.toUnsignedLong((Integer) value);
                case UINT64, FIXED64 ->
                    new ExactNumber(
                        new java.math.BigDecimal(new UInt((Long) value).toBigInteger()));
                case INT32, SINT32, SFIXED32 -> ((Integer) value).longValue();
                case FLOAT -> ((Float) value).doubleValue();
                default -> value;
              };
        }
        String name = field.isExtension() ? field.getFullName() : field.getName();
        plans.add(
            new ProtoPlan.FieldPlan(
                name,
                field.getNumber(),
                kind,
                field.isRepeated(),
                field.isMapField(),
                field.hasPresence() || mapEntry,
                field.isRequired(),
                field.isPacked(),
                field.getContainingOneof() == null ? -1 : field.getContainingOneof().getIndex(),
                message ? field.getMessageType().getFullName() : "",
                enumeration,
                defaultValue,
                field.isExtension() ? "[" + name + "]" : field.getJsonName()));
      }
      types.put(
          descriptor.getFullName(), new ProtoPlan.Type(descriptor.getFullName(), mapEntry, plans));
    }
    if (used.size() != extensions.size())
      throw new IllegalArgumentException("Duplicate or unreachable extension");
    return List.copyOf(types.values());
  }

  private ProtobufType(
      Descriptor descriptor,
      Map<Descriptor, ProtobufType> graph,
      ProtoPlan.Model model,
      List<FieldDescriptor> extensions) {
    this.descriptor = descriptor;
    normalizeWire = reachesMessageSet(descriptor, extensions);
    this.graph = graph;
    this.model = model;
    this.extensions = extensions;
    registry = registry(extensions);
    graph.put(descriptor, this);
    plan = model.type(descriptor.getFullName());
    var types = new LinkedHashMap<String, CelType>();
    var all = new ArrayList<>(descriptor.getFields());
    for (FieldDescriptor extension : extensions)
      if (extension.getContainingType() == descriptor) all.add(extension);
    var names = new LinkedHashMap<String, FieldDescriptor>();
    var indices = new IdentityHashMap<FieldDescriptor, Integer>();
    for (FieldDescriptor f : all) {
      String name = f.isExtension() ? f.getFullName() : f.getName();
      types.put(name, type(f));
      names.put(name, f);
      indices.put(f, indices.size());
    }
    descriptors = Map.copyOf(names);
    ordinals = Map.copyOf(indices);
    fields = Map.copyOf(types);
    var registered = new LinkedHashMap<String, CelType>();
    for (FieldDescriptor field : all)
      if (field.isExtension()) registered.put(field.getFullName(), type(field));
    extensionTypes = Map.copyOf(registered);
    for (FieldDescriptor f : all)
      if (f.getJavaType() == FieldDescriptor.JavaType.MESSAGE
          && !graph.containsKey(f.getMessageType()))
        new ProtobufType(f.getMessageType(), graph, model, extensions);
  }

  /** The shared native plan for direct binary decoding and row construction. */
  public ProtoPlan plan() {
    return plan;
  }

  public Environment.Builder register(Environment.Builder builder) {
    for (ProtobufType type : graph.values()) {
      if (!WELL_KNOWN.containsKey(type.name())) builder.objectType(type);
      var enums = new HashSet<>(type.descriptor.getEnumTypes());
      for (FieldDescriptor f : type.descriptors.values())
        if (f.getJavaType() == FieldDescriptor.JavaType.ENUM) enums.add(f.getEnumType());
      for (EnumDescriptor e : enums)
        for (EnumValueDescriptor v : e.getValues())
          builder.constant(v.getFullName(), (long) v.getNumber());
    }
    return builder;
  }

  /** Declare this message's fields as top-level CEL variables, including protobuf defaults. */
  public Environment.Builder registerContext(Environment.Builder builder) {
    register(builder);
    fields.forEach(builder::variable);
    return builder;
  }

  /** Snapshot a protobuf context without retaining the host Message or its builder. */
  public Activation context(Message message) {
    return context(snapshot(message));
  }

  // Host activation building: a foreign message is an embedder mistake, reported before evaluation.
  @SuppressWarnings("TruffleStackfulException")
  public Activation context(Value value) {
    if (!accepts(value))
      throw new IllegalArgumentException("context descriptor differs from adapter");
    var bindings = new LinkedHashMap<String, Object>();
    for (String field : fields.keySet()) bindings.put(field, get(value, field));
    return Activation.snapshot(bindings);
  }

  /** Create a typed field projection. An empty mask exposes no fields; '*' exposes all fields. */
  public Masked mask(FieldMask mask) {
    return mask(name() + ".Masked", mask);
  }

  /** Use a distinct CEL type name when registering several projections in one environment. */
  // Host projection setup from an embedder field mask, before any environment or program exists.
  @SuppressWarnings("TruffleStackfulException")
  public Masked mask(String name, FieldMask mask) {
    if (!name.matches("[A-Za-z_][A-Za-z_0-9]*(\\.[A-Za-z_][A-Za-z_0-9]*)*"))
      throw new IllegalArgumentException("invalid masked type name: " + name);
    if (mask.getPathsCount() > 4096)
      throw new IllegalArgumentException("field mask path limit exceeded");
    var root = new MaskNode();
    for (String path : mask.getPathsList()) {
      if (path.equals("*")) {
        root.all = true;
        continue;
      }
      String[] segments = path.split("\\.", -1);
      if (segments.length > 100)
        throw new IllegalArgumentException("field mask depth limit exceeded");
      Descriptor current = descriptor;
      MaskNode node = root;
      for (int i = 0; i < segments.length; i++) {
        FieldDescriptor field = current.findFieldByName(segments[i]);
        if (field == null) throw new IllegalArgumentException("unknown field mask path: " + path);
        node = node.children.computeIfAbsent(field.getName(), ignored -> new MaskNode());
        if (i + 1 < segments.length) {
          if (field.isRepeated()
              || field.getJavaType() != FieldDescriptor.JavaType.MESSAGE
              || WELL_KNOWN.containsKey(field.getMessageType().getFullName()))
            throw new IllegalArgumentException(
                "field mask traverses a repeated, mapped or scalar field: " + path);
          current = field.getMessageType();
        }
      }
      node.all = true;
    }
    return new Masked(this, name, root);
  }

  private static final class MaskNode {
    boolean all;
    final Map<String, MaskNode> children = new LinkedHashMap<>();
  }

  /** A descriptor-checked projection; hidden fields are unavailable even through dyn(). */
  public static final class Masked implements ObjectType {
    private final ProtobufType source;
    private final String name;
    private final Map<String, CelType> fields;
    private final Map<String, Masked> nested;
    private final Map<String, CelType> extensions;

    private Masked(ProtobufType source, String name, MaskNode mask) {
      this.source = source;
      this.name = name;
      var types = new LinkedHashMap<String, CelType>();
      var children = new LinkedHashMap<String, Masked>();
      for (var entry : source.fields.entrySet()) {
        MaskNode selected = mask.children.get(entry.getKey());
        if (!mask.all && selected == null) continue;
        CelType type = entry.getValue();
        // Without mask.all, a missing selection was skipped above, so selected is present here.
        if (!mask.all && !Objects.requireNonNull(selected).all) {
          Descriptor descriptor =
              Objects.requireNonNull(source.descriptors.get(entry.getKey())).getMessageType();
          var projection =
              new Masked(source.type(descriptor), name + "." + entry.getKey(), selected);
          children.put(entry.getKey(), projection);
          type = new CelType(projection.name(), List.of());
        }
        types.put(entry.getKey(), type);
      }
      fields = Map.copyOf(types);
      nested = Map.copyOf(children);
      var selectedExtensions = new LinkedHashMap<String, CelType>();
      for (var entry : source.extensionTypes.entrySet())
        if (fields.containsKey(entry.getKey()))
          selectedExtensions.put(entry.getKey(), entry.getValue());
      extensions = Map.copyOf(selectedExtensions);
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
    public Map<String, CelType> extensions() {
      return extensions;
    }

    public Environment.Builder register(Environment.Builder builder) {
      source.register(builder);
      registerViews(builder);
      return builder;
    }

    private void registerViews(Environment.Builder builder) {
      builder.objectType(this);
      for (Masked child : nested.values()) child.registerViews(builder);
    }

    public Environment.Builder registerContext(Environment.Builder builder) {
      register(builder);
      fields.forEach(builder::variable);
      return builder;
    }

    public Activation context(Message message) {
      return context(snapshot(message));
    }

    // Host activation building: a foreign value is an embedder mistake, reported before evaluation.
    @SuppressWarnings("TruffleStackfulException")
    public Activation context(Object value) {
      if (!accepts(value))
        throw new IllegalArgumentException("context belongs to a different projection");
      var bindings = new LinkedHashMap<String, Object>();
      for (String field : fields.keySet()) bindings.put(field, get(value, field));
      return Activation.snapshot(bindings);
    }

    public Object snapshot(Message message) {
      return new Projected(this, source.snapshot(message));
    }

    @Override
    public Object decode(Bytes bytes) {
      return new Projected(this, (Value) source.decode(bytes));
    }

    @Override
    public boolean accepts(Object value) {
      return value instanceof Projected p && p.type == this;
    }

    @Override
    public Object get(Object value, String field) {
      require(field);
      Object result = source.get(((Projected) value).value, field);
      Masked projection = nested.get(field);
      return projection == null ? result : new Projected(projection, (Value) result);
    }

    @Override
    public boolean has(Object value, String field) {
      require(field);
      return source.has(((Projected) value).value, field);
    }

    private void require(String field) {
      if (!fields.containsKey(field))
        throw Values.error(
            CelException.Code.NO_SUCH_FIELD, "field is outside protobuf mask: " + field);
    }

    @Override
    public Object construct(Map<String, Object> values) {
      var unwrapped = new LinkedHashMap<String, Object>();
      for (var entry : values.entrySet()) {
        require(entry.getKey());
        Object value = entry.getValue();
        unwrapped.put(entry.getKey(), value instanceof Projected p ? p.value : value);
      }
      return new Projected(this, (Value) source.construct(unwrapped));
    }

    @Override
    public boolean equal(Object a, Object b) {
      if (!accepts(a) || !accepts(b)) return false;
      for (String field : fields.keySet())
        if (has(a, field) != has(b, field) || !maskedEqual(get(a, field), get(b, field)))
          return false;
      return true;
    }

    @com.oracle.truffle.api.CompilerDirectives.TruffleBoundary
    boolean maskedEqual(Object x, Object y) {
      if (x instanceof List<?> xs && y instanceof List<?> ys) {
        if (xs.size() != ys.size()) return false;
        for (int i = 0; i < xs.size(); i++) if (!maskedEqual(xs.get(i), ys.get(i))) return false;
        return true;
      }
      if (x instanceof Map<?, ?> xm && y instanceof Map<?, ?> ym) {
        if (xm.size() != ym.size()) return false;
        for (var entry : xm.entrySet()) {
          Object key = Values.key(ym, entry.getKey());
          if (key == null || !maskedEqual(entry.getValue(), Values.present(ym, key))) return false;
        }
        return true;
      }
      if (x instanceof Value xv && y instanceof Value yv) return source.equal(xv, yv);
      return Values.equal(x, y);
    }
  }

  // No host Message, reflection or resource lookup is retained on the evaluation path.
  private static final class Projected {
    private final Masked type;
    private final Value value;

    private Projected(Masked type, Value value) {
      this.type = type;
      this.value = value;
    }

    @Override
    // NullAway: Masked.equal rejects a null operand through its instanceof-based accepts check.
    @SuppressWarnings("NullAway")
    public boolean equals(@Nullable Object other) {
      return type.equal(this, other);
    }

    @Override
    public int hashCode() {
      // CEL numeric equality crosses Java numeric classes, so a type-only hash is consistent.
      return System.identityHashCode(type);
    }
  }

  public Value snapshot(Message message) {
    if (message.getDescriptorForType() != descriptor)
      throw Values.error(
          CelException.Code.INVALID_ARGUMENT, "Protobuf descriptor differs from adapter");
    try {
      return new Value(this, plan.decode(wire(message.toByteArray(), true, 0)));
    } catch (ContractViolation e) {
      throw Values.error(CelException.Code.RESOURCE_EXHAUSTED, String.valueOf(e.getMessage()));
    }
  }

  /** Ingest and apply CEL's automatic protobuf well-known type mapping. */
  public Object input(Message message) {
    return canonical(snapshot(message));
  }

  private Object canonical(Value value) {
    ObjectType builtin = WELL_KNOWN.get(name());
    if (builtin == null) return value;
    var values = new LinkedHashMap<String, Object>();
    for (FieldDescriptor f : descriptor.getFields())
      if (has(value, f.getName())) values.put(f.getName(), get(value, f.getName()));
    Object result = builtin.construct(values);
    if (result instanceof WellKnownTypes.Any any) {
      String type = any.typeUrl().substring(any.typeUrl().lastIndexOf('/') + 1);
      for (ProtobufType candidate : graph.values())
        if (candidate.name().equals(type))
          return candidate.canonical((Value) candidate.decode(any.bytes()));
      throw Values.error(CelException.Code.INVALID_ARGUMENT, "Any type is not registered: " + type);
    }
    return result;
  }

  @Override
  public String name() {
    return descriptor.getFullName();
  }

  @Override
  public Map<String, CelType> fields() {
    return fields;
  }

  @Override
  public Map<String, CelType> extensions() {
    return extensionTypes;
  }

  @Override
  public boolean accepts(Object value) {
    return value instanceof Value v && v.type.descriptor == descriptor;
  }

  @Override
  public @Nullable FieldPlan prepareField(String name, ObjectType[] runtimeTypes) {
    // Custom adapters may overlap protobuf values or have observable accepts/get callbacks.
    for (ObjectType type : runtimeTypes) if (!(type instanceof ProtobufType)) return null;
    FieldDescriptor field = descriptors.get(name);
    if (field == null || field.isExtension()) return null;
    if (!field.isRepeated() && field.getJavaType() == FieldDescriptor.JavaType.MESSAGE) {
      Descriptor nested = field.getMessageType();
      // These exact standard descriptors establish the scalar storage and ordinal contract.
      String wrapper =
          nested == BoolValue.getDescriptor()
              ? "BoolValue"
              : nested == Int32Value.getDescriptor()
                  ? "Int32Value"
                  : nested == Int64Value.getDescriptor()
                      ? "Int64Value"
                      : nested == FloatValue.getDescriptor()
                          ? "FloatValue"
                          : nested == DoubleValue.getDescriptor()
                              ? "DoubleValue"
                              : nested == StringValue.getDescriptor() ? "StringValue" : null;
      if (wrapper != null
          || nested == Timestamp.getDescriptor()
          || nested == Duration.getDescriptor())
        return new MappedField(this, ordinal(field), wrapper, nested == Duration.getDescriptor());
    }
    if (field.isMapField()) {
      ProtobufType entry = type(field.getMessageType());
      FieldDescriptor key = field.getMessageType().findFieldByNumber(1);
      FieldDescriptor value = field.getMessageType().findFieldByNumber(2);
      if (!canonicalScalar(key) || !preparedValue(value)) return null;
      return new PreparedField(
          this,
          ordinal(field),
          false,
          null,
          new MapField(entry.ordinal(key), entry.ordinal(value), nestedType(value)));
    }
    if (!preparedValue(field)) return null;
    return new PreparedField(this, ordinal(field), field.isRepeated(), nestedType(field), null);
  }

  private record MappedField(
      ProtobufType type, int ordinal, @Nullable String wrapper, boolean duration)
      implements FieldPlan {
    @Override
    public ReadNode instantiate() {
      return new MappedRead(this);
    }
  }

  private static final class MappedRead extends FieldPlan.ReadNode {
    private final MappedField field;
    @Child private DataLibrary data = DataLibrary.factory().createDispatched(2);
    @Child private DataLibrary nestedData = DataLibrary.factory().createDispatched(2);

    MappedRead(MappedField field) {
      this.field = field;
    }

    @Override
    boolean accepts(Object value) {
      return value instanceof Value v && v.type == field.type;
    }

    @Override
    Object read(Object value) {
      Object nested = data.read(((Value) value).row, field.ordinal);
      if (field.wrapper != null) {
        if (nested == Missing.INSTANCE) return CelNull.INSTANCE;
        return mappedWrapper(field.wrapper, nestedData.read((ProtoRow) nested, 0));
      }
      if (nested == Missing.INSTANCE) return WellKnownTypes.time(0, 0, field.duration);
      return WellKnownTypes.time(
          (Long) nestedData.read((ProtoRow) nested, 0),
          (Long) nestedData.read((ProtoRow) nested, 1),
          field.duration);
    }

    @Override
    boolean has(Object value) {
      return ((Value) value).row.has(field.ordinal);
    }
  }

  @com.oracle.truffle.api.CompilerDirectives.TruffleBoundary
  private static Object mappedWrapper(String wrapper, Object value) {
    return WellKnownTypes.wrapperValue(wrapper, value);
  }

  private static boolean canonicalScalar(FieldDescriptor field) {
    return switch (field.getType()) {
      case INT32, INT64, SINT32, SINT64, SFIXED32, SFIXED64, FLOAT, DOUBLE, BOOL, STRING -> true;
      default -> false;
    };
  }

  private boolean preparedValue(FieldDescriptor field) {
    return canonicalScalar(field) || nestedType(field) != null;
  }

  private @Nullable ProtobufType nestedType(FieldDescriptor field) {
    if (field.getJavaType() != FieldDescriptor.JavaType.MESSAGE
        || WELL_KNOWN.containsKey(field.getMessageType().getFullName())) return null;
    return graph.get(field.getMessageType());
  }

  /** The adapter for a descriptor reachable from this message; the graph holds every one. */
  private ProtobufType type(Descriptor descriptor) {
    return Objects.requireNonNull(graph.get(descriptor), descriptor.getFullName());
  }

  /** The row ordinal of one of this message's fields; every field has one. */
  private int ordinal(FieldDescriptor field) {
    return Objects.requireNonNull(ordinals.get(field), field.getFullName());
  }

  private record MapField(int keyOrdinal, int valueOrdinal, @Nullable ProtobufType nested) {}

  private record PreparedField(
      ProtobufType type,
      int ordinal,
      boolean repeated,
      @Nullable ProtobufType nested,
      @Nullable MapField map)
      implements FieldPlan {
    @Override
    public ReadNode instantiate() {
      return new PreparedRead(this);
    }
  }

  private static final class PreparedRead extends FieldPlan.ReadNode {
    private final PreparedField field;
    @Child private DataLibrary data = DataLibrary.factory().createDispatched(2);

    PreparedRead(PreparedField field) {
      this.field = field;
    }

    @Override
    boolean accepts(Object value) {
      // Value construction guarantees this adapter's exact plan; descriptor identity is weaker.
      return value instanceof Value v && v.type == field.type;
    }

    @Override
    Object read(Object value) {
      Object result = data.read(((Value) value).row, field.ordinal);
      if (field.map != null) return readMap((DataArray) result, field.map);
      if (field.repeated) {
        DataArray entries = (DataArray) result;
        return field.nested == null
            ? Values.scalarRange(entries)
            : readMessages(entries, field.nested);
      }
      return field.nested == null ? result : message(result, field.nested);
    }

    @Override
    boolean has(Object value) {
      return ((Value) value).row.has(field.ordinal);
    }
  }

  private static Object message(Object value, ProtobufType type) {
    return value == Missing.INSTANCE ? defaultMessage(type) : new Value(type, (ProtoRow) value);
  }

  @com.oracle.truffle.api.CompilerDirectives.TruffleBoundary
  private static Object defaultMessage(ProtobufType type) {
    // Preserve lazy required-field validation: preparing an unused access must not fail.
    return new Value(type, type.plan.newBuilder().build());
  }

  @com.oracle.truffle.api.CompilerDirectives.TruffleBoundary
  private static Object readMessages(DataArray entries, ProtobufType type) {
    Object[] values = new Object[entries.size()];
    for (int i = 0; i < values.length; i++) values[i] = message(entries.get(i), type);
    return Values.ownedList(values);
  }

  @com.oracle.truffle.api.CompilerDirectives.TruffleBoundary
  private static Object readMap(DataArray entries, MapField field) {
    var values = new LinkedHashMap<Object, Object>();
    for (int i = 0; i < entries.size(); i++) {
      ProtoRow entry = (ProtoRow) entries.get(i);
      Object value = entry.get(field.valueOrdinal);
      values.put(
          entry.get(field.keyOrdinal), field.nested == null ? value : message(value, field.nested));
    }
    // Count unique keys after protobuf's last-value-wins mapping, as generic normalization does.
    return Values.ownedMap(values);
  }

  @Override
  public boolean isZero(Object value) {
    Value v = (Value) value;
    if (v.type.descriptor != descriptor) return false;
    // Export synthesizes map-entry defaults and normalizes MessageSet unknowns.
    if (descriptor.getOptions().getMapEntry() || descriptor.getOptions().getMessageSetWireFormat())
      return v.message().equals(DynamicMessage.getDefaultInstance(descriptor));
    ProtoRow row = v.row;
    for (int i = 0; i < row.plan().size(); i++) if (row.has(i)) return false;
    // No declared field is present. Any preserved unknown field makes the message non-default.
    return row.unknownFieldBytes().length == 0;
  }

  @Override
  public boolean equal(Object a, @Nullable Object b) {
    Value left = (Value) a;
    if (!(b instanceof Value right) || left.type.descriptor != right.type.descriptor) return false;
    // Interpret both sides under one operand-order-independent registry so a sibling adapter's
    // extension decodes the same way on each side, whichever operand is on the left. NaN checks
    // then see every extension either adapter decodes, keeping CEL's NaN != NaN rule symmetric.
    ExtensionRegistry registry = comparisonRegistry(left.type, right.type);
    return messageEqual(Value.parseUnder(left, registry), Value.parseUnder(right, registry));
  }

  private static ExtensionRegistry registry(Collection<FieldDescriptor> extensions) {
    ExtensionRegistry registry = ExtensionRegistry.newInstance();
    for (FieldDescriptor extension : extensions) {
      if (extension.getJavaType() == FieldDescriptor.JavaType.MESSAGE)
        registry.add(extension, DynamicMessage.getDefaultInstance(extension.getMessageType()));
      else registry.add(extension);
    }
    return registry;
  }

  /**
   * The registry for comparing values produced by {@code x} and {@code y}: the union of both
   * adapters' extensions, which is independent of operand order. An extension known to only one
   * adapter is decoded for both operands. A field number that the two adapters bind to different
   * extensions is left undecoded (compared as opaque wire content), so neither interpretation wins
   * by operand order.
   */
  private static ExtensionRegistry comparisonRegistry(ProtobufType x, ProtobufType y) {
    if (x.extensions.equals(y.extensions)) return x.registry;
    var byNumber = new LinkedHashMap<List<Object>, FieldDescriptor>();
    var contested = new HashSet<List<Object>>();
    for (List<FieldDescriptor> extensions : List.of(x.extensions, y.extensions))
      for (FieldDescriptor extension : extensions) {
        var key = List.<Object>of(extension.getContainingType(), extension.getNumber());
        FieldDescriptor prior = byNumber.putIfAbsent(key, extension);
        if (prior != null && prior != extension) contested.add(key);
      }
    byNumber.keySet().removeAll(contested);
    return registry(byNumber.values());
  }

  // Java protobuf equality distinguishes signed zeros and equates NaNs. CEL requires IEEE
  // comparisons even for fields nested in the same message instance.
  private static boolean messageEqual(Message left, Message right) {
    if (!left.getUnknownFields().equals(right.getUnknownFields())) return false;
    var x = left.getAllFields();
    var y = right.getAllFields();
    if (!x.keySet().equals(y.keySet())) return false;
    for (var entry : x.entrySet()) {
      FieldDescriptor field = entry.getKey();
      Object a = entry.getValue();
      Object b = Values.present(y, field);
      if (field.isMapField()) {
        var first = mapEntries(field, a);
        var second = mapEntries(field, b);
        if (!first.keySet().equals(second.keySet())) return false;
        for (var item : first.entrySet())
          if (!fieldEqual(item.getValue(), Values.present(second, item.getKey()))) return false;
      } else if (field.isRepeated()) {
        List<?> first = (List<?>) a;
        List<?> second = (List<?>) b;
        if (first.size() != second.size()) return false;
        for (int i = 0; i < first.size(); i++)
          if (!fieldEqual(first.get(i), second.get(i))) return false;
      } else if (!fieldEqual(a, b)) return false;
    }
    return true;
  }

  private static Map<Object, Object> mapEntries(FieldDescriptor field, Object entries) {
    var key = field.getMessageType().findFieldByNumber(1);
    var value = field.getMessageType().findFieldByNumber(2);
    var result = new HashMap<Object, Object>();
    for (Object element : (List<?>) entries) {
      Message entry = (Message) element;
      result.put(entry.getField(key), entry.getField(value));
    }
    return result;
  }

  // Both values originate from the same descriptor, including nested messages.
  private static boolean fieldEqual(Object left, Object right) {
    if (left instanceof Double d) return d.doubleValue() == (double) right;
    if (left instanceof Float f) return f.floatValue() == (float) right;
    if (left instanceof Message message) return messageEqual(message, (Message) right);
    return left.equals(right);
  }

  private FieldDescriptor field(String name) {
    FieldDescriptor f = descriptors.get(name);
    if (f == null) throw Values.error(CelException.Code.NO_SUCH_KEY, name);
    return f;
  }

  @Override
  public boolean has(Object value, String name) {
    Value v = (Value) value;
    if (v.type != this) return v.type.has(v, name);
    FieldDescriptor f = field(name);
    return v.row().has(ordinal(f));
  }

  /** Ingest a row produced by this type's plan and apply CEL well-known mappings. */
  public Object input(ProtoRow row) {
    if (row.plan() != plan)
      throw Values.error(CelException.Code.INVALID_ARGUMENT, "Protobuf plan differs from adapter");
    return canonical(new Value(this, row));
  }

  @Override
  public Object get(Object value, String name) {
    Value v = (Value) value;
    if (v.type != this) return v.type.get(v, name);
    FieldDescriptor f = field(name);
    Object nativeValue = DataLibrary.factory().getUncached().read(v.row(), ordinal(f));
    if (nativeValue == Missing.INSTANCE) {
      String nestedName = f.getMessageType().getFullName();
      if (((nestedName.endsWith("Value") && !nestedName.equals("google.protobuf.ListValue"))
              || nestedName.equals("google.protobuf.Any"))
          && WELL_KNOWN.containsKey(nestedName)) return CelNull.INSTANCE;
      ProtobufType nested = type(f.getMessageType());
      return nested.canonical(new Value(nested, nested.plan.newBuilder().build()));
    }
    if (f.isMapField()) {
      var result = new LinkedHashMap<Object, Object>();
      FieldDescriptor key = f.getMessageType().findFieldByNumber(1);
      FieldDescriptor val = f.getMessageType().findFieldByNumber(2);
      DataArray entries = (DataArray) nativeValue;
      ProtobufType entryType = type(f.getMessageType());
      for (int i = 0; i < entries.size(); i++) {
        Value item = new Value(entryType, (ProtoRow) entries.get(i));
        result.put(entryType.get(item, key.getName()), entryType.get(item, val.getName()));
      }
      return Collections.unmodifiableMap(result);
    }
    if (f.isRepeated()) {
      var result = new ArrayList<Object>();
      DataArray entries = (DataArray) nativeValue;
      for (int i = 0; i < entries.size(); i++) result.add(scalar(entries.get(i), f));
      return List.copyOf(result);
    }
    return scalar(nativeValue, f);
  }

  private Object scalar(Object value, FieldDescriptor f) {
    return switch (f.getType()) {
      case UINT32, FIXED32 -> new UInt((Long) value);
      case UINT64, FIXED64 ->
          new UInt(((ExactNumber) value).decimal().toBigIntegerExact().longValue());
      case BYTES -> {
        DataArray array = (DataArray) value;
        byte[] bytes = new byte[(int) array.size()];
        for (int i = 0; i < bytes.length; i++) bytes[i] = (byte) (long) (Long) array.get(i);
        yield new Bytes(bytes);
      }
      case ENUM ->
          f.getEnumType().getFullName().equals("google.protobuf.NullValue")
              ? CelNull.INSTANCE
              : value;
      case MESSAGE, GROUP -> {
        ProtobufType nested = type(f.getMessageType());
        yield nested.canonical(new Value(nested, (ProtoRow) value));
      }
      default -> Values.in(value);
    };
  }

  @Override
  public Object construct(Map<String, Object> values) {
    try {
      var builder = plan.newBuilder();
      var oneofs = new HashSet<OneofDescriptor>();
      for (var entry : values.entrySet()) {
        FieldDescriptor f = field(entry.getKey());
        // Normalize bare Java null to CelNull.INSTANCE so every field-kind branch applies the
        // same null handling as the guest evaluator (which unwraps host null to CelNull.INSTANCE).
        // Otherwise scalar unboxing, map entrySet and repeated DataArray construction dereference
        // the null and escape as a raw NullPointerException past the catch list below.
        Object value = entry.getValue() == null ? CelNull.INSTANCE : entry.getValue();
        if (value == CelNull.INSTANCE && !f.isRepeated() && nullableMessage(f)) continue;
        if (f.getContainingOneof() != null && !oneofs.add(f.getContainingOneof()))
          throw Stackless.illegalArgument("Multiple oneof fields");
        if (f.isMapField()) {
          var entries = new ArrayList<Object>();
          for (var item : ((Map<?, ?>) value).entrySet()) {
            Descriptor d = f.getMessageType();
            Object entryValue = item.getValue() == null ? CelNull.INSTANCE : item.getValue();
            if (entryValue == CelNull.INSTANCE && nullableMessage(d.findFieldByNumber(2))) continue;
            ProtobufType entryType = type(d);
            entries.add(
                ((Value)
                        entryType.construct(
                            Map.of(
                                d.findFieldByNumber(1).getName(),
                                item.getKey(),
                                d.findFieldByNumber(2).getName(),
                                entryValue)))
                    .row());
          }
          builder.set(ordinal(f), new DataArray(entries.toArray()));
        } else if (f.isRepeated()) {
          var entries = new ArrayList<Object>();
          for (Object item : (List<?>) value) {
            if (item == null) item = CelNull.INSTANCE;
            if (item != CelNull.INSTANCE || !nullableMessage(f)) entries.add(toProto(item, f));
          }
          builder.set(ordinal(f), new DataArray(entries.toArray()));
        } else builder.set(ordinal(f), toProto(value, f));
      }
      return new Value(this, builder.build());
    } catch (CelException e) {
      // Nested well-known constructors and range checks already carry their category.
      throw e;
    } catch (ArithmeticException unused) {
      // CEL errors are stackless values and deliberately keep no host cause.
      throw Values.error(CelException.Code.OVERFLOW, "Protobuf field overflow");
    } catch (IllegalArgumentException | IllegalStateException | ClassCastException e) {
      throw Values.error(
          CelException.Code.INVALID_ARGUMENT, "Invalid protobuf construction: " + e.getMessage());
    } catch (NullPointerException e) {
      // Defensive backstop: a bare Java null that slipped past normalization at a cast/deref
      // site (well-known messageValue, Map.of keys, etc.) surfaces as INVALID_ARGUMENT, not a
      // raw host crash — consistent with the sibling DataType/PojoType null-handling contract.
      throw Values.error(
          CelException.Code.INVALID_ARGUMENT, "Invalid protobuf construction: " + e.getMessage());
    }
  }

  private static boolean nullableMessage(FieldDescriptor f) {
    return f.getJavaType() == FieldDescriptor.JavaType.MESSAGE
        && !Set.of(
                "google.protobuf.Value",
                "google.protobuf.Any",
                "google.protobuf.Struct",
                "google.protobuf.ListValue")
            .contains(f.getMessageType().getFullName());
  }

  private Object toProto(Object value, FieldDescriptor f) {
    return switch (f.getJavaType()) {
      case INT ->
          f.getType() == FieldDescriptor.Type.UINT32 || f.getType() == FieldDescriptor.Type.FIXED32
              ? Integer.toUnsignedLong(unsigned32((UInt) value))
              : (long) Math.toIntExact((Long) value);
      case LONG ->
          f.getType() == FieldDescriptor.Type.UINT64 || f.getType() == FieldDescriptor.Type.FIXED64
              ? new ExactNumber(new java.math.BigDecimal(((UInt) value).toBigInteger()))
              : (Long) value;
      case FLOAT -> (double) ((Double) value).floatValue();
      case DOUBLE -> (Double) value;
      case BOOLEAN -> (Boolean) value;
      case STRING -> (String) value;
      case BYTE_STRING -> DataArray.copyOfBytes(((Bytes) value).toByteArray());
      case ENUM ->
          (long)
              Math.toIntExact(
                  value == CelNull.INSTANCE
                          && f.getEnumType().getFullName().equals("google.protobuf.NullValue")
                      ? 0L
                      : (Long) value);
      case MESSAGE -> messageValue(value, f.getMessageType());
    };
  }

  private ProtoRow messageValue(Object value, Descriptor descriptor) {
    String name = descriptor.getFullName();
    ProtobufType nested = type(descriptor);
    if (value instanceof Value v && v.type.descriptor == descriptor)
      return v.row().plan() == nested.plan
          ? v.row()
          : nested.plan.decode(nested.wire(v.toBytes().toByteArray(), true, 0));
    Map<String, Object> fields;
    switch (name) {
      case "google.protobuf.Timestamp" -> {
        var time = (java.time.Instant) value;
        fields = Map.of("seconds", time.getEpochSecond(), "nanos", (long) time.getNano());
      }
      case "google.protobuf.Duration" -> {
        var time = (java.time.Duration) value;
        long seconds = time.getSeconds();
        long nanos = time.getNano();
        if (seconds < 0 && nanos != 0) {
          seconds++;
          nanos -= 1_000_000_000;
        }
        fields = Map.of("seconds", seconds, "nanos", nanos);
      }
      case "google.protobuf.Struct" -> fields = Map.of("fields", value);
      case "google.protobuf.ListValue" -> fields = Map.of("values", value);
      case "google.protobuf.Value" -> {
        if (value instanceof Bytes bytes)
          value = Base64.getEncoder().encodeToString(bytes.toByteArray());
        else if (value instanceof java.time.Instant time) value = time.toString();
        else if (value instanceof java.time.Duration time) value = Functions.durationString(time);
        else if (value instanceof Long number
            && (number < -9007199254740991L || number > 9007199254740991L))
          value = number.toString();
        else if (value instanceof UInt number
            && Long.compareUnsigned(number.bits(), 9007199254740991L) > 0)
          value = number.toString();
        String field =
            value == CelNull.INSTANCE
                ? "null_value"
                : value instanceof Boolean
                    ? "bool_value"
                    : value instanceof String
                        ? "string_value"
                        : value instanceof List<?>
                            ? "list_value"
                            : value instanceof Map<?, ?> ? "struct_value" : "number_value";
        Object mapped = value == CelNull.INSTANCE ? 0L : value;
        if (field.equals("number_value"))
          mapped =
              value instanceof UInt u
                  ? u.toBigInteger().doubleValue()
                  : ((Number) value).doubleValue();
        fields = Map.of(field, mapped);
      }
      case "google.protobuf.Any" -> {
        Value message;
        if (value instanceof Value v) message = v;
        else {
          String payload =
              value instanceof Long
                  ? "Int64Value"
                  : value instanceof UInt
                      ? "UInt64Value"
                      : value instanceof Double
                          ? "DoubleValue"
                          : value instanceof Boolean
                              ? "BoolValue"
                              : value instanceof String
                                  ? "StringValue"
                                  : value instanceof Bytes
                                      ? "BytesValue"
                                      : value instanceof java.time.Instant
                                          ? "Timestamp"
                                          : value instanceof java.time.Duration
                                              ? "Duration"
                                              : value instanceof List<?>
                                                  ? "ListValue"
                                                  : value instanceof Map<?, ?> ? "Struct" : "Value";
          ProtobufType payloadType =
              graph.values().stream()
                  .filter(t -> t.name().equals("google.protobuf." + payload))
                  .findFirst()
                  .orElseThrow();
          message = new Value(payloadType, payloadType.messageValue(value, payloadType.descriptor));
        }
        fields =
            Map.of(
                "type_url",
                "type.googleapis.com/" + message.type.name(),
                "value",
                message.toBytes());
      }
      case "google.protobuf.Empty" -> fields = Map.of();
      case "google.protobuf.FieldMask" ->
          fields = Map.of("paths", List.of(((String) value).split(",")));
      default -> {
        if (!WELL_KNOWN.containsKey(name))
          throw Stackless.illegalArgument("Expected protobuf " + name);
        fields = Map.of("value", value);
      }
    }
    return ((Value) nested.construct(fields)).row();
  }

  private static int unsigned32(UInt value) {
    if (Long.compareUnsigned(value.bits(), 0xffffffffL) > 0)
      throw Values.error(CelException.Code.OVERFLOW, "uint32 overflow");
    return (int) value.bits();
  }

  @Override
  public Object decode(Bytes bytes) {
    try {
      // Bytes already owns its immutable input. Both normalization and the native codec
      // only read it, and the decoded row owns its strings, bytes and unknown fields.
      return new Value(this, plan.decode(wire(bytes.arrayForRead(), true, 0)));
    } catch (ContractViolation unused) {
      // CEL errors are stackless values and deliberately keep no host cause.
      throw Values.error(CelException.Code.INVALID_ARGUMENT, "Invalid protobuf bytes");
    }
  }

  // Resolve this once from the explicit descriptor graph, including registered extension edges.
  // Cycles are legal; unknown payloads and Any.value bytes are not traversable schema edges.
  private static boolean reachesMessageSet(Descriptor root, List<FieldDescriptor> extensions) {
    var visited = new HashSet<Descriptor>();
    var pending = new ArrayDeque<Descriptor>();
    pending.add(root);
    while (!pending.isEmpty()) {
      Descriptor descriptor = pending.removeFirst();
      if (!visited.add(descriptor)) continue;
      if (descriptor.getOptions().getMessageSetWireFormat()) return true;
      for (FieldDescriptor field : descriptor.getFields())
        if (field.getJavaType() == FieldDescriptor.JavaType.MESSAGE)
          pending.add(field.getMessageType());
      for (FieldDescriptor extension : extensions)
        if (extension.getContainingType() == descriptor
            && extension.getJavaType() == FieldDescriptor.JavaType.MESSAGE)
          pending.add(extension.getMessageType());
    }
    return false;
  }

  // MessageSet is normalized to ordinary length-delimited extension fields for native storage.
  // Recurse through registered messages so nested MessageSets use the same bounded codec.
  private byte[] wire(byte[] bytes, boolean ingest, int depth) {
    if (depth > 100 || bytes.length > 8 * 1024 * 1024)
      throw new ContractViolation("Protobuf wire budget exceeded");
    if (!normalizeWire) return bytes;
    try {
      var input = CodedInputStream.newInstance(bytes);
      var buffer = new java.io.ByteArrayOutputStream();
      var output = CodedOutputStream.newInstance(buffer);
      boolean messageSet = descriptor.getOptions().getMessageSetWireFormat();
      int tag;
      while ((tag = input.readTag()) != 0) {
        int number = tag >>> 3;
        int kind = tag & 7;
        if (messageSet && ingest && tag == 11) {
          int typeId = 0;
          ByteString payload = ByteString.EMPTY;
          int itemTag;
          while ((itemTag = input.readTag()) != 12) {
            if (itemTag == 0) throw invalidWire("Unterminated MessageSet item");
            if (itemTag == 16) typeId = input.readUInt32();
            else if (itemTag == 26) payload = input.readBytes();
            else {
              // The pinned reader rejects end-group tags outside readGroup.
              boolean unused = input.skipField(itemTag);
            }
          }
          if (typeId <= 0 || typeId > 536870911) throw invalidWire("Invalid MessageSet type id");
          output.writeByteArray(typeId, nestedWire(typeId, payload.toByteArray(), true, depth));
        } else if (kind == 2) {
          byte[] payload = nestedWire(number, input.readByteArray(), ingest, depth);
          if (messageSet && !ingest) {
            output.writeTag(1, 3);
            output.writeUInt32(2, number);
            output.writeByteArray(3, payload);
            output.writeTag(1, 4);
          } else output.writeByteArray(number, payload);
        } else if (kind == 3 && groupType(number) != null) {
          ProtobufType groupType = Objects.requireNonNull(groupType(number));
          var group = UnknownFieldSet.newBuilder();
          input.readGroup(number, group, ExtensionRegistryLite.getEmptyRegistry());
          byte[] payload = groupType.wire(group.build().toByteArray(), ingest, depth + 1);
          output.writeTag(number, 3);
          output.writeRawBytes(payload);
          output.writeTag(number, 4);
        } else {
          // Preserve unknown scalars and groups, including their wire field numbers.
          var unknown = UnknownFieldSet.newBuilder();
          // End-group tags at this level are rejected by the pinned reader itself.
          boolean unused = unknown.mergeFieldFrom(tag, input);
          unknown.build().writeTo(output);
        }
      }
      output.flush();
      return buffer.toByteArray();
    } catch (java.io.IOException e) {
      throw invalidWire(String.valueOf(e.getMessage()));
    }
  }

  /** Corrupt wire input; malformed MessageSet framing reports like a codec failure. */
  private static ContractViolation invalidWire(String detail) {
    return new ContractViolation("Invalid protobuf wire data: " + detail);
  }

  private @Nullable ProtobufType groupType(int number) {
    for (FieldDescriptor field : descriptors.values())
      if (field.getNumber() == number && field.getType() == FieldDescriptor.Type.GROUP)
        return graph.get(field.getMessageType());
    return null;
  }

  private byte[] nestedWire(int number, byte[] bytes, boolean ingest, int depth) {
    for (FieldDescriptor field : descriptors.values())
      if (field.getNumber() == number && field.getType() == FieldDescriptor.Type.MESSAGE)
        return type(field.getMessageType()).wire(bytes, ingest, depth + 1);
    return bytes;
  }

  private static CelType type(FieldDescriptor f) {
    if (f.isMapField())
      return CelType.map(
          type(f.getMessageType().findFieldByNumber(1)),
          type(f.getMessageType().findFieldByNumber(2)));
    CelType scalar =
        switch (f.getType()) {
          case UINT32, UINT64, FIXED32, FIXED64 -> CelType.UINT;
          case INT32, INT64, SINT32, SINT64, SFIXED32, SFIXED64 -> CelType.INT;
          case ENUM ->
              f.getEnumType().getFullName().equals("google.protobuf.NullValue")
                  ? CelType.NULL
                  : CelType.INT;
          case FLOAT, DOUBLE -> CelType.DOUBLE;
          case BOOL -> CelType.BOOL;
          case STRING -> CelType.STRING;
          case BYTES -> CelType.BYTES;
          case MESSAGE, GROUP -> {
            String name = f.getMessageType().getFullName();
            CelType mapped = WellKnownTypes.mapped(name);
            yield name.startsWith("google.protobuf.")
                    && name.endsWith("Value")
                    && !Set.of("google.protobuf.Value", "google.protobuf.ListValue").contains(name)
                ? CelType.wrapper(mapped)
                : mapped;
          }
        };
    return f.isRepeated() ? CelType.list(scalar) : scalar;
  }
}
