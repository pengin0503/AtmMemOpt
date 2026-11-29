package com.atmmemopt.opt.startup;

import java.util.concurrent.atomic.LongAdder;

/**
 * Module 29: Tracks suppressed KubeJS "Skipping recipe ..." info log lines during datapack load,
 * separately for the RecipesKubeEvent#infoSkip mixin path and the KubeJS Server logger filter path.
 */
public final class KubeJsSkipLogHelper {
    /** RecipesKubeEvent#infoSkip path (existing M29 mixin). */
    private static final LongAdder SUPPRESSED_COUNT = new LongAdder();
    /** Plain KubeJS Server logger path (Log4j2 filter extension). */
    private static final LongAdder SUPPRESSED_CONDITIONS_COUNT = new LongAdder();

    private KubeJsSkipLogHelper() {
    }

    public static void recordSuppressed() {
        SUPPRESSED_COUNT.increment();
    }

    public static long getSuppressedCount() {
        return SUPPRESSED_COUNT.sum();
    }

    public static void recordSuppressedConditions() {
        SUPPRESSED_CONDITIONS_COUNT.increment();
    }

    public static long getSuppressedConditionsCount() {
        return SUPPRESSED_CONDITIONS_COUNT.sum();
    }
}
