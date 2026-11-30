package com.atmmemopt.opt.jei;

import com.atmmemopt.config.AtmMemOptConfig;
import mezz.jei.api.ingredients.subtypes.UidContext;
import net.minecraft.world.item.ItemStack;

import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.Supplier;

/**
 * Module 33 (Client, JEI): bounded weak UID memoization that is active ONLY inside the
 * JEI registration window (JeiStarter.start() .. start() return, plus stop()).
 *
 * The computation itself is supplied by the mixin as the exact original JEI call, so a
 * cache hit returns precisely the value JEI would have computed. Stacks without any
 * registered JEI subtype interpreter bypass memoization completely (stock JEI 19.70
 * already returns {@code stack.getItem()} in O(1) with zero allocations) and only report
 * their UID via {@link #recordDirect(UidContext, Object)} for ON/OFF diagnostics.
 *
 * The cache is cleared on every new registration and on JEI shutdown, so no entry
 * survives a reload. Values are weakly referenced (with a ReferenceQueue) and the entry
 * count is capped.
 *
 * Diagnostics can also record the number of DISTINCT UIDs per UidContext. That count is
 * cache-independent, but maintaining it costs one set lookup per UID call (12M+ per JEI start
 * in ATM10), so it is opt-in via jeiDistinctTrackingDiagnostics (default OFF). That tracked
 * state is diagnostic-only: it never feeds a JEI value or a cache decision. With the flag ON,
 * run with enableJeiUidMemoization=true and false and compare the Ingredient/Recipe numbers in
 * /atmmemopt status - they must match exactly.
 */
public final class JeiUidMemoizationHelper {
    /** Call-path discriminator for the cache key (keeps plain and typed UIDs separate). */
    public static final int PATH_STACK = 0;
    public static final int PATH_TYPED = 1;

    /** Early-read fallback, kept in sync with the jeiUidCacheMaxEntries spec default. */
    private static final int DEFAULT_MAX_ENTRIES = 262144;
    /**
     * Staged C-05: the distinct-UID set holds strong UID references during JEI registration.
     * ATM10 observations are ~95k distinct UIDs, so 262,144 leaves ample headroom while
     * cutting the worst-case retained set by ~4x. Exact counting and the truncated flag
     * behaviour are unchanged.
     */
    private static final int MAX_DISTINCT_UIDS = 262_144;

    private static final ConcurrentMap<JeiUidCacheKey, ValueRef> CACHE = new ConcurrentHashMap<>();
    private static final ReferenceQueue<Object> STALE = new ReferenceQueue<>();
    private static final DistinctTracker DISTINCT_INGREDIENT = new DistinctTracker();
    private static final DistinctTracker DISTINCT_RECIPE = new DistinctTracker();
    private static final ConcurrentMap<UidContext, DistinctTracker> DISTINCT_OTHER = new ConcurrentHashMap<>();

    private static final LongAdder HITS = new LongAdder();
    private static final LongAdder MISSES = new LongAdder();
    private static final LongAdder CAP_REJECTIONS = new LongAdder();
    private static final LongAdder EVICTIONS = new LongAdder();
    private static final LongAdder UID_COMPUTATIONS = new LongAdder();

    private static volatile boolean active;
    private static volatile int maxEntries = DEFAULT_MAX_ENTRIES;
    /** M33 diagnostic opt-in (default OFF): gates all distinct-UID set work and counting. */
    private static volatile boolean distinctTrackingDiagnostics;
    private static volatile boolean truncated;
    private static volatile long epoch;
    private static volatile long lastHits;
    private static volatile long lastMisses;
    private static volatile long lastComputations;
    private static volatile int lastDistinctIngredient;
    private static volatile int lastDistinctRecipe;

    private JeiUidMemoizationHelper() {
    }

