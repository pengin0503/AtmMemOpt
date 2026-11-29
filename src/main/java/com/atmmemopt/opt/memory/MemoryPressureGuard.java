package com.atmmemopt.opt.memory;

import com.atmmemopt.config.AtmMemOptConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.management.Notification;
import javax.management.NotificationEmitter;
import javax.management.NotificationListener;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryNotificationInfo;
import java.lang.management.MemoryPoolMXBean;
import java.lang.management.MemoryType;
import java.lang.management.MemoryUsage;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;

/**
 * Event-driven JVM low-memory guard (zero polling threads, zero per-tick CPU cost).
 *
 * Registers a {@link NotificationListener} on {@link ManagementFactory#getMemoryMXBean()}
 * and sets a usage threshold on the primary heap / Old-Gen {@link MemoryPoolMXBean}
 * (default 88% of max heap). When GC observes heap usage exceeding the threshold, it
 * invokes the registered purge callback (with a 60-second cooldown) to reclaim AtmMemOpt's
 * bounded caches before ZGC allocation stalls or OutOfMemoryErrors occur.
 */
public final class MemoryPressureGuard {
    private static final Logger LOGGER = LoggerFactory.getLogger("AtmMemOptMemoryGuard");
    private static final long COOLDOWN_NANOS = 60_000_000_000L;

    private static volatile Runnable purgeCallback;
    private static volatile int thresholdPercent = 88;
    private static volatile boolean installed = false;

    private static final AtomicLong LAST_PURGE_NANOS = new AtomicLong(0L);
    private static final LongAdder AUTO_PURGES = new LongAdder();

    private static final NotificationListener LISTENER = (Notification notification, Object handback) -> {
        if (MemoryNotificationInfo.MEMORY_THRESHOLD_EXCEEDED.equals(notification.getType())
                || MemoryNotificationInfo.MEMORY_COLLECTION_THRESHOLD_EXCEEDED.equals(notification.getType())) {
            triggerPurgeIfCooledDown(System.nanoTime());
        }
    };

    private MemoryPressureGuard() {
    }

    public static synchronized void install(Runnable onPressurePurge) {
        purgeCallback = onPressurePurge;
        refreshConfig();
        if (installed) {
            return;
        }
        try {
            if (ManagementFactory.getMemoryMXBean() instanceof NotificationEmitter emitter) {
                emitter.addNotificationListener(LISTENER, null, null);
                installed = true;
                applyThreshold();
            }
        } catch (Throwable t) {
            LOGGER.warn("[AtmMemOpt] Could not install JVM MemoryPressureGuard.", t);
        }
    }

    public static void refreshConfig() {
        int pct = 88;
        boolean ramOn = true;
        if (AtmMemOptConfig.isSpecLoaded()) {
            try {
                ramOn = AtmMemOptConfig.ENABLE_RAM_OPTIMIZATIONS.get();
                pct = AtmMemOptConfig.AUTO_PURGE_HEAP_THRESHOLD_PERCENT.get();
            } catch (IllegalStateException ignored) {
            }
        }
        thresholdPercent = ramOn ? pct : 0;
        if (installed) {
            applyThreshold();
        }
    }

    private static void applyThreshold() {
        int pct = thresholdPercent;
        try {
            for (MemoryPoolMXBean pool : ManagementFactory.getMemoryPoolMXBeans()) {
                if (pool.getType() != MemoryType.HEAP || !pool.isUsageThresholdSupported()) {
                    continue;
                }
                MemoryUsage usage = pool.getUsage();
                if (usage == null || usage.getMax() <= 0L) {
                    continue;
                }
                if (pct <= 0) {
                    pool.setUsageThreshold(0L);
                } else {
                    long thresholdBytes = (long) (usage.getMax() * (pct / 100.0D));
                    pool.setUsageThreshold(Math.max(1L, thresholdBytes));
                }
            }
        } catch (Throwable t) {
            LOGGER.debug("[AtmMemOpt] Failed to configure heap usage threshold.", t);
        }
    }

    /** Exposed for unit tests to verify cooldown & callback execution deterministically. */
    public static boolean triggerPurgeIfCooledDown(long nowNanos) {
        if (thresholdPercent <= 0) {
            return false;
        }
        Runnable cb = purgeCallback;
        if (cb == null) {
            return false;
        }
        long prev = LAST_PURGE_NANOS.get();
        if (prev != 0L && (nowNanos - prev) < COOLDOWN_NANOS) {
            return false;
        }
        if (!LAST_PURGE_NANOS.compareAndSet(prev, nowNanos)) {
            return false;
        }
        try {
            cb.run();
            AUTO_PURGES.increment();
            LOGGER.info("[AtmMemOpt] MemoryPressureGuard triggered auto-purge (threshold={}%).", thresholdPercent);
            return true;
        } catch (Throwable t) {
            LOGGER.warn("[AtmMemOpt] MemoryPressureGuard auto-purge failed.", t);
            return false;
        }
    }

    public static void resetForTest(Runnable callback, int pct) {
        purgeCallback = callback;
        thresholdPercent = pct;
        LAST_PURGE_NANOS.set(0L);
    }

    public static int getThresholdPercent() {
        return thresholdPercent;
    }

    public static long getAutoPurges() {
        return AUTO_PURGES.sum();
    }

    public static boolean isInstalled() {
        return installed;
    }
}
