package com.atmmemopt.opt.climate;

import com.atmmemopt.config.AtmMemOptConfig;
import net.minecraft.world.level.biome.Climate;

import java.lang.ref.Reference;
import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.util.Arrays;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;

/**
 * Module 13 & 18: Interns immutable Biome Climate.Parameter(min, max) instances and
 * Climate.Parameter[] parameter-space arrays used in Climate.RTree nodes.
 */
public final class ClimateParameterOptHelper {
    private static final ConcurrentHashMap<ParamKeyView, KeyedParamRef> CACHE = new ConcurrentHashMap<>(2048);
    private static final ReferenceQueue<Climate.Parameter> QUEUE = new ReferenceQueue<>();
    private static final ConcurrentHashMap<ParamArrayKeyView, WeakParamArrayRef> ARRAY_CACHE = new ConcurrentHashMap<>(4096);
    private static final ReferenceQueue<Climate.Parameter[]> ARRAY_QUEUE = new ReferenceQueue<>();

    private static final ThreadLocal<LookupParamKey> PARAM_LOOKUP =
            ThreadLocal.withInitial(LookupParamKey::new);
    private static final ThreadLocal<LookupParamArrayKey> ARRAY_LOOKUP =
            ThreadLocal.withInitial(LookupParamArrayKey::new);

    private static final LongAdder INTERN_HITS = new LongAdder();
    private static final LongAdder ARRAY_HITS = new LongAdder();
    private static final LongAdder EVICTIONS = new LongAdder();

    private static volatile int cachedMaxEntries = 32768;
    private static volatile int cachedMaxArrayEntries = 32768;
    private static volatile boolean configLoaded = false;

    private ClimateParameterOptHelper() {
    }

