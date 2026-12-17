package dev.trufflecel;

import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.math.BigDecimal;
import java.math.BigInteger;
import dev.elide.truffledata.DataArray;
import org.jspecify.annotations.Nullable;

final class Values {
  private Values() {}

  /**
   * Maximum value nesting depth traversed by {@link #out}, {@link #equal} and {@link #equalDeep}
   * before the evaluation reports {@link CelException.Code#RESOURCE_EXHAUSTED}. Guest-built values
   * can nest arbitrarily deep (a comprehension whose loop step wraps the accumulator in list
   * literals), and host stack overflow otherwise escapes the API as a raw {@link
   * StackOverflowError}. Source-level literals and host-supplied data are bounded by the
   * parser/import/ingestion depth limits, so this threshold stays well above the legitimate maximum
   * (512) while comfortably below the default-thread-stack overflow depth.
   */
  static final int VALUES_DEPTH_LIMIT = 1000;

  @com.oracle.truffle.api.CompilerDirectives.TruffleBoundary
  static Object in(@Nullable Object v) {
    // Canonical scalar inputs have no nested data to count or snapshot.
    if (v instanceof Long || v instanceof Boolean || v instanceof String || v instanceof Double)
      return v;
    // Already-canonical owned containers were charged when built or ingested; pass them through.
    if (v instanceof Owned) return v;
    return in(v, 0, new int[] {1_000_000});
  }

  private static Object in(@Nullable Object v, int depth, int[] remaining) {
    if (v instanceof Owned) return v;
    if (depth > 100 || --remaining[0] < 0)
      throw error(CelException.Code.RESOURCE_EXHAUSTED, "host data limit exceeded");
    if (v instanceof OptionalValue o) {
      if (!o.present()) return o;
      Object normalized = in(o.value(), depth + 1, remaining);
      @SuppressWarnings("ReferenceEquality") // in returns its argument when already canonical
      boolean unchanged = normalized == o.value();
      return unchanged ? o : OptionalValue.of(normalized);
    }
    if (v == null) return CelNull.INSTANCE;
    if (v instanceof Byte || v instanceof Short || v instanceof Integer)
      return ((Number) v).longValue();
    if (v instanceof Float f) return f.doubleValue();
    if (v instanceof byte[] b) return new Bytes(b);
    if (v instanceof Map<?, ?> m) {
      // Host size is only a bounded allocation hint; traversal enforces the actual node budget.
      int size = Math.clamp(m.size(), 0, 1024);
      OwnedMap snapshot = new OwnedMap(m, size, depth, remaining);
      // Carry the cross-numeric read index whether the snapshot used its fast path or fell back;
      // the fallback LinkedHashMap holds all entries, while the index spans every numeric key.
      // mayHoldDoubleKeys records whether the host stored finite Double keys (absent from the
      // Long/UInt index) so Values.key falls back to the scan for an integer lookup against them.
      Map<Object, Object> storage = snapshot.fallback != null ? snapshot.fallback : snapshot;
      return ownedMapView(storage, snapshot.numericKeys, snapshot.mayHoldDoubleKeys);
    }
    if (v instanceof List<?> values) {
      int size = values.size();
      if (size == 0) return List.of();
      if (size > remaining[0])
        throw error(CelException.Code.RESOURCE_EXHAUSTED, "host data limit exceeded");
      Object[] snapshot = values.toArray();
      for (int i = 0; i < snapshot.length; i++) snapshot[i] = in(snapshot[i], depth + 1, remaining);
      return new OwnedList(snapshot);
    }
    if (v instanceof Iterable<?> values) {
      var r = new ArrayList<Object>();
      values.forEach(value -> r.add(in(value, depth + 1, remaining)));
      return List.copyOf(r);
    }
    if (v instanceof int[] arr) return primitiveList(arr.length, i -> (long) arr[i], remaining);
    if (v instanceof long[] arr) return primitiveList(arr.length, i -> arr[i], remaining);
    if (v instanceof short[] arr) return primitiveList(arr.length, i -> (long) arr[i], remaining);
    if (v instanceof boolean[] arr) return primitiveList(arr.length, i -> arr[i], remaining);
    if (v instanceof float[] arr) return primitiveList(arr.length, i -> (double) arr[i], remaining);
    if (v instanceof double[] arr) return primitiveList(arr.length, i -> arr[i], remaining);
    if (v instanceof Object[] values) return in(Arrays.asList(values), depth + 1, remaining);
    return v;
  }

