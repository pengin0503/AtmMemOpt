package com.atmmemopt.opt.jei;

import com.atmmemopt.config.AtmMemOptConfig;
import net.minecraft.core.Holder;
import net.minecraft.core.component.DataComponentPatch;
import net.minecraft.world.item.Item;

import java.lang.ref.Reference;
import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;

/**
 * Module 28 (Client, JEI): Deduplicates immutable JEI NormalizedTypedItem and
 * NormalizedTypedItemStack instances created across hundreds of thousands of recipes.
 *
 * Safety guarantees:
 * - Client-only (JEI does not run on dedicated servers).
 * - Plain items are keyed only by the single built-in registry Holder<Item> returned by
 *   ItemLike#asItem().builtInRegistryHolder(); this path is not safe for cross-registry holders.
 * - Patched items are keyed by strict identity (==) on both Holder<Item> and DataComponentPatch,
 *   using WeakReference<DataComponentPatch> in the key so stale patches are never strongly retained
 *   and cross-registry-set collisions are impossible.
 * - Cleared automatically on LoggingOut / TagsUpdatedEvent / purge-caches.
 */
public final class JeiTypedItemStackOptHelper {
    private static final ConcurrentHashMap<Holder<Item>, KeyedPlainRef> PLAIN_CACHE = new ConcurrentHashMap<>(8192);
    private static final ConcurrentHashMap<PatchKey, KeyedPatchedRef> PATCHED_CACHE = new ConcurrentHashMap<>(8192);
    private static final ReferenceQueue<Object> QUEUE = new ReferenceQueue<>();

    private static final ThreadLocal<LookupPatchKey> LOOKUP_KEY = ThreadLocal.withInitial(LookupPatchKey::new);

    private static final LongAdder PLAIN_HITS = new LongAdder();
    private static final LongAdder PATCHED_HITS = new LongAdder();
    private static final LongAdder CAP_REJECTIONS = new LongAdder();
    private static final LongAdder EVICTIONS = new LongAdder();
    private static final LongAdder TRIM_RUNS = new LongAdder();
    private static final LongAdder TRIM_PURGED = new LongAdder();

    private static volatile int cachedMaxEntries = 262144;
    private static volatile boolean configLoaded = false;
    /** Runtime mirror of RAM + M28 + enablePostLoadCacheTrim; trim is a no-op when false. */
    private static volatile boolean trimEnabled = true;
    /** Active-burst guard: trim is a no-op while a JEI registration burst is in flight. */
    private static volatile boolean registrationActive = false;
    private static volatile int lastTrimBefore = 0;
    private static volatile int lastTrimAfter = 0;

    private JeiTypedItemStackOptHelper() {
    }

