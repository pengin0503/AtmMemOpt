package com.atmmemopt.opt.tick;

import java.util.concurrent.atomic.LongAdder;

/**
 * Module 30: Tracks HopperBlockEntity#getContainerAt entity-container scans avoided when
 * the target BlockPos is occupied by a full solid collision block.
 */
public final class HopperOptHelper {
    private static final LongAdder ENTITY_SCANS_SKIPPED = new LongAdder();

    private HopperOptHelper() {
    }

    public static void recordEntityScanSkipped() {
        ENTITY_SCANS_SKIPPED.increment();
    }

    public static long getEntityScansSkipped() {
        return ENTITY_SCANS_SKIPPED.sum();
    }
}
