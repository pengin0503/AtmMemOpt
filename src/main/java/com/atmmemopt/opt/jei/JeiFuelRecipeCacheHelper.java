package com.atmmemopt.opt.jei;

import java.lang.ref.WeakReference;
import java.util.List;
import java.util.concurrent.atomic.LongAdder;

/**
 * Module 8a (Client, JEI): Memoizes FuelRecipeMaker#getFuelRecipes(IIngredientManager)
 * per IIngredientManager instance so VanillaPlugin's duplicate 90,000+ item scan only runs once.
 */
public final class JeiFuelRecipeCacheHelper {
    /** Manager and result are published together in one volatile field so a concurrent
     * getCached() can never pair a new manager with the previous manager's result. */
    private static volatile CacheEntry lastEntry = CacheEntry.EMPTY;
    private static final LongAdder HITS = new LongAdder();

    private JeiFuelRecipeCacheHelper() {
    }

    public static List<?> getCached(Object ingredientManager) {
        if (ingredientManager == null) {
            return null;
        }
        CacheEntry entry = lastEntry;
        if (entry.manager() == null || entry.manager().get() != ingredientManager) {
            return null;
        }
        List<?> cached = entry.result() == null ? null : entry.result().get();
        if (cached != null) {
            HITS.increment();
            return cached;
        }
        return null;
    }

    public static void put(Object ingredientManager, List<?> result) {
        if (ingredientManager != null && result != null) {
            lastEntry = new CacheEntry(
                    new WeakReference<>(ingredientManager),
                    new WeakReference<>(result)
            );
        }
    }

    public static void clearCache() {
        lastEntry = CacheEntry.EMPTY;
        HITS.reset();
    }

    public static long getHits() {
        return HITS.sum();
    }

    private record CacheEntry(WeakReference<Object> manager, WeakReference<List<?>> result) {
        static final CacheEntry EMPTY = new CacheEntry(null, null);
    }
}
