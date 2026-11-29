package com.atmmemopt.opt.concurrent;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Shared, lazy, self-expiring daemon worker pool for AtmMemOpt parallel startup/reload tasks.
 *
 * Avoids repeated OS thread creation/teardown across JSON reload, recipe decode, and JEI
 * phases while automatically terminating idle worker threads after 10 seconds so zero
 * background threads or native thread stacks remain allocated during gameplay.
 */
public final class AtmMemOptWorkers {
    private static final AtomicInteger THREAD_SEQ = new AtomicInteger(1);
    private static volatile ThreadPoolExecutor sharedPool;

    private AtmMemOptWorkers() {
    }

    public static int workerCount() {
        int cores = Runtime.getRuntime().availableProcessors();
        return Math.max(2, Math.min(8, cores - 1));
    }

    public static ExecutorService getPool() {
        ThreadPoolExecutor pool = sharedPool;
        if (pool != null && !pool.isShutdown()) {
            return pool;
        }
        synchronized (AtmMemOptWorkers.class) {
            pool = sharedPool;
            if (pool == null || pool.isShutdown()) {
                int workers = workerCount();
                pool = new ThreadPoolExecutor(
                        workers,
                        workers,
                        10L,
                        TimeUnit.SECONDS,
                        new LinkedBlockingQueue<>(),
                        r -> {
                            Thread t = new Thread(r, "AtmMemOpt-Worker-" + THREAD_SEQ.getAndIncrement());
                            t.setDaemon(true);
                            return t;
                        }
                );
                pool.allowCoreThreadTimeOut(true);
                sharedPool = pool;
            }
            return pool;
        }
    }
}
