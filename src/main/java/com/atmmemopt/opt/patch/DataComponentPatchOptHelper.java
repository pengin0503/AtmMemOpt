package com.atmmemopt.opt.patch;

import com.atmmemopt.config.AtmMemOptConfig;
import com.atmmemopt.mixin.patch.DataComponentPatchAccessor;
import it.unimi.dsi.fastutil.objects.Reference2ObjectMap;
import it.unimi.dsi.fastutil.objects.Reference2ObjectMaps;
import net.minecraft.core.Holder;
import net.minecraft.core.component.DataComponentPatch;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Unit;
import net.minecraft.world.item.component.CustomModelData;
import net.minecraft.world.item.component.DyedItemColor;
import net.minecraft.world.item.component.Unbreakable;
import net.minecraft.world.item.enchantment.ItemEnchantments;

import java.lang.ref.Reference;
import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.util.Collection;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;

/**
 * Module 10: Interns immutable DataComponentPatch instances and enables sharing of their
 * backing Reference2ObjectMap (copy-on-write) across PatchedDataComponentMap instances.
 *
 * Safety guarantees:
 * - Bounded weak-reference cache with ReferenceQueue eviction prevents CHM bloat.
 * - Cleared automatically on ServerStoppedEvent / TagsUpdatedEvent / LoggingOut to prevent
 *   stale dynamic-registry Holder references across world reloads.
 * - Skips oversized patches (> 8 entries) and high-uniqueness / heavy container or NBT components
 *   (e.g. CUSTOM_DATA, CONTAINER, BLOCK_ENTITY_DATA) to avoid deep-hashing overhead and retaining
 *   large object graphs in cache keys.
 * - Guards hashCode/equals with try-catch in case a modded component throws unexpectedly.
 */
public final class DataComponentPatchOptHelper {
    private static final int MAX_ENTRIES_PER_PATCH = 8;
    /** Shallow charge for an unknown component value: deliberately heavy so payloads with
     * modded NBT-like objects are not retained by a cache key without an explicit estimate. */
    private static final int UNKNOWN_HEAVY_BYTES = 1024;

    private static final ConcurrentHashMap<Object, KeyedPatchRef> CACHE = new ConcurrentHashMap<>();
    private static final ReferenceQueue<DataComponentPatch> QUEUE = new ReferenceQueue<>();
    /** M-08: enqueued when a Holder held weakly by a MultiPatchKey is collected. */
    private static final ReferenceQueue<Object> KEY_PART_QUEUE = new ReferenceQueue<>();
    private static final ThreadLocal<LookupSinglePatchKey> SINGLE_LOOKUP =
            ThreadLocal.withInitial(LookupSinglePatchKey::new);

    private static final LongAdder EMPTY_UNIFIED = new LongAdder();
    private static final LongAdder INTERN_HITS = new LongAdder();
    private static final LongAdder MAP_SHARES = new LongAdder();
    private static final LongAdder SKIPPED_HEAVY_KEYS = new LongAdder();
    private static final LongAdder PAYLOAD_BYTES = new LongAdder();
    private static final LongAdder EVICTIONS = new LongAdder();

    private static volatile int cachedMaxEntries = 65536;
    private static volatile int cachedMaxKeyPayloadBytes = 4096;
    private static volatile boolean configLoaded = false;

    private DataComponentPatchOptHelper() {
    }

    public static void refreshConfig() {
        if (!AtmMemOptConfig.isSpecLoaded()) {
            return;
        }
        try {
            cachedMaxEntries = AtmMemOptConfig.DATA_COMPONENT_PATCH_MAX_CACHE_ENTRIES.get();
            cachedMaxKeyPayloadBytes = AtmMemOptConfig.DATA_COMPONENT_PATCH_MAX_KEY_PAYLOAD_BYTES.get();
            configLoaded = true;
            drainQueue();
            if (CACHE.size() > cachedMaxEntries) {
                EVICTIONS.add(CACHE.size());
                clearCache();
            }
        } catch (IllegalStateException ignored) {
        }
    }

