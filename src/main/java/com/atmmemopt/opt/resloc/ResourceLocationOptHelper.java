package com.atmmemopt.opt.resloc;

import com.atmmemopt.config.AtmMemOptConfig;
import net.minecraft.resources.ResourceLocation;

import java.lang.ref.Reference;
import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.LongAdder;

/**
 * Module 12: Interns ResourceLocation namespace strings (zero-alloc fast path for "minecraft")
 * and deduplicates identical ResourceLocation instances within a bounded weak cache.
 */
public final class ResourceLocationOptHelper {
    private static final ConcurrentHashMap<String, String> NAMESPACE_CACHE = new ConcurrentHashMap<>(512);
    /**
     * Self-keyed weak cache: each KeyedResLocRef implements LocKey and is stored as both key
     * and value, eliminating a separate ResLocKey object per cached ResourceLocation (~24 B/entry).
     */
    private static final ConcurrentHashMap<LocKey, KeyedResLocRef> CACHE = new ConcurrentHashMap<>(16384);
    private static final ReferenceQueue<ResourceLocation> QUEUE = new ReferenceQueue<>();

    private static final LongAdder NAMESPACE_HITS = new LongAdder();
    private static final LongAdder INSTANCE_HITS = new LongAdder();
    private static final LongAdder INSTANCE_CAP_REJECTIONS = new LongAdder();
    private static final LongAdder INSTANCE_EVICTIONS = new LongAdder();
    private static final LongAdder NAMESPACE_EVICTIONS = new LongAdder();
    private static final LongAdder TRIM_RUNS = new LongAdder();
    private static final LongAdder TRIM_PURGED = new LongAdder();
    private static final LongAdder SHRINK_RUNS = new LongAdder();
    private static final LongAdder SHRINK_EVICTED = new LongAdder();

    /**
     * Conservative per-entry metadata size estimate (KeyedResLocRef ~64 B from Spark heap
     * summary; excludes CHM Node overhead so reported savings never over-estimate).
     */
    private static final long ESTIMATED_BYTES_PER_ENTRY = 64L;

    /**
     * Monotonic epoch counter for cold-entry detection. Entries start with lastHitEpoch = 0
     * on insertion and are stamped with CURRENT_EPOCH on any cache hit. At shrink time, any
     * entry with lastHitEpoch < currentEpoch had zero hits in the current epoch and is evicted.
     */
    private static final AtomicInteger CURRENT_EPOCH = new AtomicInteger(1);

    /** Reusable lookup key so cache hits do not allocate a key per call. */
    private static final ThreadLocal<LookupKey> LOOKUP_KEY = ThreadLocal.withInitial(LookupKey::new);

    private static volatile int cachedMaxEntries = 262144;
    private static volatile int cachedMaxNamespaceEntries = 4096;
    private static volatile boolean configLoaded = false;
    private static volatile boolean conservativeCache = false;
    /** Runtime mirror of RAM + M12 + enablePostLoadCacheTrim; trim/shrink is a no-op when false. */
    private static volatile boolean trimEnabled = true;
    /** Active-burst guard: trim/shrink is a no-op while a reload burst is in flight. */
    private static volatile boolean reloadActive = false;
    private static volatile int lastTrimBefore = 0;
    private static volatile int lastTrimAfter = 0;
    private static volatile int lastShrinkBefore = 0;
    private static volatile int lastShrinkAfter = 0;

    static {
        NAMESPACE_CACHE.put(ResourceLocation.DEFAULT_NAMESPACE, ResourceLocation.DEFAULT_NAMESPACE);
        NAMESPACE_CACHE.put(ResourceLocation.REALMS_NAMESPACE, ResourceLocation.REALMS_NAMESPACE);
    }

    private ResourceLocationOptHelper() {
    }