    public static void refreshConfig() {
        if (!AtmMemOptConfig.isSpecLoaded()) {
            return;
        }
        try {
            cachedMaxEntries = AtmMemOptConfig.CLIMATE_PARAMETER_MAX_CACHE_ENTRIES.get();
            cachedMaxArrayEntries = AtmMemOptConfig.CLIMATE_PARAMETER_ARRAY_MAX_CACHE_ENTRIES.get();
            configLoaded = true;
            drainQueue();
            drainArrayQueue();
            if (CACHE.size() > cachedMaxEntries) {
                EVICTIONS.add(CACHE.size());
                CACHE.clear();
            }
            if (ARRAY_CACHE.size() > cachedMaxArrayEntries) {
                EVICTIONS.add(ARRAY_CACHE.size());
                ARRAY_CACHE.clear();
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

    private static int getMaxArrayEntries() {
        if (!configLoaded && AtmMemOptConfig.isSpecLoaded()) {
            refreshConfig();
        }
        return cachedMaxArrayEntries;
    }

    public static Climate.Parameter intern(Climate.Parameter param) {
        if (param == null) {
            return null;
        }
        int maxEntries = getMaxEntries();
        if (maxEntries <= 0) {
            return param;
        }
        drainQueue();

        long min = param.min();
        long max = param.max();
        int hash = 31 * Long.hashCode(min) + Long.hashCode(max);

        LookupParamKey lookup = PARAM_LOOKUP.get();
        lookup.set(min, max, hash);
        KeyedParamRef fastRef = CACHE.get(lookup);
        if (fastRef != null) {
            Climate.Parameter cached = fastRef.get();
            if (cached != null) {
                if (cached != param) {
                    INTERN_HITS.increment();
                }
                return cached;
            }
        }

        if (CACHE.size() >= maxEntries) {
            return param;
        }

        KeyedParamRef newRef = new KeyedParamRef(min, max, hash, param, QUEUE);
        final Climate.Parameter[] resultHolder = new Climate.Parameter[1];
        CACHE.compute(newRef, (k, existingRef) -> {
            if (existingRef != null) {
                Climate.Parameter cached = existingRef.get();
                if (cached != null) {
                    if (cached != param) {
                        INTERN_HITS.increment();
                    }
                    resultHolder[0] = cached;
                    return existingRef;
                }
            }
            if (CACHE.size() >= maxEntries) {
                resultHolder[0] = param;
                return null;
            }
            resultHolder[0] = param;
            return newRef;
        });
        return resultHolder[0];
    }

    public static Climate.Parameter[] internArray(Climate.Parameter[] space) {
        if (space == null || space.length == 0) {
            return space;
        }
        int maxArrayEntries = getMaxArrayEntries();
        if (maxArrayEntries <= 0) {
            return space;
        }
        drainArrayQueue();

        // M-01: never write into the caller's array. The interned copy is the cache
        // key/value and the returned canonical array; the input stays untouched.
        Climate.Parameter[] interned = new Climate.Parameter[space.length];
        for (int i = 0; i < space.length; i++) {
            interned[i] = intern(space[i]);
        }

        int hash = Arrays.hashCode(interned);
        LookupParamArrayKey lookup = ARRAY_LOOKUP.get();
        lookup.set(interned, hash);
        WeakParamArrayRef fastRef;
        try {
            fastRef = ARRAY_CACHE.get(lookup);
        } finally {
            lookup.clear();
        }
        if (fastRef != null) {
            Climate.Parameter[] cached = fastRef.get();
            if (cached != null) {
                if (cached != interned) {
                    ARRAY_HITS.increment();
                }
                return cached;
            }
        }

        if (ARRAY_CACHE.size() >= maxArrayEntries) {
            return interned;
        }

        WeakParamArrayRef newRef = new WeakParamArrayRef(interned, hash, ARRAY_QUEUE);
        final Climate.Parameter[][] resultHolder = new Climate.Parameter[1][];
        ARRAY_CACHE.compute(newRef, (k, existingRef) -> {
            if (existingRef != null) {
                Climate.Parameter[] cached = existingRef.get();
                if (cached != null) {
                    if (cached != interned) {
                        ARRAY_HITS.increment();
                    }
                    resultHolder[0] = cached;
                    return existingRef;
                }
            }
            if (ARRAY_CACHE.size() >= maxArrayEntries) {
                resultHolder[0] = interned;
                return null;
            }
            resultHolder[0] = interned;
            return newRef;
        });
        return resultHolder[0];
    }

    public static int clearCache() {
        int removed = CACHE.size() + ARRAY_CACHE.size();
        CACHE.clear();
        ARRAY_CACHE.clear();
        while (QUEUE.poll() != null) {
            // drain
        }
        while (ARRAY_QUEUE.poll() != null) {
            // drain
        }
        return removed;
    }

    private static void drainQueue() {
        Reference<? extends Climate.Parameter> ref;
        while ((ref = QUEUE.poll()) != null) {
            KeyedParamRef keyed = (KeyedParamRef) ref;
            CACHE.remove(keyed, keyed);
        }
    }

    private static void drainArrayQueue() {
        Reference<? extends Climate.Parameter[]> ref;
        while ((ref = ARRAY_QUEUE.poll()) != null) {
            WeakParamArrayRef keyed = (WeakParamArrayRef) ref;
            ARRAY_CACHE.remove(keyed, keyed);
        }
    }

    public static long getInternHits() {
        return INTERN_HITS.sum();
    }

    public static long getArrayHits() {
        return ARRAY_HITS.sum();
    }

    public static int getCacheSize() {
        drainQueue();
        return CACHE.size();
    }

    public static int getArrayCacheSize() {
        drainArrayQueue();
        return ARRAY_CACHE.size();
    }

    public static int getCachedMaxEntries() {
        return getMaxEntries();
    }

    public static int getCachedArrayMaxEntries() {
        return getMaxArrayEntries();
    }

    public static long getEvictions() {
        return EVICTIONS.sum();
    }

    private interface ParamKeyView {
        long min();

        long max();

        int hash();
    }

    private static final class LookupParamKey implements ParamKeyView {
        private long min;
        private long max;
        private int hash;

        void set(long min, long max, int hash) {
            this.min = min;
            this.max = max;
            this.hash = hash;
        }

        @Override
        public long min() {
            return min;
        }

        @Override
        public long max() {
            return max;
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
            if (!(obj instanceof ParamKeyView other)) return false;
            return this.hash == other.hash() && this.min == other.min() && this.max == other.max();
        }
    }

    private static final class KeyedParamRef extends WeakReference<Climate.Parameter> implements ParamKeyView {
        final long min;
        final long max;
        final int hash;

        KeyedParamRef(long min, long max, int hash, Climate.Parameter referent, ReferenceQueue<Climate.Parameter> queue) {
            super(referent, queue);
            this.min = min;
            this.max = max;
            this.hash = hash;
        }

        @Override
        public long min() {
            return min;
        }

        @Override
        public long max() {
            return max;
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
            if (!(obj instanceof ParamKeyView other)) return false;
            return this.hash == other.hash() && this.min == other.min() && this.max == other.max();
        }
    }

    private interface ParamArrayKeyView {
        Climate.Parameter[] array();

        int hash();
    }

    private static final class LookupParamArrayKey implements ParamArrayKeyView {
        private Climate.Parameter[] array;
        private int hash;

        void set(Climate.Parameter[] array, int hash) {
            this.array = array;
            this.hash = hash;
        }

        void clear() {
            this.array = null;
        }

        @Override
        public Climate.Parameter[] array() {
            return array;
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
            if (!(obj instanceof ParamArrayKeyView other)) return false;
            if (this.hash != other.hash()) return false;
            Climate.Parameter[] a = this.array;
            Climate.Parameter[] b = other.array();
            return a != null && b != null && (a == b || Arrays.equals(a, b));
        }
    }

    /**
     * Weak canonical key/value for Climate.Parameter[] arrays. Holds no strong reference
     * so GC can reclaim unreferenced arrays and enqueue cache eviction.
     */
    private static final class WeakParamArrayRef extends WeakReference<Climate.Parameter[]> implements ParamArrayKeyView {
        final int hash;

        WeakParamArrayRef(Climate.Parameter[] referent, int hash, ReferenceQueue<Climate.Parameter[]> queue) {
            super(referent, queue);
            this.hash = hash;
        }

        @Override
        public Climate.Parameter[] array() {
            return this.get();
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
            if (!(obj instanceof ParamArrayKeyView other)) return false;
            if (this.hash != other.hash()) return false;
            Climate.Parameter[] a = this.get();
            Climate.Parameter[] b = other.array();
            return a != null && b != null && (a == b || Arrays.equals(a, b));
        }
    }
}