  private static OwnedList primitiveList(
      int length, java.util.function.IntFunction<Object> at, int[] remaining) {
    if (length > 1_000_000)
      throw error(CelException.Code.RESOURCE_EXHAUSTED, "host array size limit exceeded");
    if ((remaining[0] -= length) < 0)
      throw error(CelException.Code.RESOURCE_EXHAUSTED, "host data size limit exceeded");
    if (length == 0) return OwnedList.EMPTY;
    Object[] values = new Object[length];
    for (int i = 0; i < length; i++) values[i] = at.apply(i);
    return new OwnedList(values);
  }

  /** Already-canonical immutable container that needs no host-ingestion snapshotting. */
  interface Owned {}

  /**
   * Package-private marker wrapping a payload already converted to host form by {@link #out}; the
   * {@link OptionalValue} canonical constructor unwraps it without re-canonicalizing, so the
   * converted payload survives across the host boundary.
   */
  record Surface(@Nullable Object payload) {}

  /**
   * Read-side cross-numeric key index mirroring the construction-side {@code
   * HostCollections.NumericKeyMap} index, carried by frozen map views so {@link #key} resolves
   * cross-numeric (e.g. {@code Long} vs {@code UInt}) lookups in O(1) instead of linearly scanning
   * {@link Map#keySet}. The index maps the canonical {@link BigInteger} form of a numeric key to
   * the actual stored key object; it covers every {@code Long}/{@code UInt} key the map can hold,
   * so it answers a missing canonical authoritatively without a scan — <em>unless</em> the map may
   * also hold stored finite {@code Double} keys (only reachable via the {@link #in} host-ingestion
   * path, which stores them verbatim without {@link #validKey} validation). Such keys are absent
   * from the {@code Long}/{@code UInt} index but cross-equal to an integer lookup via {@link
   * #equal}, so {@link #key} falls back to the keySet scan when {@link #mayHoldDoubleKeys()} is
   * set.
   */
  interface Lookup {
    boolean hasNumericIndex();

    @Nullable Object numericKey(@Nullable BigInteger canonical);

    /**
     * Whether the map may hold stored finite {@code Double} keys that the {@code Long}/{@code UInt}
     * numeric index does not cover. Only the {@link #in} host-ingestion path can store them (it
     * skips {@link #validKey}, normalizes {@code Float} to {@code Double}, and stores finite {@code
     * Double}s verbatim); guest-built maps validate keys and report {@code false}. When {@code
     * true}, an index miss is not authoritative and {@link #key} scans the key set so an integer
     * lookup can match a stored {@code Double} via mixed-numeric equality.
     */
    boolean mayHoldDoubleKeys();
  }

  /** Compact insertion-ordered snapshots, with bounded hash chains and a collision fallback. */
  private static final class OwnedMap extends AbstractMap<Object, Object> {
    private final Object[] entries;
    // Bucket heads followed by one next-link per entry; zero denotes the end of a chain.
    private final int[] index;
    private final int buckets;
    private int length;
    private @Nullable Map<Object, Object> fallback;
    // Cross-numeric (Long/UInt) read index: canonical BigInteger -> actual stored key, so that
    // Values.key resolves cross-type numeric lookups in O(1) instead of the prior linear keySet
    // scan. Built alongside every put (fast and fallback paths); carried by the frozen
    // OwnedMapView.
    private @Nullable Map<BigInteger, Object> numericKeys;
    // Set when a finite Double key is stored verbatim (only the Values.in host-ingestion path can
    // supply one: it skips validKey and normalizes Float to Double). Such keys are absent from the
    // Long/UInt index but cross-equal to an integer lookup, so Values.key treats an index miss as
    // non-authoritative and falls back to the keySet scan for this snapshot.
    private boolean mayHoldDoubleKeys;