    /** Called on the client on mod config load/reload; safe before the spec is loaded. */
    public static void refreshConfig() {
        int cap;
        boolean diagnostics;
        try {
            cap = AtmMemOptConfig.JEI_UID_CACHE_MAX_ENTRIES.get();
            diagnostics = AtmMemOptConfig.JEI_DISTINCT_TRACKING_DIAGNOSTICS.get();
        } catch (IllegalStateException notLoaded) {
            String raw = AtmMemOptConfig.getEarlyString("jeiUidCacheMaxEntries", String.valueOf(DEFAULT_MAX_ENTRIES));
            cap = parseCap(raw);
            diagnostics = AtmMemOptConfig.getEarlyBoolean("jeiDistinctTrackingDiagnostics", false);
        }
        maxEntries = Math.max(0, cap);
        applyDiagnosticsFlag(diagnostics);
    }

    /** Applies the opt-in flag; package-private so tests can exercise both states directly. */
    static void applyDiagnosticsFlag(boolean enabled) {
        distinctTrackingDiagnostics = enabled;
    }

    private static int parseCap(String raw) {
        try {
            return Integer.parseInt(raw.trim());
        } catch (RuntimeException bad) {
            return DEFAULT_MAX_ENTRIES;
        }
    }

    /** Opens a fresh registration window; a new window always starts with an empty cache. */
    public static synchronized void beginRegistration() {
        clearCache();
        truncated = false;
        epoch++;
        active = true;
    }

    /** Closes the registration window, drops all cached UIDs and snapshots diagnostics. */
    public static synchronized void endRegistration() {
        if (!active) {
            return;
        }
        active = false;
        lastHits = HITS.sum();
        lastMisses = MISSES.sum();
        lastComputations = UID_COMPUTATIONS.sum();
        lastDistinctIngredient = distinctCount(UidContext.Ingredient);
        lastDistinctRecipe = distinctCount(UidContext.Recipe);
        clearCache();
    }

    /**
     * Records a UID computed directly by JEI on the subtype-less bypass path (no cache key
     * allocation, no cache lookup, no {@code CACHE.size()} check), keeping {@code distinctUid}
     * diagnostics identical to the full memoization path when the diagnostic opt-in is ON.
     */
    public static void recordDirect(UidContext context, Object uid) {
        if (active && context != null && uid != null) {
            trackUid(context, uid);
        }
    }

    /**
     * Returns the UID for this stack, using the cache when a registration window is
     * active. {@code computer} is the exact original JEI computation and is always called
     * when there is no usable cache entry (or when the stack is empty / invalid).
     */
    public static Object memoize(ItemStack stack, UidContext context, int path, Supplier<Object> computer) {
        if (!active || stack == null || stack.isEmpty() || context == null) {
            return computer.get();
        }
        JeiUidCacheKey key = JeiUidCacheKey.fromStack(stack, path, context);
        if (key == null) {
            return computer.get();
        }

        ValueRef ref = CACHE.get(key);
        Object cached = ref == null ? null : ref.get();
        if (cached != null) {
            HITS.increment();
            trackUid(context, cached);
            return cached;
        }

        MISSES.increment();
        Object computed = computer.get();
        if (computed == null) {
            return null;
        }
        trackUid(context, computed);
        int cap = maxEntries;
        if (cap <= 0 || CACHE.size() >= cap) {
            CAP_REJECTIONS.increment();
        } else {
            CACHE.put(key, new ValueRef(computed, STALE, key));
            drainStale();
        }
        return computed;
    }

    private static DistinctTracker trackerFor(UidContext context) {
        if (context == UidContext.Ingredient) {
            return DISTINCT_INGREDIENT;
        }
        if (context == UidContext.Recipe) {
            return DISTINCT_RECIPE;
        }
        return DISTINCT_OTHER.computeIfAbsent(context, ignored -> new DistinctTracker());
    }

    private static void trackUid(UidContext context, Object uid) {
        // Diagnostic-only opt-in: with the flag OFF (the default) neither the distinct sets
        // nor the diagnostic counter are touched. No JEI-visible value depends on either.
        if (!distinctTrackingDiagnostics) {
            return;
        }
        UID_COMPUTATIONS.increment();
        trackerFor(context).record(uid);
    }

    private static void drainStale() {
        ValueRef stale;
        while ((stale = (ValueRef) STALE.poll()) != null) {
            if (CACHE.remove(stale.key, stale)) {
                EVICTIONS.increment();
            }
        }
    }

