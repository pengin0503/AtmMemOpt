package com.atmmemopt.opt.startup;

import com.atmmemopt.config.AtmMemOptConfig;

import java.util.concurrent.atomic.LongAdder;

/**
 * Module 43 (World Load / RAM, Aether): Tracks skipped redundant full-recipe JSON parses
 * in {@code com.aetherteam.aether.data.ReloadListeners$RecipeReloadListener}.
 *
 * Bytecode inspection of {@code aether-1.21.1-1.5.10-neoforge.jar} confirms that Aether's
 * {@code RecipeReloadListener} extends {@code SimpleJsonResourceReloadListener} on the
 * {@code "recipe"} directory (parsing all 50,000+ modpack recipe JSONs for ~6.2s and
 * hundreds of MB of heap churn), yet its {@code apply()} method ignores the parsed map
 * completely and only calls {@code FreezingBlock.cachedBlocks.clear()} and
 * {@code FreezingBlock.cachedResults.clear()}.
 */
public final class AetherOptHelper {
    public static final String AETHER_RECIPE_LISTENER_CLASS =
            "com.aetherteam.aether.data.ReloadListeners$RecipeReloadListener";

    private static volatile boolean enabled = true;
    private static final LongAdder PREPARES_SKIPPED = new LongAdder();

    private AetherOptHelper() {
    }

    public static void refreshConfig() {
        if (AtmMemOptConfig.isSpecLoaded()) {
            try {
                enabled = AtmMemOptConfig.ENABLE_AETHER_RECIPE_RELOAD_SKIP.get();
                return;
            } catch (IllegalStateException ignored) {
            }
        }
        enabled = AtmMemOptConfig.getEarlyBoolean("enableAetherRecipeReloadSkip", true);
    }

    public static boolean shouldSkipPrepare(Object listener) {
        if (!enabled || listener == null) {
            return false;
        }
        if (AETHER_RECIPE_LISTENER_CLASS.equals(listener.getClass().getName())) {
            PREPARES_SKIPPED.increment();
            return true;
        }
        return false;
    }

    public static boolean isEnabled() {
        return enabled;
    }

    public static long getPreparesSkipped() {
        return PREPARES_SKIPPED.sum();
    }
}