    private OwnedMap(Map<?, ?> source, int size, int depth, int[] remaining) {
      buckets = Math.max(1, Integer.highestOneBit(Math.max(1, size) - 1) << 1);
      entries = new Object[size * 2];
      index = new int[buckets + size];
      source.forEach((key, value) ->
          putNormalized(in(key, depth + 1, remaining), in(value, depth + 1, remaining)));
    }

    private int bucket(Object key) {
      int hash = Objects.hashCode(key);
      return (hash ^ (hash >>> 16)) & (buckets - 1);
    }

    private void putNormalized(Object key, Object value) {
      // Record every Long/UInt key before any dedup/insert branch so the read index is complete
      // across the fast path and the collision fallback. putIfAbsent keeps the first stored key
      // for a canonical value, matching the scan's first-in-iteration-order resolution.
      if (key instanceof Long || key instanceof UInt) {
        if (numericKeys == null) numericKeys = new HashMap<>();
        numericKeys.putIfAbsent(numericCanonical(key), key);
      } else if (key instanceof Double d && Double.isFinite(d)) {
        // Finite Double keys (Floats reach here already normalized to Double) are stored verbatim
        // by the Values.in host-ingestion path; they fall outside the Long/UInt index but an
        // integer lookup can still match them via mixed-numeric equality (equal(3.0, 3) is true),
        // so an index miss is not authoritative for this snapshot.
        mayHoldDoubleKeys = true;
      }
      if (fallback != null) {
        fallback.put(key, value);
        return;
      }
      int bucket = bucket(key);
      int probes = 0;
      for (int link = index[bucket]; link != 0; link = index[buckets + link - 1]) {
        probes++;
        if (Objects.equals(key, entries[(link - 1) * 2])) {
          entries[(link - 1) * 2 + 1] = value;
          return;
        }
      }
      // Keep attacker-chosen hash collisions on the JDK's established map implementation.
      if (probes >= 8 || length * 2 == entries.length) {
        fallback = new LinkedHashMap<>();
        for (int i = 0; i < length; i++) fallback.put(entries[i * 2], entries[i * 2 + 1]);
        fallback.put(key, value);
        return;
      }
      entries[length * 2] = key;
      entries[length * 2 + 1] = value;
      index[buckets + length] = index[bucket];
      index[bucket] = ++length;
    }

    private int find(Object key) {
      for (int link = index[bucket(key)]; link != 0; link = index[buckets + link - 1])
        if (Objects.equals(key, entries[(link - 1) * 2])) return (link - 1) * 2 + 1;
      return -1;
    }

    @Override
    public @Nullable Object get(Object key) {
      int found = find(key);
      return found < 0 ? null : entries[found];
    }

    @Override
    public boolean containsKey(Object key) {
      return find(key) >= 0;
    }

    @Override
    public int size() {
      return length;
    }

    @Override
    public void forEach(java.util.function.BiConsumer<? super Object, ? super Object> consumer) {
      Objects.requireNonNull(consumer);
      for (int i = 0; i < length; i++) consumer.accept(entries[i * 2], entries[i * 2 + 1]);
    }

    @Override
    public Set<Entry<Object, Object>> entrySet() {
      return new AbstractSet<>() {
        @Override
        public int size() {
          return length;
        }

        @Override
        public Iterator<Entry<Object, Object>> iterator() {
          return new Iterator<>() {
            private int cursor;

            @Override
            public boolean hasNext() {
              return cursor < length;
            }

            @Override
            public Entry<Object, Object> next() {
              if (!hasNext()) throw Stackless.noSuchElement();
              int position = cursor++ * 2;
              return new SimpleImmutableEntry<>(entries[position], entries[position + 1]);
            }
          };
        }
      };
    }
  }

  /** Internal read-only iteration may share our owned snapshot; public toArray still copies. */
  static OwnedList listRange(List<?> list) {
    if (list.size() >= 1_000_000)
      throw error(CelException.Code.RESOURCE_EXHAUSTED, "host data limit exceeded");
    return new OwnedList(list.toArray());
  }

  static OwnedList mapRange(Map<?, ?> map) {
    if (map.size() >= 1_000_000)
      throw error(CelException.Code.RESOURCE_EXHAUSTED, "host data limit exceeded");
    return new OwnedList(map.keySet().toArray());
  }

