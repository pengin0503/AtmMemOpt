package com.atmmemopt.opt.startup;

import java.util.concurrent.atomic.LongAdder;

/**
 * Module 29: Tracks suppressed KubeJS "Skipping recipe ..." info log lines during datapack load.
 */
public final class KubeJsSkipLogHelper {
    private static final LongAdder SUPPRESSED_COUNT = new LongAdder();

    private KubeJsSkipLogHelper() {
    }

    public static void recordSuppressed() {
        SUPPRESSED_COUNT.increment();
    }

    public static long getSuppressedCount() {
        return SUPPRESSED_COUNT.sum();
    }
}
