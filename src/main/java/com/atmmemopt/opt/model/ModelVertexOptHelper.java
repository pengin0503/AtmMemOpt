package com.atmmemopt.opt.model;

import com.atmmemopt.config.AtmMemOptConfig;
import org.joml.Vector3f;

import java.lang.ref.Reference;
import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;

/**
 * Module 27: Deduplicates effectively-immutable Vector3f position instances created by
 * ModelPart.Vertex(float, float, float, float, float).
 *
 * Vanilla ModelPart.Vertex#remap already shares the same Vector3f across cube faces, so
 * vertex positions are read-only after construction. Self-keyed WeakVec3fRef avoids a
 * separate key wrapper object and ThreadLocal LookupKey keeps cache hits zero-allocation.
 */
public final class ModelVertexOptHelper {
    private static final ConcurrentHashMap<Vec3fKey, WeakVec3fRef> CACHE = new ConcurrentHashMap<>(8192);
    private static final ReferenceQueue<Vector3f> QUEUE = new ReferenceQueue<>();

    private static final ThreadLocal<LookupVec3fKey> LOOKUP_KEY = ThreadLocal.withInitial(LookupVec3fKey::new);

    private static final LongAdder HITS = new LongAdder();
    private static final LongAdder CAP_REJECTIONS = new LongAdder();
    private static final LongAdder EVICTIONS = new LongAdder();

    private static volatile int cachedMaxEntries = 65536;
    private static volatile boolean configLoaded = false;

    private ModelVertexOptHelper() {
    }

    public static void refreshConfig() {
        try {
            cachedMaxEntries = AtmMemOptConfig.MODEL_VERTEX_MAX_CACHE_ENTRIES.get();
            configLoaded = true;
            drainQueue();
            if (CACHE.size() > cachedMaxEntries) {
                EVICTIONS.add(CACHE.size());
                CACHE.clear();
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

    /**
     * Interns a Vector3f by exact float bit pattern (preserving -0.0f vs +0.0f and NaN).
     */
    public static Vector3f internVector3f(float x, float y, float z) {
        int maxEntries = getMaxEntries();
        if (maxEntries <= 0) {
            return new Vector3f(x, y, z);
        }

        drainQueue();

        int xBits = Float.floatToRawIntBits(x);
        int yBits = Float.floatToRawIntBits(y);
        int zBits = Float.floatToRawIntBits(z);

        LookupVec3fKey lookup = LOOKUP_KEY.get().set(xBits, yBits, zBits);
        WeakVec3fRef fastRef = CACHE.get(lookup);
        if (fastRef != null) {
            Vector3f cached = fastRef.get();
            if (cached != null) {
                HITS.increment();
                return cached;
            }
        }

        Vector3f fresh = new Vector3f(x, y, z);
        if (CACHE.size() >= maxEntries) {
            CAP_REJECTIONS.increment();
            return fresh;
        }

        WeakVec3fRef candidateRef = new WeakVec3fRef(xBits, yBits, zBits, fresh, QUEUE);
        final Vector3f[] resultHolder = new Vector3f[1];
        CACHE.compute(candidateRef, (k, existingRef) -> {
            if (existingRef != null) {
                Vector3f cached = existingRef.get();
                if (cached != null) {
                    HITS.increment();
                    resultHolder[0] = cached;
                    return existingRef;
                }
            }
            if (CACHE.size() >= maxEntries) {
                CAP_REJECTIONS.increment();
                resultHolder[0] = fresh;
                return null;
            }
            resultHolder[0] = fresh;
            return candidateRef;
        });
        return resultHolder[0];
    }

    public static int clearCache() {
        int removed = CACHE.size();
        CACHE.clear();
        while (QUEUE.poll() != null) {
            // drain
        }
        return removed;
    }

    private static void drainQueue() {
        Reference<? extends Vector3f> ref;
        while ((ref = QUEUE.poll()) != null) {
            WeakVec3fRef keyed = (WeakVec3fRef) ref;
            // Remove by value identity with an O(1) bin lookup: bit-pattern equals() would
            // also match a live replacement ref inserted by compute() after this ref went stale.
            CACHE.computeIfPresent(keyed, (k, v) -> v == keyed ? null : v);
        }
    }

    public static long getHits() {
        return HITS.sum();
    }

    public static long getCapRejections() {
        return CAP_REJECTIONS.sum();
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

    private interface Vec3fKey {
        int xBits();
        int yBits();
        int zBits();
        int hash();
    }

    private static int mixHash(int xBits, int yBits, int zBits) {
        int h = xBits;
        h = 31 * h + yBits;
        h = 31 * h + zBits;
        return h;
    }

    private static boolean keysEqual(Vec3fKey self, Object obj) {
        if (self == obj) return true;
        if (!(obj instanceof Vec3fKey other)) return false;
        return self.hash() == other.hash()
                && self.xBits() == other.xBits()
                && self.yBits() == other.yBits()
                && self.zBits() == other.zBits();
    }

    private static final class WeakVec3fRef extends WeakReference<Vector3f> implements Vec3fKey {
        final int xBits;
        final int yBits;
        final int zBits;
        final int hash;

        WeakVec3fRef(int xBits, int yBits, int zBits, Vector3f referent, ReferenceQueue<Vector3f> queue) {
            super(referent, queue);
            this.xBits = xBits;
            this.yBits = yBits;
            this.zBits = zBits;
            this.hash = mixHash(xBits, yBits, zBits);
        }

        @Override
        public int xBits() {
            return xBits;
        }

        @Override
        public int yBits() {
            return yBits;
        }

        @Override
        public int zBits() {
            return zBits;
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
            return keysEqual(this, obj);
        }
    }

    private static final class LookupVec3fKey implements Vec3fKey {
        private int xBits;
        private int yBits;
        private int zBits;
        private int hash;

        LookupVec3fKey set(int xBits, int yBits, int zBits) {
            this.xBits = xBits;
            this.yBits = yBits;
            this.zBits = zBits;
            this.hash = mixHash(xBits, yBits, zBits);
            return this;
        }

        @Override
        public int xBits() {
            return xBits;
        }

        @Override
        public int yBits() {
            return yBits;
        }

        @Override
        public int zBits() {
            return zBits;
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
            return keysEqual(this, obj);
        }
    }
}