  /** Only a qualified protobuf scalar field may supply already canonical immutable elements. */
  static OwnedList scalarRange(DataArray values) {
    if (values.size() >= 1_000_000)
      throw error(CelException.Code.RESOURCE_EXHAUSTED, "host data limit exceeded");
    return values.size() == 0 ? OwnedList.EMPTY : new OwnedList(values);
  }

  /** Transfer internal, canonical storage; callers must not retain mutable aliases. */
  static OwnedList ownedList(Object[] values) {
    if (values.length >= 1_000_000)
      throw error(CelException.Code.RESOURCE_EXHAUSTED, "host data limit exceeded");
    return values.length == 0 ? OwnedList.EMPTY : new OwnedList(values);
  }

  static Map<?, ?> ownedMap(Map<Object, Object> values) {
    if (values.size() >= 500_000)
      throw error(CelException.Code.RESOURCE_EXHAUSTED, "host data limit exceeded");
    return ownedMapView(values);
  }

  static Map<?, ?> ownedMapView(Map<Object, Object> values) {
    return new OwnedMapView(values);
  }

  /**
   * Variant carrying a pre-built cross-numeric read index (canonical {@link BigInteger} -> actual
   * stored key) from a builder/snapshot, so {@link #key} resolves cross-type {@code Long}/{@code
   * UInt} lookups in O(1) instead of scanning {@link Map#keySet}. The caller guarantees the map
   * holds no stored finite {@code Double} keys (e.g. guest-built maps, which validate keys via
   * {@link #validKey}), so an index miss stays authoritative.
   */
  static Map<?, ?> ownedMapView(
      Map<Object, Object> values, @Nullable Map<BigInteger, Object> numericKeys) {
    return new OwnedMapView(values, numericKeys);
  }

  /**
   * Variant carrying a pre-built cross-numeric read index plus a flag recording whether the
   * snapshot may also hold stored finite {@code Double} keys (only the {@link #in} host-ingestion
   * path can). When {@code mayHoldDoubleKeys} is set, {@link #key} treats an index miss as
   * non-authoritative and falls back to the keySet scan so an integer lookup can still match a
   * stored {@code Double} via mixed-numeric equality.
   */
  static Map<?, ?> ownedMapView(
      Map<Object, Object> values,
      @Nullable Map<BigInteger, Object> numericKeys,
      boolean mayHoldDoubleKeys) {
    return new OwnedMapView(values, numericKeys, mayHoldDoubleKeys);
  }

  /** Owned immutable array or an immutable, canonical protobuf scalar range. */
  static final class OwnedList extends AbstractList<Object> implements RandomAccess, Owned {
    // OwnedList is immutable; the rule counts every AbstractList subclass as a mutable collection.
    @SuppressWarnings("TruffleBuildTimeMutableStatic")
    private static final OwnedList EMPTY = new OwnedList(new Object[0]);

    private final Object storage;
    private final int length;

    private OwnedList(Object storage) {
      this(
          storage, storage instanceof Object[] array ? array.length : ((DataArray) storage).size());
    }

    private OwnedList(Object storage, int length) {
      this.storage = storage;
      this.length = length;
    }

    @Override
    public Object get(int index) {
      Objects.checkIndex(index, length);
      return storage instanceof Object[] values ? values[index] : ((DataArray) storage).get(index);
    }

    @Override
    public int size() {
      return length;
    }

    @Override
    public Object[] toArray() {
      if (storage instanceof Object[] values) return Arrays.copyOf(values, length);
      Object[] copy = new Object[size()];
      for (int i = 0; i < copy.length; i++) copy[i] = get(i);
      return copy;
    }
  }