    private static int getMaxEntries() {
        if (!configLoaded && AtmMemOptConfig.isSpecLoaded()) {
            refreshConfig();
        }
        return cachedMaxEntries;
    }

    private static int getMaxKeyPayloadBytes() {
        if (!configLoaded && AtmMemOptConfig.isSpecLoaded()) {
            refreshConfig();
        }
        return cachedMaxKeyPayloadBytes;
    }

    private static int shallowValueBytes(Object value) {
        if (value == null) {
            return 0;
        }
        if (value instanceof Number
                || value instanceof Boolean
                || value instanceof Character
                || value instanceof Enum<?>
                || value instanceof UUID
                || value instanceof Unit
                || value instanceof CustomModelData
                || value instanceof Unbreakable
                || value instanceof DyedItemColor) {
            return 32;
        }
        if (value instanceof ResourceLocation rl) {
            return (int) Math.min(Integer.MAX_VALUE, 64L + 2L * (rl.getNamespace().length() + rl.getPath().length()));
        }
        if (value instanceof ItemEnchantments || value instanceof Holder<?>) {
            // Identity-mode entries store only a WeakReference in the key (no strong payload retention).
            return 32;
        }
        if (value instanceof CharSequence chars) {
            return (int) Math.min(Integer.MAX_VALUE, 32L + 2L * chars.length());
        }
        // NBT first: ListTag is also a Collection, CompoundTag has its own cheap key view.
        if (value instanceof CompoundTag compound) {
            return (int) Math.min(Integer.MAX_VALUE, 32L + 128L * compound.getAllKeys().size());
        }
        if (value instanceof ListTag list) {
            return (int) Math.min(Integer.MAX_VALUE, 32L + 64L * list.size());
        }
        if (value instanceof Tag) {
            return 256;
        }
        if (value instanceof Map<?, ?> map) {
            return (int) Math.min(Integer.MAX_VALUE, 32L + 128L * map.size());
        }
        if (value instanceof Collection<?> collection) {
            return (int) Math.min(Integer.MAX_VALUE, 32L + 64L * collection.size());
        }
        return UNKNOWN_HEAVY_BYTES;
    }

    private static final int MODE_UNSAFE = 0;
    private static final int MODE_VALUE = 1;
    private static final int MODE_IDENTITY = 2;

    /**
     * Classifies a component value for safe cross-side interning in singleplayer / integrated server.
     *
     * NeoForge 1.21.1 patches Holder.Reference#equals/hashCode to compare only by ResourceKey,
     * ignoring HolderOwner. In singleplayer, Client and IntegratedServer have distinct RegistryAccess
     * sets with distinct Holder.Reference instances that compare equal via .equals()!
     * Sharing a DataComponentPatch containing a Client Holder.Reference with the Server (or vice versa)
     * crashes both network encoding ("Can't find id for 'Reference{...}'") and NBT saving
     * ("Element Reference{...} is not valid in current registry set").
     *
     * Therefore:
     * - MODE_VALUE: strictly allowlisted Holder-free immutable value types (safe for Objects.equals).
     * - MODE_IDENTITY: Holder<?> and ItemEnchantments (already identity-interned per registry set by M6),
     *   compared strictly by == / System.identityHashCode so Client and Server holders never collide.
     * - MODE_UNSAFE: all other vanilla/modded types (e.g. JewelryData, PotionContents, ArmorTrim,
     *   ItemAttributeModifiers, arbitrary modded records) that may wrap dynamic-registry Holders
     *   or mutable state; these patches are skipped and never interned.
     */
    static int classifyValue(Optional<?> optional) {
        if (optional == null || optional.isEmpty()) {
            return MODE_VALUE;
        }
        Object v = optional.get();
        if (v instanceof Integer
                || v instanceof Long
                || v instanceof Float
                || v instanceof Double
                || v instanceof Short
                || v instanceof Byte
                || v instanceof Boolean
                || v instanceof Character
                || v instanceof String
                || v instanceof UUID
                || v instanceof Enum<?>
                || v instanceof Unit
                || v instanceof ResourceLocation
                || v instanceof CustomModelData
                || v instanceof Unbreakable
                || v instanceof DyedItemColor) {
            return MODE_VALUE;
        }
        if (v instanceof ItemEnchantments || v instanceof Holder<?>) {
            return MODE_IDENTITY;
        }
        return MODE_UNSAFE;
    }

