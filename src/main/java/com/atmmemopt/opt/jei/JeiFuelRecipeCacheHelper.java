package com.atmmemopt.opt.jei;

import java.lang.ref.WeakReference;
import java.util.List;
import java.util.concurrent.atomic.LongAdder;

/**
 * Module 8a (Client, JEI): Memoizes FuelRecipeMaker#getFuelRecipes(IIngredientManager)
 * per IIngredientManager instance so VanillaPlugin's duplicate 90,000+ item scan only runs once.
 */
public final class JeiFuelRecipeCacheHelper {
    private static volatile WeakReference<Object> lastManager = new WeakReference<>(null);
    private static volatile WeakReference<List<?>> lastResult = new WeakReference<>(null);
    private static final LongAdder HITS = new LongAdder();

    private JeiFuelRecipeCacheHelper() {
    }

    public static List<?> getCached(Object ingredientManager) {
        if (ingredientManager != null && lastManager.get() == ingredientManager) {
            List<?> cached = lastResult.get();
            if (cached != null) {
                HITS.increment();
                return cached;
            }
        }
        return null;
    }

    public static void put(Object ingredientManager, List<?> result) {
        if (ingredientManager != null && result != null) {
            lastManager = new WeakReference<>(ingredientManager);
            lastResult = new WeakReference<>(result);
        }
    }

    public static void clearCache() {
        lastManager = new WeakReference<>(null);
        lastResult = new WeakReference<>(null);
    }

    public static long getHits() {
        return HITS.sum();
    }
}