  /** Unmodifiable view of an already-canonical map snapshot; marked so wrappers pass it through. */
  static final class OwnedMapView extends AbstractMap<Object, Object> implements Owned, Lookup {
    private final Map<Object, Object> delegate;
    // The unmodifiable JDK wrapper enforces mutation rejection (put/remove/clear) from JDK code,
    // avoiding runtime-compilation-blocklist stack walks in our own mutation overrides.
    private final Map<Object, Object> unmodifiable;
    private final Set<Entry<Object, Object>> entries;
    // Cross-numeric read index carried from the builder/snapshot; null means no index is available
    // (e.g. already-canonical protobuf maps), so Values.key keeps the prior scan for that view.
    private final @Nullable Map<BigInteger, Object> numericKeys;
    // Whether the snapshot may also hold stored finite Double keys (only Values.in can store them).
    // When true, an index miss is not authoritative and Values.key scans the key set so an integer
    // lookup can match a stored Double via mixed-numeric equality.
    private final boolean mayHoldDoubleKeys;

    OwnedMapView(Map<Object, Object> delegate) {
      this(delegate, null);
    }

    OwnedMapView(Map<Object, Object> delegate, @Nullable Map<BigInteger, Object> numericKeys) {
      this(delegate, numericKeys, false);
    }

    OwnedMapView(
        Map<Object, Object> delegate,
        @Nullable Map<BigInteger, Object> numericKeys,
        boolean mayHoldDoubleKeys) {
      this.delegate = delegate;
      this.unmodifiable = Collections.unmodifiableMap(delegate);
      this.entries = this.unmodifiable.entrySet();
      this.numericKeys = numericKeys;
      this.mayHoldDoubleKeys = mayHoldDoubleKeys;
    }

    @Override
    public boolean hasNumericIndex() {
      return numericKeys != null;
    }

    @Override
    public @Nullable Object numericKey(@Nullable BigInteger canonical) {
      return numericKeys == null ? null : numericKeys.get(canonical);
    }

    @Override
    public boolean mayHoldDoubleKeys() {
      return mayHoldDoubleKeys;
    }

    @Override
    public @Nullable Object get(Object key) {
      return delegate.get(key);
    }

    @Override
    public boolean containsKey(Object key) {
      return delegate.containsKey(key);
    }

    @Override
    public int size() {
      return delegate.size();
    }

    @Override
    public void forEach(java.util.function.BiConsumer<? super Object, ? super Object> action) {
      delegate.forEach(action);
    }

    @Override
    public Set<Entry<Object, Object>> entrySet() {
      return entries;
    }

    // AbstractMap.remove returns null for absent keys instead of throwing; delegate to the
    // unmodifiable wrapper which always rejects mutation for every key.
    @Override
    public @Nullable Object remove(Object key) {
      return unmodifiable.remove(key);
    }
  }

  /** Evaluation-local output storage. Finishing transfers ownership and resets the builder. */
  static final class ListBuilder extends AbstractList<Object> {
    private static final Object[] EMPTY = new Object[0];
    private Object[] values = EMPTY;
    private int length;

    @Override
    public boolean add(Object value) {
      if (length == values.length) grow();
      values[length++] = value;
      return true;
    }

    @com.oracle.truffle.api.CompilerDirectives.TruffleBoundary
    private void grow() {
      values = Arrays.copyOf(values, values.length == 0 ? 8 : Math.multiplyExact(values.length, 2));
    }

    @Override
    public Object get(int index) {
      return values[Objects.checkIndex(index, length)];
    }

    @Override
    public int size() {
      return length;
    }

    OwnedList finish() {
      var result = length == 0 ? OwnedList.EMPTY : new OwnedList(values, length);
      values = EMPTY;
      length = 0;
      return result;
    }
  }

  @com.oracle.truffle.api.CompilerDirectives.TruffleBoundary
  static @Nullable Object out(Object v) {
    return out(v, 0);
  }

  @com.oracle.truffle.api.CompilerDirectives.TruffleBoundary
  private static @Nullable Object out(Object v, int depth) {
    if (depth > VALUES_DEPTH_LIMIT)
      throw error(CelException.Code.RESOURCE_EXHAUSTED, "value nesting depth limit exceeded");
    if (v == CelNull.INSTANCE) return null;
    if (v instanceof Bytes b) return b.toByteArray();
    if (v instanceof OptionalValue o) {
      if (!o.present()) return o;
      Object payload = o.value();
      Object converted = out(payload, depth + 1);
      @SuppressWarnings("ReferenceEquality") // out returns its argument when no conversion occurs
      boolean unchanged = converted == payload;
      return unchanged ? o : new OptionalValue(true, new Surface(converted));
    }
    if (v instanceof List<?> l) {
      var r = new ArrayList<Object>();
      l.forEach(value -> r.add(out(value, depth + 1)));
      return Collections.unmodifiableList(r);
    }
    if (v instanceof Map<?, ?> m) {
      var r = new LinkedHashMap<Object, Object>();
      m.forEach((k, value) -> r.put(out(k, depth + 1), out(value, depth + 1)));
      return Collections.unmodifiableMap(r);
    }
    return v;
  }