    /** Reflection fallback for unit tests, which run without Mixin transformation. */
    private static final Field PATCH_MAP_FIELD = findPatchMapField();

    private static Field findPatchMapField() {
        try {
            Field field = DataComponentPatch.class.getDeclaredField("map");
            field.setAccessible(true);
            return field;
        } catch (ReflectiveOperationException e) {
            return null;
        }
    }

    @SuppressWarnings("unchecked")
    private static Reference2ObjectMap<DataComponentType<?>, Optional<?>> getPatchMap(DataComponentPatch patch) {
        Object patchObject = patch; // cast via Object: Mixin adds the accessor interface at runtime
        if (patchObject instanceof DataComponentPatchAccessor accessor) {
            return accessor.atmmemopt$getMap();
        }
        if (PATCH_MAP_FIELD != null) {
            try {
                return (Reference2ObjectMap<DataComponentType<?>, Optional<?>>) PATCH_MAP_FIELD.get(patch);
            } catch (IllegalAccessException ignored) {
            }
        }
        return null;
    }

    private static boolean isHeavyOrUniqueComponent(DataComponentType<?> type) {
        return type == DataComponents.CUSTOM_DATA
                || type == DataComponents.CONTAINER
                || type == DataComponents.BLOCK_ENTITY_DATA
                || type == DataComponents.ENTITY_DATA
                || type == DataComponents.BUNDLE_CONTENTS
                || type == DataComponents.WRITTEN_BOOK_CONTENT
                || type == DataComponents.WRITABLE_BOOK_CONTENT;
    }