    public static void refreshConfig() {
        if (!AtmMemOptConfig.isSpecLoaded()) {
            return;
        }
        try {
            cachedMaxEntries = AtmMemOptConfig.JEI_TYPED_ITEM_STACK_MAX_CACHE_ENTRIES.get();
            trimEnabled = AtmMemOptConfig.ENABLE_RAM_OPTIMIZATIONS.get()
                    && AtmMemOptConfig.ENABLE_JEI_TYPED_ITEM_STACK_DEDUP.get()
                    && AtmMemOptConfig.ENABLE_POST_LOAD_CACHE_TRIM.get();
            configLoaded = true;
            drainQueue();
            if (PATCHED_CACHE.size() > cachedMaxEntries) {
                EVICTIONS.add(PATCHED_CACHE.size());
                PATCHED_CACHE.clear();
            }
            if (PLAIN_CACHE.size() > cachedMaxEntries) {
                EVICTIONS.add(PLAIN_CACHE.size());
                PLAIN_CACHE.clear();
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

    public static <T> T internPlain(Holder<Item> itemHolder, T instance) {
        if (itemHolder == null || instance == null) {
            return instance;
        }
        int maxEntries = getMaxEntries();
        if (maxEntries <= 0) {
            return instance;
        }
        drainQueue();

        KeyedPlainRef fastRef = PLAIN_CACHE.get(itemHolder);
        if (fastRef != null) {
            Object cached = fastRef.get();
            if (cached != null) {
                if (cached != instance) {
                    PLAIN_HITS.increment();
                }
                @SuppressWarnings("unchecked")
                T typed = (T) cached;
                return typed;
            }
        }

        // The configured cap applies per cache (plain and patched), not to their sum.
        int plainCap = maxEntries;
        if (PLAIN_CACHE.size() >= plainCap) {
            CAP_REJECTIONS.increment();
            return instance;
        }

        final Object[] resultHolder = new Object[1];
        PLAIN_CACHE.compute(itemHolder, (k, existingRef) -> {
            if (existingRef != null) {
                Object cached = existingRef.get();
                if (cached != null) {
                    if (cached != instance) {
                        PLAIN_HITS.increment();
                    }
                    resultHolder[0] = cached;
                    return existingRef;
                }
            }
            if (PLAIN_CACHE.size() >= plainCap) {
                CAP_REJECTIONS.increment();
                resultHolder[0] = instance;
                return null;
            }
            resultHolder[0] = instance;
            return new KeyedPlainRef(k, instance, QUEUE);
        });
        @SuppressWarnings("unchecked")
        T typed = (T) resultHolder[0];
        return typed;
    }

    public static <T> T intern(Holder<Item> itemHolder, DataComponentPatch patch, T instance) {
        if (itemHolder == null || instance == null) {
            return instance;
        }
        if (patch == null || patch.isEmpty()) {
            return internPlain(itemHolder, instance);
        }
        int maxEntries = getMaxEntries();
        if (maxEntries <= 0) {
            return instance;
        }
        drainQueue();

        LookupPatchKey lookup = LOOKUP_KEY.get().set(itemHolder, patch);
        KeyedPatchedRef fastRef;
        try {
            fastRef = PATCHED_CACHE.get(lookup);
        } finally {
            lookup.clear();
        }
        if (fastRef != null) {
            Object cached = fastRef.get();
            if (cached != null) {
                if (cached != instance) {
                    PATCHED_HITS.increment();
                }
                @SuppressWarnings("unchecked")
                T typed = (T) cached;
                return typed;
            }
        }

        if (PATCHED_CACHE.size() >= maxEntries) {
            CAP_REJECTIONS.increment();
            return instance;
        }

        KeyedPatchedRef candidateRef = new KeyedPatchedRef(itemHolder, patch, instance, QUEUE);
        final Object[] resultHolder = new Object[1];
        PATCHED_CACHE.compute(candidateRef, (k, existingRef) -> {
            if (existingRef != null) {
                Object cached = existingRef.get();
                if (cached != null) {
                    if (cached != instance) {
                        PATCHED_HITS.increment();
                    }
                    resultHolder[0] = cached;
                    return existingRef;
                }
            }
            if (PATCHED_CACHE.size() >= maxEntries) {
                CAP_REJECTIONS.increment();
                resultHolder[0] = instance;
                return null;
            }
            resultHolder[0] = instance;
            return candidateRef;
        });
        @SuppressWarnings("unchecked")
        T typed = (T) resultHolder[0];
        return typed;
    }

    public static int clearCache() {
        int removed = PLAIN_CACHE.size() + PATCHED_CACHE.size();
        PLAIN_CACHE.clear();
        PATCHED_CACHE.clear();
        while (QUEUE.poll() != null) {
            // drain
        }
        return removed;
    }

    /** Marks the start of a JEI registration burst; {@link #trimClearedEntries()} is a no-op until {@link #endRegistration()}. */
    public static void beginRegistration() {
        registrationActive = true;
    }

    /** Marks the end of a JEI registration burst, allowing subsequent {@link #trimClearedEntries()} calls to run. */
    public static void endRegistration() {
        registrationActive = false;
    }

    public static boolean isRegistrationActive() {
        return registrationActive;
    }

    public static boolean isTrimEnabled() {
        return trimEnabled;
    }

    /**
     * Dead-reference-only trim, intended for the JEI registration-end lifecycle point.
     *
     * <p>Only entries whose {@link WeakReference#get() referent} is already null — or, for
     * patched entries, whose {@code patchRef.get()} is already null so the key can never match
     * any future lookup — may be removed. Those entries are provably unreachable, so dropping
     * the cache node cannot change any live interning result. A weak ref only reaches
     * {@code get() == null} before GC enqueues it on some VMs; the bounded sweep closes that
     * gap. A live entry is never a removal candidate, even when a stale key for the same
     * holder+patch remains.
     *
     * @return number of cleared entries removed (0 when trim is disabled or registration is active)
     */
    public static int trimClearedEntries() {
        if (!trimEnabled || registrationActive) {
            return 0;
        }
        int before = PLAIN_CACHE.size() + PATCHED_CACHE.size();
        int purged = drainQueue();
        purged += purgeClearedEntries();
        int after = PLAIN_CACHE.size() + PATCHED_CACHE.size();
        TRIM_RUNS.increment();
        TRIM_PURGED.add(purged);
        lastTrimBefore = before;
        lastTrimAfter = after;
        return purged;
    }

    /** Drains cleared refs from the queue and returns the number of cache entries removed. */
    private static int drainQueue() {
        int removed = 0;
        Reference<?> ref;
        while ((ref = QUEUE.poll()) != null) {
            if (ref instanceof KeyedPlainRef plainRef) {
                if (PLAIN_CACHE.remove(plainRef.key, plainRef)) {
                    removed++;
                }
            } else if (ref instanceof KeyedPatchedRef patchedRef) {
                // Remove by value identity with an O(1) bin lookup: equals() can match a live
                // replacement ref that compute() inserted for the same holder+patch after
                // this ref went stale.
                if (removePatchedIfCurrent(patchedRef)) {
                    removed++;
                }
            }
        }
        return removed;
    }

    /** Sweeps values whose referent is already cleared but which are not enqueued yet. */
    private static int purgeClearedEntries() {
        int purged = 0;
        for (Map.Entry<Holder<Item>, KeyedPlainRef> entry : PLAIN_CACHE.entrySet()) {
            KeyedPlainRef value = entry.getValue();
            if (value.get() == null && PLAIN_CACHE.remove(entry.getKey(), value)) {
                purged++;
            }
        }
        for (Map.Entry<PatchKey, KeyedPatchedRef> entry : PATCHED_CACHE.entrySet()) {
            KeyedPatchedRef value = entry.getValue();
            if ((value.get() == null || value.patch() == null) && removePatchedIfCurrent(value)) {
                purged++;
            }
        }
        return purged;
    }

    private static boolean removePatchedIfCurrent(KeyedPatchedRef ref) {
        final boolean[] removed = {false};
        PATCHED_CACHE.computeIfPresent(ref, (k, v) -> {
            if (v == ref) {
                removed[0] = true;
                return null;
            }
            return v;
        });
        return removed[0];
    }

    public static long getPlainHits() {
        return PLAIN_HITS.sum();
    }

    public static long getPatchedHits() {
        return PATCHED_HITS.sum();
    }

    public static long getCapRejections() {
        return CAP_REJECTIONS.sum();
    }

    public static long getEvictions() {
        return EVICTIONS.sum();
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

    public static int getPlainCacheSize() {
        drainQueue();
        return PLAIN_CACHE.size();
    }

    public static int getPatchedCacheSize() {
        drainQueue();
        return PATCHED_CACHE.size();
    }

    public static int getCachedMaxEntries() {
        return getMaxEntries();
    }

    private static final class KeyedPlainRef extends WeakReference<Object> {
        final Holder<Item> key;

        KeyedPlainRef(Holder<Item> key, Object referent, ReferenceQueue<Object> queue) {
            super(referent, queue);
            this.key = key;
        }
    }

    private interface PatchKey {
        Holder<Item> itemHolder();
        DataComponentPatch patch();
        int hash();
    }

    private static int mixHash(Holder<Item> itemHolder, DataComponentPatch patch) {
        return System.identityHashCode(itemHolder) * 31 + System.identityHashCode(patch);
    }

    private static boolean patchKeysEqual(PatchKey self, Object obj) {
        if (self == obj) return true;
        if (!(obj instanceof PatchKey other)) return false;
        if (self.hash() != other.hash() || self.itemHolder() != other.itemHolder()) {
            return false;
        }
        DataComponentPatch p1 = self.patch();
        return p1 != null && p1 == other.patch();
    }

    private static final class KeyedPatchedRef extends WeakReference<Object> implements PatchKey {
        final Holder<Item> itemHolder;
        final WeakReference<DataComponentPatch> patchRef;
        final int hash;

        KeyedPatchedRef(
                Holder<Item> itemHolder, DataComponentPatch patch,
                Object referent, ReferenceQueue<Object> queue
        ) {
            super(referent, queue);
            this.itemHolder = itemHolder;
            this.patchRef = new WeakReference<>(patch);
            this.hash = mixHash(itemHolder, patch);
        }

        @Override
        public Holder<Item> itemHolder() {
            return itemHolder;
        }

        @Override
        public DataComponentPatch patch() {
            return patchRef.get();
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
            return patchKeysEqual(this, obj);
        }
    }

    private static final class LookupPatchKey implements PatchKey {
        private Holder<Item> itemHolder;
        private DataComponentPatch patch;
        private int hash;

        LookupPatchKey set(Holder<Item> itemHolder, DataComponentPatch patch) {
            this.itemHolder = itemHolder;
            this.patch = patch;
            this.hash = mixHash(itemHolder, patch);
            return this;
        }

        void clear() {
            this.itemHolder = null;
            this.patch = null;
            this.hash = 0;
        }

        @Override
        public Holder<Item> itemHolder() {
            return itemHolder;
        }

        @Override
        public DataComponentPatch patch() {
            return patch;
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
            return patchKeysEqual(this, obj);
        }
    }
}