  static CelType type(@Nullable Object v) {
    if (v instanceof Boolean) return CelType.BOOL;
    if (v instanceof Long) return CelType.INT;
    if (v instanceof UInt) return CelType.UINT;
    if (v instanceof Double) return CelType.DOUBLE;
    if (v instanceof String) return CelType.STRING;
    if (v instanceof Bytes) return CelType.BYTES;
    if (v == CelNull.INSTANCE) return CelType.NULL;
    if (v instanceof List<?>) return CelType.of("list");
    if (v instanceof Map<?, ?>) return CelType.of("map");
    if (v instanceof Instant) return CelType.TIMESTAMP;
    if (v instanceof Duration) return CelType.DURATION;
    if (v instanceof CelType) return CelType.TYPE;
    if (v instanceof NetworkValue.Address) return CelType.of("net.IP");
    if (v instanceof NetworkValue.Prefix) return CelType.of("net.CIDR");
    if (v instanceof OptionalValue) return CelType.of("optional_type");
    return CelType.DYN;
  }

  static boolean numeric(Object v) {
    return v instanceof Long || v instanceof UInt || v instanceof Double;
  }

  /**
   * Canonical {@link BigInteger} form of a {@code Long}/{@code UInt} key, or {@code null}
   * otherwise.
   */
  static @Nullable BigInteger numericCanonical(Object key) {
    return key instanceof Long l
        ? BigInteger.valueOf(l)
        : key instanceof UInt u ? u.toBigInteger() : null;
  }

  static BigDecimal decimal(Object v) {
    if (v instanceof Long l) return BigDecimal.valueOf(l);
    if (v instanceof UInt u) return new BigDecimal(u.toBigInteger());
    return new BigDecimal((Double) v);
  }

  @com.oracle.truffle.api.CompilerDirectives.TruffleBoundary
  static boolean equal(Object a, Object b) {
    return equal(a, b, 0);
  }

  @com.oracle.truffle.api.CompilerDirectives.TruffleBoundary
  private static boolean equal(Object a, Object b, int depth) {
    if (depth > VALUES_DEPTH_LIMIT)
      throw error(CelException.Code.RESOURCE_EXHAUSTED, "value nesting depth limit exceeded");
    if (a instanceof OptionalValue x && b instanceof OptionalValue y)
      return x.present() == y.present() && (!x.present() || equal(x.value(), y.value(), depth + 1));
    if (a instanceof Long x && b instanceof Long y) return x.longValue() == y.longValue();
    if (a instanceof UInt x && b instanceof UInt y) return x.bits() == y.bits();
    if (a instanceof Double x && b instanceof Double y) return x.doubleValue() == y.doubleValue();
    if (numeric(a) && numeric(b)) {
      // Double/double equality was handled above; an integer cannot equal a non-finite double.
      // Mixed numeric equality uses the same lossy double basis as ordering (Functions.compare),
      // so `x == y` stays consistent with `x <= y && x >= y` at magnitudes where IEEE-754 rounding
      // collapses distinct integers onto the same double value.
      if (a instanceof Double d && !Double.isFinite(d)) return false;
      if (b instanceof Double d && !Double.isFinite(d)) return false;
      return Functions.compare(a, b) == 0;
    }
    if (a instanceof CelType x && b instanceof CelType y) return x.name().equals(y.name());
    if (a instanceof List<?> x && b instanceof List<?> y) {
      if (x.size() != y.size()) return false;
      for (int i = 0; i < x.size(); i++) if (!equal(x.get(i), y.get(i), depth + 1)) return false;
      return true;
    }
    if (a instanceof Map<?, ?> x && b instanceof Map<?, ?> y) {
      if (x.size() != y.size()) return false;
      for (var entry : x.entrySet()) {
        Object key = key(y, entry.getKey());
        if (key == null || !equal(entry.getValue(), present(y, key), depth + 1)) return false;
      }
      return true;
    }
    if (a instanceof PojoType.Value x && b instanceof PojoType.Value y) {
      if (!x.typeName().equals(y.typeName())) return false;
      var xf = x.fields();
      var yf = y.fields();
      if (xf.size() != yf.size()) return false;
      for (var entry : xf.entrySet())
        if (!yf.containsKey(entry.getKey()) || !equal(entry.getValue(), yf.get(entry.getKey()), 0))
          return false;
      return true;
    }
    return a.equals(b);
  }