    public static DataComponentPatch intern(DataComponentPatch patch) {
        if (patch == null) {
            return null;
        }
        if (patch == DataComponentPatch.EMPTY) {
            return DataComponentPatch.EMPTY;
        }
        if (patch.isEmpty()) {
            EMPTY_UNIFIED.increment();
            return DataComponentPatch.EMPTY;
        }

        int maxEntries = getMaxEntries();
        if (maxEntries <= 0) {
            return patch;
        }
        drainQueue();

        Reference2ObjectMap<DataComponentType<?>, Optional<?>> map = getPatchMap(patch);
        if (map == null || map.isEmpty()) {
            EMPTY_UNIFIED.increment();
            return DataComponentPatch.EMPTY;
        }

        int size = map.size();
        if (size > MAX_ENTRIES_PER_PATCH) {
            return patch;
        }

        final int maxPayloadBytes = getMaxKeyPayloadBytes();
        final int estimatedBytes;
        final Object key;
        try {
            if (size == 1) {
                Reference2ObjectMap.Entry<DataComponentType<?>, Optional<?>> only =
                        Reference2ObjectMaps.fastIterable(map).iterator().next();
                DataComponentType<?> type = only.getKey();
                if (isHeavyOrUniqueComponent(type)) {
                    return patch;
                }
                Optional<?> opt = only.getValue();
                int mode = classifyValue(opt);
                if (mode == MODE_UNSAFE) {
                    return patch;
                }
                Object raw = opt != null ? opt.orElse(null) : null;
                long est = 32L + shallowValueBytes(raw);
                if (est > maxPayloadBytes) {
                    SKIPPED_HEAVY_KEYS.increment();
                    return patch;
                }
                estimatedBytes = est > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) est;
                boolean idMode = mode == MODE_IDENTITY;
                int valHash = idMode ? System.identityHashCode(raw) : Objects.hashCode(raw);
                int hash = System.identityHashCode(type) * 31 + valHash;

                LookupSinglePatchKey lookup = SINGLE_LOOKUP.get();
                lookup.set(type, raw, idMode, hash);
                KeyedPatchRef fastRef;
                try {
                    fastRef = CACHE.get(lookup);
                } finally {
                    lookup.clear();
                }
                if (fastRef != null) {
                    DataComponentPatch cached = fastRef.get();
                    if (cached != null) {
                        if (cached != patch) {
                            INTERN_HITS.increment();
                        }
                        return cached;
                    }
                }
                if (CACHE.size() >= maxEntries) {
                    return patch;
                }
                key = new SinglePatchKey(type, raw, idMode, hash);
            } else {
                // Single pass over map: validate safety, estimate bytes, and build MultiPatchKey.
                DataComponentType<?>[] types = new DataComponentType<?>[size];
                Object[] values = new Object[size];
                boolean[] identities = new boolean[size];
                int idx = 0;
                int orderIndependentHash = size;
                long est = 32L;
                for (Reference2ObjectMap.Entry<DataComponentType<?>, Optional<?>> entry : Reference2ObjectMaps.fastIterable(map)) {
                    DataComponentType<?> t = entry.getKey();
                    if (isHeavyOrUniqueComponent(t)) {
                        return patch;
                    }
                    Optional<?> opt = entry.getValue();
                    int mode = classifyValue(opt);
                    if (mode == MODE_UNSAFE) {
                        return patch;
                    }
                    Object raw = opt != null ? opt.orElse(null) : null;
                    est += shallowValueBytes(raw);
                    if (est > maxPayloadBytes) {
                        SKIPPED_HEAVY_KEYS.increment();
                        return patch;
                    }
                    boolean idMode = mode == MODE_IDENTITY;
                    types[idx] = t;
                    // M-08: identity-mode parts are weak keys; register them so a collected
                    // Holder evicts the whole multi-entry key instead of lingering in CACHE.
                    values[idx] = idMode ? new KeyedValueRef(raw, KEY_PART_QUEUE) : raw;
                    identities[idx] = idMode;
                    idx++;
                    int valHash = idMode ? System.identityHashCode(raw) : Objects.hashCode(raw);
                    orderIndependentHash += System.identityHashCode(t) * 31 + valHash;
                }
                estimatedBytes = est > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) est;
                key = new MultiPatchKey(types, values, identities, orderIndependentHash);
                for (Object value : values) {
                    if (value instanceof KeyedValueRef part) {
                        part.owner = (MultiPatchKey) key;
                    }
                }

                KeyedPatchRef fastRef = CACHE.get(key);
                if (fastRef != null) {
                    DataComponentPatch cached = fastRef.get();
                    if (cached != null) {
                        if (cached != patch) {
                            INTERN_HITS.increment();
                        }
                        return cached;
                    }
                }
                if (CACHE.size() >= maxEntries) {
                    return patch;
                }
            }
        } catch (Throwable ignored) {
            // Defensive fallback if a modded component value throws in hashCode()/equals()/inspection
            return patch;
        }

        try {
            final DataComponentPatch[] resultHolder = new DataComponentPatch[1];
            CACHE.compute(key, (k, existingRef) -> {
                if (existingRef != null) {
                    DataComponentPatch cached = existingRef.get();
                    if (cached != null) {
                        if (cached != patch) {
                            INTERN_HITS.increment();
                        }
                        resultHolder[0] = cached;
                        return existingRef;
                    }
                    // The replaced ref is stale: release the payload bytes it was charged
                    // for, otherwise getEstimatedKeyBytes() drifts upward on every overwrite.
                    PAYLOAD_BYTES.add(-existingRef.estimatedBytes);
                }
                if (CACHE.size() >= maxEntries) {
                    resultHolder[0] = patch;
                    return null;
                }
                resultHolder[0] = patch;
                PAYLOAD_BYTES.add(estimatedBytes);
                return new KeyedPatchRef(k, patch, QUEUE, estimatedBytes);
            });
            return resultHolder[0];
        } catch (Throwable ignored) {
            // Defensive fallback if a modded component value throws in equals()
            return patch;
        }
    }

    public static void recordMapShare() {
        MAP_SHARES.increment();
    }

    public static int clearCache() {
        int removed = CACHE.size();
        for (KeyedPatchRef ref : CACHE.values()) {
            PAYLOAD_BYTES.add(-ref.estimatedBytes);
        }
        CACHE.clear();
        while (QUEUE.poll() != null) {
            // drain
        }
        while (KEY_PART_QUEUE.poll() != null) {
            // drain
        }
        return removed;
    }

    private static void drainQueue() {
        Reference<? extends DataComponentPatch> ref;
        while ((ref = QUEUE.poll()) != null) {
            KeyedPatchRef keyed = (KeyedPatchRef) ref;
            // Remove by value identity with an O(1) bin lookup: identity-mode key equality
            // goes false once the referent is collected (WeakReference#get() == null), and
            // bit/type-based keys could otherwise match a live replacement inserted by compute().
            final boolean[] removed = new boolean[1];
            CACHE.computeIfPresent(keyed.key, (k, v) -> {
                if (v == keyed) {
                    removed[0] = true;
                    return null;
                }
                return v;
            });
            if (removed[0]) {
                PAYLOAD_BYTES.add(-keyed.estimatedBytes);
            }
        }
        // M-08: a collected Holder part makes an identity-mode MultiPatchKey unmatchable.
        // Remove only the mapping whose value ref still belongs to that exact key object.
        Reference<?> keyPart;
        while ((keyPart = KEY_PART_QUEUE.poll()) != null) {
            Object owner = ((KeyedValueRef) keyPart).owner;
            if (owner == null) {
                continue;
            }
            final KeyedPatchRef[] dropped = new KeyedPatchRef[1];
            CACHE.computeIfPresent(owner, (k, v) -> {
                if (v.key == k) {
                    dropped[0] = v;
                    return null;
                }
                return v;
            });
            if (dropped[0] != null) {
                PAYLOAD_BYTES.add(-dropped[0].estimatedBytes);
            }
        }
    }

    public static long getEmptyUnified() {
        return EMPTY_UNIFIED.sum();
    }

    public static long getInternHits() {
        return INTERN_HITS.sum();
    }

    public static long getMapShares() {
        return MAP_SHARES.sum();
    }

    public static long getSkippedHeavyKeys() {
        return SKIPPED_HEAVY_KEYS.sum();
    }

    public static long getEstimatedKeyBytes() {
        return PAYLOAD_BYTES.sum();
    }

    public static long getEvictions() {
        return EVICTIONS.sum();
    }

    public static int getCacheSize() {
        drainQueue();
        return CACHE.size();
    }

    public static int getCachedMaxEntries() {
        return getMaxEntries();
    }

    public static int getCachedMaxKeyPayloadBytes() {
        return getMaxKeyPayloadBytes();
    }

    private static final class KeyedPatchRef extends WeakReference<DataComponentPatch> {
        final Object key;
        final int estimatedBytes;

        KeyedPatchRef(
                Object key, DataComponentPatch referent,
                ReferenceQueue<DataComponentPatch> queue, int estimatedBytes
        ) {
            super(referent, queue);
            this.key = key;
            this.estimatedBytes = estimatedBytes;
        }
    }

    private interface SinglePatchKeyView {
        DataComponentType<?> type();

        Object value();

        boolean identity();

        int hash();
    }

    private static final class LookupSinglePatchKey implements SinglePatchKeyView {
        private DataComponentType<?> type;
        private Object value;
        private boolean identity;
        private int hash;

        void set(DataComponentType<?> type, Object value, boolean identity, int hash) {
            this.type = type;
            this.value = value;
            this.identity = identity;
            this.hash = hash;
        }

        void clear() {
            this.type = null;
            this.value = null;
        }

        @Override
        public DataComponentType<?> type() {
            return type;
        }

        @Override
        public Object value() {
            return value;
        }

        @Override
        public boolean identity() {
            return identity;
        }

        @Override
        public int hash() {
            return hash;
        }

        @Override
        public int hashCode() {
            return hash;
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) return true;
            if (!(obj instanceof SinglePatchKeyView other)) return false;
            if (this.hash != other.hash() || this.type != other.type() || this.identity != other.identity()) {
                return false;
            }
            if (this.identity) {
                return this.value != null && this.value == other.value();
            }
            return Objects.equals(this.value, other.value());
        }
    }

    /**
     * Zero-array fast-path key for 1-entry patches (e.g. damage, enchantments, removals).
     * Identity-mode entries (Holder, ItemEnchantments) are stored as WeakReference and compared
     * strictly by == so Client and Server dynamic-registry Holder.Reference instances never collide
     * and stale Holders are never strongly retained by keys.
     */
    private static final class SinglePatchKey implements SinglePatchKeyView {
        final DataComponentType<?> type;
        final Object value; // WeakReference<Object> when identity == true
        final boolean identity;
        final int hash;

        SinglePatchKey(DataComponentType<?> type, Object value, boolean identity) {
            this(type, value, identity,
                    System.identityHashCode(type) * 31
                            + (identity ? System.identityHashCode(value) : Objects.hashCode(value)));
        }

        SinglePatchKey(DataComponentType<?> type, Object value, boolean identity, int hash) {
            this.type = type;
            this.value = identity ? new WeakReference<>(value) : value;
            this.identity = identity;
            this.hash = hash;
        }

        @Override
        public DataComponentType<?> type() {
            return type;
        }

        @Override
        public Object value() {
            return identity ? ((WeakReference<?>) value).get() : value;
        }

        @Override
        public boolean identity() {
            return identity;
        }

        @Override
        public int hash() {
            return hash;
        }

        @Override
        public int hashCode() {
            return hash;
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) return true;
            if (!(obj instanceof SinglePatchKeyView other)) return false;
            if (this.hash != other.hash() || this.type != other.type() || this.identity != other.identity()) {
                return false;
            }
            if (this.identity) {
                Object a = ((WeakReference<?>) this.value).get();
                return a != null && a == other.value();
            }
            return Objects.equals(this.value, other.value());
        }
    }

    /** Weak identity-mode key part that remembers its multi-entry key when enqueued. */
    private static final class KeyedValueRef extends WeakReference<Object> {
        MultiPatchKey owner;

        KeyedValueRef(Object referent, ReferenceQueue<Object> queue) {
            super(referent, queue);
        }
    }

    /**
     * Order-independent key for multi-entry DataComponentPatch instances.
     */
    private static final class MultiPatchKey {
        final DataComponentType<?>[] types;
        final Object[] values; // WeakReference<Object> at index i when identities[i] == true
        final boolean[] identities;
        final int hash;

        MultiPatchKey(DataComponentType<?>[] types, Object[] values, boolean[] identities, int hash) {
            this.types = types;
            this.values = values;
            this.identities = identities;
            this.hash = hash;
        }

        @Override
        public int hashCode() {
            return hash;
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) return true;
            if (!(obj instanceof MultiPatchKey other)) return false;
            int len = this.types.length;
            if (this.hash != other.hash || len != other.types.length) {
                return false;
            }
            for (int i = 0; i < len; i++) {
                DataComponentType<?> targetType = this.types[i];
                Object targetVal = this.values[i];
                boolean targetId = this.identities[i];
                boolean matched = false;
                for (int j = 0; j < len; j++) {
                    if (other.types[j] == targetType) {
                        if (targetId == other.identities[j]) {
                            if (targetId) {
                                Object a = ((WeakReference<?>) targetVal).get();
                                matched = a != null && a == ((WeakReference<?>) other.values[j]).get();
                            } else {
                                matched = Objects.equals(targetVal, other.values[j]);
                            }
                        }
                        break;
                    }
                }
                if (!matched) {
                    return false;
                }
            }
            return true;
        }
    }
}
