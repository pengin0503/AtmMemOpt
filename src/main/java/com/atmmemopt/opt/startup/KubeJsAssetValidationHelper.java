package com.atmmemopt.opt.startup;

import java.util.concurrent.atomic.LongAdder;

/**
 * Module 36 (Startup / Disk I/O, KubeJS): Tracks skipped KubeFileResourcePack#scanForInvalidFiles
 * calls (2,094+ synchronous NTFS stat/isHidden checks taking ~5.2s on every ATM10 launch).
 */
public final class KubeJsAssetValidationHelper {
    private static final LongAdder SCANS_SKIPPED = new LongAdder();

    private KubeJsAssetValidationHelper() {
    }

    public static void recordScanSkipped() {
        SCANS_SKIPPED.increment();
    }

    public static long getScansSkipped() {
        return SCANS_SKIPPED.sum();
    }
}