  /**
   * Strict equality used by {@code ==}, {@code !=} and {@code in}: like {@link #equal}, but
   * surfaces a nested {@link Unknown} sentinel instead of collapsing it to a boolean. A sentinel
   * reached inside a host-supplied list, map, optional or record field makes the comparison
   * indeterminate, mirroring the top-level merge in {@code ExprNode.scalarBinary}/{@code call}.
   * Returns {@link Boolean} when no sentinel is encountered, else the merge of all sentinels.
   */
  @com.oracle.truffle.api.CompilerDirectives.TruffleBoundary
  static Object equalDeep(Object a, Object b) {
    return equalDeep(a, b, null);
  }

  /**
   * Adapter-aware {@link #equalDeep}: when a registered {@link ObjectType} accepts both operands,
   * its {@link ObjectType#equal equal} decides the pair (e.g. protobuf-java's reflexive NaN check),
   * recursing through nested list/map/optional elements so a message nested inside a collection
   * also gets the adapter's correction. The {@code types} array is the originating environment's
   * {@link Environment#runtimeObjectTypes}, or {@code null} to skip the adapter (used by host
   * callers that have no environment).
   */
  @com.oracle.truffle.api.CompilerDirectives.TruffleBoundary
  static Object equalDeep(Object a, Object b, ObjectType @Nullable [] types) {
    return equalDeep(a, b, types, 0);
  }

  @com.oracle.truffle.api.CompilerDirectives.TruffleBoundary
  private static Object equalDeep(Object a, Object b, ObjectType @Nullable [] types, int depth) {
    if (depth > VALUES_DEPTH_LIMIT)
      throw error(CelException.Code.RESOURCE_EXHAUSTED, "value nesting depth limit exceeded");
    if (types != null)
      for (ObjectType type : types) if (type.accepts(a) && type.accepts(b)) return type.equal(a, b);
    if (a instanceof Unknown u) return b instanceof Unknown v ? u.merge(v) : u;
    if (b instanceof Unknown u) return u;
    if (a instanceof OptionalValue x && b instanceof OptionalValue y) {
      if (x.present() != y.present()) return Boolean.FALSE;
      return x.present() ? equalDeep(x.value(), y.value(), types, depth + 1) : Boolean.TRUE;
    }
    if (a instanceof List<?> x && b instanceof List<?> y) {
      if (x.size() != y.size()) return Boolean.FALSE;
      Unknown unknown = null;
      for (int i = 0; i < x.size(); i++) {
        Object r = equalDeep(x.get(i), y.get(i), types, depth + 1);
        if (r instanceof Unknown u) unknown = unknown == null ? u : unknown.merge(u);
        else if (Boolean.FALSE.equals(r)) return Boolean.FALSE;
      }
      return unknown != null ? unknown : Boolean.TRUE;
    }
    if (a instanceof Map<?, ?> x && b instanceof Map<?, ?> y) {
      if (x.size() != y.size()) return Boolean.FALSE;
      Unknown unknown = null;
      for (var entry : x.entrySet()) {
        Object key = key(y, entry.getKey());
        if (key == null) return Boolean.FALSE;
        Object r = equalDeep(entry.getValue(), present(y, key), types, depth + 1);
        if (r instanceof Unknown u) unknown = unknown == null ? u : unknown.merge(u);
        else if (Boolean.FALSE.equals(r)) return Boolean.FALSE;
      }
      return unknown != null ? unknown : Boolean.TRUE;
    }
    if (a instanceof PojoType.Value x && b instanceof PojoType.Value y) {
      // PojoType.Value fields are built through Values.in with scalar-validated leaves, so they
      // never contain an Unknown sentinel; delegate to the boolean structural equality, which
      // also recurses through nested pojo/list/map fields via the unchanged Values.equal.
      return equal(x, y);
    }
    return equal(a, b);
  }