    /** Clears the cache and the distinct-UID tracking sets; keeps the displayed counters. */
    public static synchronized int clearCache() {
        int size = CACHE.size();
        CACHE.clear();
        DISTINCT_INGREDIENT.clear();
        DISTINCT_RECIPE.clear();
        DISTINCT_OTHER.clear();
        while (STALE.poll() != null) {
            // drop queued refs too
        }
        return size;
    }

    /** Resets displayed diagnostics only (the cache itself is cleared as well). */
    public static synchronized void resetDiag() {
        clearCache();
        HITS.reset();
        MISSES.reset();
        CAP_REJECTIONS.reset();
        EVICTIONS.reset();
        UID_COMPUTATIONS.reset();
        lastHits = 0;
        lastMisses = 0;
        lastComputations = 0;
        lastDistinctIngredient = 0;
        lastDistinctRecipe = 0;
        truncated = false;
    }

    private static int distinctCount(UidContext context) {
        if (context == UidContext.Ingredient) {
            return DISTINCT_INGREDIENT.size();
        }
        if (context == UidContext.Recipe) {
            return DISTINCT_RECIPE.size();
        }
        DistinctTracker tracker = DISTINCT_OTHER.get(context);
        return tracker == null ? 0 : tracker.size();
    }

    public static boolean isActive() {
        return active;
    }

    public static long getEpoch() {
        return epoch;
    }

    public static long getHits() {
        return HITS.sum();
    }

    public static long getMisses() {
        return MISSES.sum();
    }

    public static long getLastHits() {
        return lastHits;
    }

    public static long getLastMisses() {
        return lastMisses;
    }

    public static long getLastComputations() {
        return lastComputations;
    }

    public static long getUidComputations() {
        return UID_COMPUTATIONS.sum();
    }

    public static int getCacheSize() {
        return CACHE.size();
    }

    public static int getMaxEntries() {
        return maxEntries;
    }

    public static long getCapRejections() {
        return CAP_REJECTIONS.sum();
    }

    public static long getEvictions() {
        return EVICTIONS.sum();
    }

    /** Distinct UID keys observed this registration; compare ON vs OFF - must be equal. */
    public static int getDistinctIngredientUids() {
        return active ? distinctCount(UidContext.Ingredient) : lastDistinctIngredient;
    }

    /** Distinct UID keys observed this registration; compare ON vs OFF - must be equal. */
    public static int getDistinctRecipeUids() {
        return active ? distinctCount(UidContext.Recipe) : lastDistinctRecipe;
    }

    public static boolean isTruncated() {
        return truncated;
    }

    public static String status() {
        return String.format(
                "M33 active=%s epoch=%d hits=%d misses=%d cache=%d/%d capRej=%d evicted=%d "
                        + "distinctDiag=%s uidComputations=%d distinctUid[Ingredient=%d,Recipe=%d] truncated=%s",
                active ? "yes" : "no", epoch, HITS.sum(), MISSES.sum(), CACHE.size(), maxEntries,
                CAP_REJECTIONS.sum(), EVICTIONS.sum(), distinctTrackingDiagnostics ? "on" : "off",
                UID_COMPUTATIONS.sum(), getDistinctIngredientUids(), getDistinctRecipeUids(), truncated
        );
    }

    private static final class DistinctTracker {
        final Set<Object> set = ConcurrentHashMap.newKeySet();
        final AtomicInteger count = new AtomicInteger();

        void record(Object uid) {
            // Lock-free read fast-path: avoids ConcurrentHashMap.putVal's synchronized(binHead)
            // on the ~99% of calls where the UID is already present, and eliminates per-call
            // ConcurrentHashMap#size() counter-cell summation.
            if (set.contains(uid)) {
                return;
            }
            if (set.add(uid)) {
                if (count.incrementAndGet() > MAX_DISTINCT_UIDS) {
                    truncated = true;
                    if (set.remove(uid)) {
                        count.decrementAndGet();
                    }
                }
            }
        }

        int size() {
            return count.get();
        }

        void clear() {
            set.clear();
            count.set(0);
        }
    }

    private static final class ValueRef extends WeakReference<Object> {
        final JeiUidCacheKey key;

        ValueRef(Object value, ReferenceQueue<Object> queue, JeiUidCacheKey key) {
            super(value, queue);
            this.key = key;
        }
    }
}