    public static void refreshConfig() {
        if (!AtmMemOptConfig.isSpecLoaded()) {
            return;
        }
        try {
            trimEnabled = AtmMemOptConfig.ENABLE_RAM_OPTIMIZATIONS.get()
                    && AtmMemOptConfig.ENABLE_RESOURCE_LOCATION_OPT.get()
                    && AtmMemOptConfig.ENABLE_POST_LOAD_CACHE_TRIM.get();
            conservativeCache = AtmMemOptConfig.RESOURCE_LOCATION_CONSERVATIVE_CACHE.get();
            int configured = AtmMemOptConfig.RESOURCE_LOCATION_MAX_CACHE_ENTRIES.get();
            // Conservative mode halves the effective instance-cache cap on every refresh.
            cachedMaxEntries = conservativeCache ? configured / 2 : configured;
            cachedMaxNamespaceEntries = AtmMemOptConfig.RESOURCE_LOCATION_NAMESPACE_MAX_ENTRIES.get();
            configLoaded = true;
            drainQueue();
            if (CACHE.size() > cachedMaxEntries) {
                INSTANCE_EVICTIONS.add(CACHE.size());
                CACHE.clear();
            }
            if (NAMESPACE_CACHE.size() > cachedMaxNamespaceEntries) {
                NAMESPACE_EVICTIONS.add(NAMESPACE_CACHE.size());
                NAMESPACE_CACHE.clear();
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

    private static int getMaxNamespaceEntries() {
        if (!configLoaded && AtmMemOptConfig.isSpecLoaded()) {
            refreshConfig();
        }
        return cachedMaxNamespaceEntries;
    }

    public static String internNamespace(String namespace) {
        if (namespace == null) {
            return null;
        }
        if (namespace == ResourceLocation.DEFAULT_NAMESPACE) {
            return ResourceLocation.DEFAULT_NAMESPACE;
        }
        if (ResourceLocation.DEFAULT_NAMESPACE.equals(namespace)) {
            NAMESPACE_HITS.increment();
            return ResourceLocation.DEFAULT_NAMESPACE;
        }
        String existing = NAMESPACE_CACHE.get(namespace);
        if (existing != null) {
            if (existing != namespace) {
                NAMESPACE_HITS.increment();
            }
            return existing;
        }
        if (NAMESPACE_CACHE.size() < getMaxNamespaceEntries()) {
            String prev = NAMESPACE_CACHE.putIfAbsent(namespace, namespace);
            if (prev != null) {
                NAMESPACE_HITS.increment();
                return prev;
            }
        }
        return namespace;
    }

    public static ResourceLocation intern(ResourceLocation rl) {
        if (rl == null) {
            return null;
        }
        int maxEntries = getMaxEntries();
        if (maxEntries <= 0) {
            return rl;
        }

        // Probe with a thread-local mutable key first; the ResLocKey + result holder +
        // ReferenceQueue drain are only executed on the miss/insert path.
        String namespace = rl.getNamespace();
        String path = rl.getPath();
        LookupKey lookupKey = LOOKUP_KEY.get().set(namespace, path);
        KeyedResLocRef fastRef;
        try {
            fastRef = CACHE.get(lookupKey);
        } finally {
            // Do not keep mod namespace/path strings alive in the thread-local between lookups.
            // The key is re-set() before each reuse, so clearing it here is always safe.
            lookupKey.clear();
        }
        if (fastRef != null) {
            ResourceLocation cached = fastRef.get();
            if (cached != null) {
                fastRef.touch(CURRENT_EPOCH.get());
                if (cached != rl) {
                    INSTANCE_HITS.increment();
                }
                return cached;
            }
        }

        drainQueue();

        if (CACHE.size() >= maxEntries) {
            INSTANCE_CAP_REJECTIONS.increment();
            return rl;
        }

        KeyedResLocRef candidateRef = new KeyedResLocRef(namespace, path, rl, QUEUE);
        final ResourceLocation[] resultHolder = new ResourceLocation[1];
        CACHE.compute(candidateRef, (k, existingRef) -> {
            if (existingRef != null) {
                ResourceLocation cached = existingRef.get();
                if (cached != null) {
                    existingRef.touch(CURRENT_EPOCH.get());
                    if (cached != rl) {
                        INSTANCE_HITS.increment();
                    }
                    resultHolder[0] = cached;
                    return existingRef;
                }
            }
            if (CACHE.size() >= maxEntries) {
                INSTANCE_CAP_REJECTIONS.increment();
                resultHolder[0] = rl;
                return null;
            }
            resultHolder[0] = rl;
            return candidateRef;
        });
        return resultHolder[0];
    }

    public static int clearWeakCache() {
        int removed = CACHE.size() + NAMESPACE_CACHE.size();
        CACHE.clear();
        NAMESPACE_CACHE.clear();
        while (QUEUE.poll() != null) {
            // drain
        }
        return removed;
    }

    /** Marks the start of a reload burst; {@link #trimClearedEntries()} is a no-op until {@link #endReload()}. */
    public static void beginReload() {
        reloadActive = true;
    }

    /** Marks the end of a reload burst, allowing subsequent {@link #trimClearedEntries()} calls to run. */
    public static void endReload() {
        reloadActive = false;
    }

    public static boolean isReloadActive() {
        return reloadActive;
    }

    public static boolean isTrimEnabled() {
        return trimEnabled;
    }

    /**
     * Dead-reference-only trim, intended for existing reload/startup completion hooks
     * (client resource-reload listener and TagsUpdatedEvent).
     *
     * <p>Only entries whose {@link WeakReference#get() referent} is already null may be
     * removed. A cleared ResourceLocation referent is provably unreachable, so dropping its
     * weak node cannot change interning results for any live ResourceLocation; the namespace
     * string cache is strong and is deliberately untouched. The bounded sweep also catches
     * refs cleared by GC but not yet enqueued.
     *
     * @return number of cleared entries removed (0 when trim is disabled or a reload burst is active)
     */
    public static int trimClearedEntries() {
        if (!trimEnabled || reloadActive) {
            return 0;
        }
        int before = CACHE.size();
        int purged = drainQueue();
        purged += purgeClearedEntries();
        int after = CACHE.size();
        TRIM_RUNS.increment();
        TRIM_PURGED.add(purged);
        lastTrimBefore = before;
        lastTrimAfter = after;
        return purged;
    }

    /**
     * Cold-entry shrink for post-load/reload completion.
     *
     * <p>Evicts entries with {@code lastHitEpoch < currentEpoch} — i.e., one-shot entries
     * inserted during the load burst that were never looked up again, or entries untouched
     * across an entire epoch. Any entry looked up during the current epoch has
     * {@code lastHitEpoch == currentEpoch} and is retained.
     *
     * <p>Correctness proof:
     * <ul>
     *   <li>M12 is a pure interning/dedup cache: a miss recomputes/retains an equal
     *       {@link ResourceLocation}, so evicting a cold entry never affects correctness.</li>
     *   <li>Removal uses {@code CACHE.computeIfPresent} with strict reference identity
     *       ({@code v == ref}) and a re-check of {@code v.lastHitEpoch < epoch} under the
     *       CHM bin lock, so a concurrent {@code intern()} replacement or concurrent hit
     *       cannot be lost or corrupted.</li>
     *   <li>Never runs while {@code reloadActive} is true or {@code trimEnabled} is false.</li>
     * </ul>
     *
     * @return number of cold entries evicted (0 when trim is disabled or a reload burst is active)
     */
    public static int shrinkColdEntries() {
        if (!trimEnabled || reloadActive) {
            return 0;
        }
        int epoch = CURRENT_EPOCH.get();
        int before = CACHE.size();
        int evicted = 0;
        for (Map.Entry<LocKey, KeyedResLocRef> entry : CACHE.entrySet()) {
            KeyedResLocRef value = entry.getValue();
            if (value.lastHitEpoch < epoch && removeResLocIfCold(value, epoch)) {
                evicted++;
            }
        }
        CURRENT_EPOCH.compareAndSet(epoch, epoch == Integer.MAX_VALUE ? 1 : epoch + 1);
        int after = CACHE.size();
        SHRINK_RUNS.increment();
        SHRINK_EVICTED.add(evicted);
        lastShrinkBefore = before;
        lastShrinkAfter = after;
        return evicted;
    }

    private static boolean removeResLocIfCold(KeyedResLocRef ref, int epoch) {
        final boolean[] removed = {false};
        CACHE.computeIfPresent(ref, (k, v) -> {
            if (v == ref && v.lastHitEpoch < epoch) {
                removed[0] = true;
                return null;
            }
            return v;
        });
        return removed[0];
    }

    /** Drains cleared refs from the queue and returns the number of cache entries removed. */
    private static int drainQueue() {
        int removed = 0;
        Reference<? extends ResourceLocation> ref;
        while ((ref = QUEUE.poll()) != null) {
            KeyedResLocRef keyed = (KeyedResLocRef) ref;
            if (removeResLocIfCurrent(keyed)) {
                removed++;
            }
        }
        return removed;
    }

    /** Sweeps values whose referent is already cleared but which are not enqueued yet. */
    private static int purgeClearedEntries() {
        int purged = 0;
        for (Map.Entry<LocKey, KeyedResLocRef> entry : CACHE.entrySet()) {
            KeyedResLocRef value = entry.getValue();
            if (value.get() == null && removeResLocIfCurrent(value)) {
                purged++;
            }
        }
        return purged;
    }

    /**
     * Removes the entry only while it still maps to this exact weak ref. Value equality is
     * not enough here: KeyedResLocRef.equals() compares namespace/path, so a concurrent
     * intern() may have installed a live replacement under an equal key. The identity check
     * inside computeIfPresent keeps that live replacement.
     */
    private static boolean removeResLocIfCurrent(KeyedResLocRef ref) {
        final boolean[] removed = {false};
        CACHE.computeIfPresent(ref, (k, v) -> {
            if (v == ref) {
                removed[0] = true;
                return null;
            }
            return v;
        });
        return removed[0];
    }

    public static long getNamespaceHits() {
        return NAMESPACE_HITS.sum();
    }

    public static long getInstanceHits() {
        return INSTANCE_HITS.sum();
    }

    public static long getInstanceCapRejections() {
        return INSTANCE_CAP_REJECTIONS.sum();
    }

    public static int getCacheSize() {
        drainQueue();
        return CACHE.size();
    }

    public static int getNamespaceCacheSize() {
        return NAMESPACE_CACHE.size();
    }

    public static int getCachedMaxEntries() {
        return getMaxEntries();
    }

    public static int getCachedMaxNamespaceEntries() {
        return getMaxNamespaceEntries();
    }

    public static long getInstanceEvictions() {
        return INSTANCE_EVICTIONS.sum();
    }

    public static long getNamespaceEvictions() {
        return NAMESPACE_EVICTIONS.sum();
    }

    public static long getTrimRuns() {
        return TRIM_RUNS.sum();
    }

    public static long getTrimPurged() {
        return TRIM_PURGED.sum();
    }

    public static int getLastTrimBefore() {
        return lastTrimBefore;
    }

    public static int getLastTrimAfter() {
        return lastTrimAfter;
    }

    public static long getShrinkRuns() {
        return SHRINK_RUNS.sum();
    }

    public static long getShrinkEvicted() {
        return SHRINK_EVICTED.sum();
    }

    public static int getLastShrinkBefore() {
        return lastShrinkBefore;
    }

    public static int getLastShrinkAfter() {
        return lastShrinkAfter;
    }

    public static long getEstimatedShrinkBytesFreed() {
        return SHRINK_EVICTED.sum() * ESTIMATED_BYTES_PER_ENTRY;
    }

    /**
     * Common view of a cache key: the immutable stored KeyedResLocRef and the mutable lookup probe
     * compare through this type so equals() is symmetric in both directions.
     */
    private interface LocKey {
        String namespace();
        String path();
        int hash();
    }

    private static boolean keysEqual(LocKey self, Object obj) {
        if (self == obj) return true;
        if (!(obj instanceof LocKey other)) return false;
        return self.hash() == other.hash()
                && (self.namespace() == other.namespace() || self.namespace().equals(other.namespace()))
                && (self.path() == other.path() || self.path().equals(other.path()));
    }

    private static final class KeyedResLocRef extends WeakReference<ResourceLocation> implements LocKey {
        final String namespace;
        final String path;
        final int hash;
        /** 0 = never hit since insertion; otherwise the CURRENT_EPOCH of the most recent hit. */
        volatile int lastHitEpoch;

        KeyedResLocRef(String namespace, String path, ResourceLocation referent, ReferenceQueue<ResourceLocation> queue) {
            super(referent, queue);
            this.namespace = namespace;
            this.path = path;
            this.hash = 31 * namespace.hashCode() + path.hashCode();
        }

        void touch(int epoch) {
            if (lastHitEpoch != epoch) {
                lastHitEpoch = epoch;
            }
        }

        @Override
        public String namespace() {
            return namespace;
        }

        @Override
        public String path() {
            return path;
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

    /**
     * Mutable, thread-local CHM lookup key. Only ever used for get(); insertion always
     * allocates a fresh immutable ResLocKey so the map never sees a mutated key.
     */
    private static final class LookupKey implements LocKey {
        private String namespace;
        private String path;
        private int hash;

        LookupKey set(String namespace, String path) {
            this.namespace = namespace;
            this.path = path;
            this.hash = 31 * namespace.hashCode() + path.hashCode();
            return this;
        }

        void clear() {
            this.namespace = null;
            this.path = null;
            this.hash = 0;
        }

        @Override
        public String namespace() {
            return namespace;
        }

        @Override
        public String path() {
            return path;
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