  /**
   * Reads a key the caller found present in a map that never stores null values: CEL maps ({@link
   * #in} maps host nulls to {@link CelNull}, and guest-built maps only store evaluated values) and
   * environment registries, whose builders reject null registrations.
   */
  @SuppressWarnings("NullAway") // Map.get is nullable only for absent keys and null values.
  static <V> V present(Map<?, ? extends V> map, Object key) {
    return map.get(key);
  }

  @com.oracle.truffle.api.CompilerDirectives.TruffleBoundary
  static @Nullable Object key(Map<?, ?> map, Object key) {
    if (map.containsKey(key)) return key;
    if (!numeric(key)) return null;
    // Cross-type numeric keys (e.g. Long vs UInt) miss the class-strict containsKey but may still
    // match a stored key of the other numeric type. Resolve via the BigInteger cross-numeric index
    // carried by owned views (Values.Lookup) in O(1); when the index spans every Long/UInt key the
    // map can hold, a miss is authoritative and no scan runs — closing the read-path DoS that
    // Values.equal/indexing/`in` shared under one uncharged per-node tick. Views without a builder
    // index (e.g. already-canonical protobuf maps) and bare Maps still take the prior keySet scan.
    // Double lookup keys take the scan directly (they have no canonical BigInteger index entry).
    // The authoritative miss also does not hold when the map may store finite Double keys: those
    // are only reachable via the Values.in host-ingestion path (it skips validKey and stores them
    // verbatim, normalizing Float to Double), so they are absent from the Long/UInt index but an
    // integer lookup can still match one via mixed-numeric equality (equal(3.0, 3) is true). Guest
    // maps validate keys via validKey and report mayHoldDoubleKeys() == false, preserving O(1).
    if (map instanceof Lookup l && !(key instanceof Double)) {
      Object candidate = l.numericKey(numericCanonical(key));
      if (candidate != null && equal(candidate, key)) return candidate;
      if (l.hasNumericIndex() && !l.mayHoldDoubleKeys())
        return null; // Authoritative: the index covers every numeric key the map can hold.
    }
    for (Object candidate : map.keySet()) if (equal(candidate, key)) return candidate;
    return null;
  }

  static boolean validKey(Object key) {
    return key instanceof Boolean
        || key instanceof Long
        || key instanceof UInt
        || key instanceof String;
  }

  @com.oracle.truffle.api.CompilerDirectives.TruffleBoundary
  static Object index(Object value, Object index) {
    if (value instanceof Map<?, ?> m) {
      Object k = key(m, index);
      if (k == null) throw error(CelException.Code.NO_SUCH_KEY, "no such key: " + index);
      return present(m, k);
    }
    if (value instanceof List<?> l && numeric(index)) {
      BigDecimal i;
      try {
        i = decimal(index);
      } catch (NumberFormatException unused) {
        // CEL errors are stackless values and deliberately keep no host cause.
        throw error(CelException.Code.INDEX, "invalid list index");
      }
      int n;
      try {
        n = i.intValueExact();
      } catch (ArithmeticException unused) {
        // CEL errors are stackless values and deliberately keep no host cause.
        throw error(CelException.Code.INDEX, "invalid list index");
      }
      if (n < 0 || n >= l.size()) throw error(CelException.Code.INDEX, "index out of bounds: " + n);
      return l.get(n);
    }
    throw overload("index");
  }

  @com.oracle.truffle.api.CompilerDirectives.TruffleBoundary
  static CelException error(CelException.Code code, String message) {
    return new CelException(code, message);
  }

  @com.oracle.truffle.api.CompilerDirectives.TruffleBoundary
  static CelException overload(String name) {
    return error(CelException.Code.NO_OVERLOAD, "no matching overload: " + name);
  }
}
