package com.atmmemopt.opt.startup;

import com.atmmemopt.config.AtmMemOptConfig;
import com.atmmemopt.opt.concurrent.AtmMemOptWorkers;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.LongAdder;

/**
 * Module 48: bounded, read-only parallel file preparse for {@code TagLoader.load}.
 *
 * <p>This class contains only the scheduling/diagnostic plumbing. It never references
 * {@code TagManager.results}, registry tags, {@code ConditionContext}, the profiler or any
 * static Minecraft cache: each input is the exact vanilla per-file body
 * ({@code resource.openAsReader() -> JsonParser.parseReader -> TagFile.CODEC.parse(...).getOrThrow()})
 * and each outcome is aligned with its input index. The caller (the TagLoader mixin) replays
 * outcomes in pack/file order into the unmodified vanilla loop and re-runs the exact stock
 * body for any item that failed or cannot be identity-matched.
 *
 * <p>All work happens on the loading thread's prepare step, inside {@code TagLoader.load};
 * nothing is moved past the {@code PreparationBarrier}, into {@code apply},
 * {@code updateRegistryTags()}, or across the {@code CREATE_NEW -> FAIL} flip.
 */
public final class TagLoaderPreparseHelper {
    private static final Logger LOGGER = LoggerFactory.getLogger("AtmMemOptTagLoaderPreparse");

    /** Files per worker task, matching M37/M46/M47 chunking. */
    static final int CHUNK_SIZE = 256;

    /** Below this many tag resource files the load runs exactly sequentially. */
    static final int MIN_ENTRIES = 64;

    private static final LongAdder WORKER_TASKS = new LongAdder();
    private static final LongAdder PREPARSED_FILES = new LongAdder();
    private static final LongAdder REPLAYED_FILES = new LongAdder();
    private static final LongAdder REDONE_FILES = new LongAdder();
    private static final LongAdder FAILED_FILES = new LongAdder();
    private static final LongAdder CONDITION_FALLBACKS = new LongAdder();
    private static final LongAdder SESSIONS = new LongAdder();
    private static final LongAdder ABORTED_SESSIONS = new LongAdder();
    private static final LongAdder LISTING_MISMATCHES = new LongAdder();

    private static volatile boolean enabled;
    private static volatile boolean diagnostics;

    private TagLoaderPreparseHelper() {
    }

    /** One resource-level parse task. The parser is the exact vanilla load body. */
    public static final class Input<T> {
        /** Diagnostic id (file location / pack id); never used for replay decisions. */
        public final String id;
        public final Callable<T> parser;

        public Input(String id, Callable<T> parser) {
            this.id = id;
            this.parser = parser;
        }
    }

    /** Outcome for one input, always aligned with its input index. */
    public static final class Outcome<T> {
        public final T value;
        public final Throwable error;
        /** True when the first attempt ran on a worker (diagnostics only). */
        public final boolean parallelAttempted;

        private Outcome(T value, Throwable error, boolean parallelAttempted) {
            this.value = value;
            this.error = error;
            this.parallelAttempted = parallelAttempted;
        }

        public static <T> Outcome<T> ok(T value, boolean parallelAttempted) {
            return new Outcome<>(value, null, parallelAttempted);
        }

        public static <T> Outcome<T> fail(Throwable error, boolean parallelAttempted) {
            return new Outcome<>(null, error, parallelAttempted);
        }
    }

    /** Ordered outcomes plus a sticky interruption marker. */
    public static final class Batch<T> {
        public final List<Outcome<T>> outcomes;
        public final boolean interrupted;

        private Batch(List<Outcome<T>> outcomes, boolean interrupted) {
            this.outcomes = outcomes;
            this.interrupted = interrupted;
        }
    }

    /** Reads the config once; called from mod construction and config load/reload. */
    public static void refreshConfig() {
        if (AtmMemOptConfig.isSpecLoaded()) {
            try {
                enabled = AtmMemOptConfig.ENABLE_TAG_LOADER_LOAD_PREPARSE.get();
                diagnostics = AtmMemOptConfig.ENABLE_TAG_LOADER_LOAD_PREPARSE_DIAGNOSTICS.get();
                return;
            } catch (IllegalStateException ignored) {
                // fall through to the early file read
            }
        }
        enabled = AtmMemOptConfig.getEarlyBoolean("enableTagLoaderLoadPreparse", true);
        diagnostics = AtmMemOptConfig.getEarlyBoolean("enableTagLoaderLoadPreparseDiagnostics", false);
    }

    public static boolean isEnabled() {
        return enabled;
    }

    public static boolean isDiagnosticsEnabled() {
        return diagnostics;
    }

    /**
     * Parses all inputs in exact input order. Per-input throwables are captured, never
     * rethrown, so the caller can re-run the exact stock body for the containing item.
     *
     * <p>Interruption is fail-closed: an already-interrupted caller or an interrupt during
     * {@code Future.get()} aborts the whole batch, cancels every not-yet-started chunk
     * (without interrupting a running read-only chunk) and clears the caller's flag so the
     * subsequent vanilla {@code TagLoader.load} can finish. The caller restores the flag
     * after vanilla completes.
     */
    public static <T> Batch<T> parseAll(List<Input<T>> inputs, boolean parallel) {
        if (inputs == null || inputs.isEmpty()) {
            return new Batch<>(new ArrayList<>(), false);
        }
        List<Outcome<T>> outcomes = new ArrayList<>(inputs.size());
        if (!parallel) {
            for (Input<T> input : inputs) {
                outcomes.add(runSequentially(input));
            }
            return new Batch<>(outcomes, false);
        }

        int n = inputs.size();
        int step = CHUNK_SIZE;
        int chunkCount = (n + step - 1) / step;
        ExecutorService pool = AtmMemOptWorkers.getPool();
        List<Future<Outcome<T>[]>> futures = new ArrayList<>(Collections.nCopies(chunkCount, null));
        boolean interrupted = false;
        for (int c = 0; c < chunkCount; c++) {
            int start = c * step;
            int end = Math.min(n, start + step);
            try {
                WORKER_TASKS.increment();
                futures.set(c, pool.submit(() -> {
                    @SuppressWarnings("unchecked")
                    Outcome<T>[] slots = new Outcome[end - start];
                    for (int k = 0; k < slots.length; k++) {
                        if (Thread.currentThread().isInterrupted()) {
                            // Clear the pool thread's interrupt so the shared pool stays usable,
                            // then fail the rest of this chunk so the whole session is discarded.
                            Thread.interrupted();
                            for (int j = k; j < slots.length; j++) {
                                slots[j] = Outcome.fail(
                                        new InterruptedException("TagLoader preparse worker interrupted"), true);
                            }
                            break;
                        }
                        Input<T> input = inputs.get(start + k);
                        try {
                            slots[k] = Outcome.ok(input.parser.call(), true);
                        } catch (Throwable t) {
                            slots[k] = Outcome.fail(t, true);
                        }
                    }
                    return slots;
                }));
            } catch (RuntimeException rejected) {
                // Pool rejected the chunk (shutdown race): run it on the caller, exactly stock.
                futures.set(c, null);
            }
        }

        for (int c = 0; c < chunkCount; c++) {
            int start = c * step;
            int end = Math.min(n, start + step);
            Future<Outcome<T>[]> future = futures.get(c);
            if (future == null) {
                for (int i = start; i < end; i++) {
                    outcomes.add(runSequentially(inputs.get(i)));
                }
                continue;
            }
            try {
                Outcome<T>[] slots = future.get();
                if (slots == null || slots.length != end - start) {
                    // Unexpected worker output: fail the chunk so the caller re-runs it stock.
                    for (int i = start; i < end; i++) {
                        outcomes.add(Outcome.fail(
                                new IllegalStateException("Null or mis-sized TagLoader preparse outcome"), true));
                    }
                    continue;
                }
                for (Outcome<T> slot : slots) {
                    outcomes.add(slot != null ? slot
                            : Outcome.fail(new IllegalStateException("Null TagLoader preparse outcome"), true));
                }
            } catch (InterruptedException ie) {
                interrupted = true;
                // Cancel queued chunks; never interrupt a running read-only chunk because the
                // caller must be able to run its exact sequential fallback cleanly.
                for (Future<Outcome<T>[]> pending : futures) {
                    if (pending != null && !pending.isDone()) {
                        pending.cancel(false);
                    }
                }
                // Fill every remaining input so outcomes.size() == inputs.size() holds.
                for (int i = start; i < n; i++) {
                    outcomes.add(Outcome.fail(ie, true));
                }
                // Leave the flag clear until the caller's vanilla load has finished; the mixin
                // restores it at RETURN.
                Thread.interrupted();
                break;
            } catch (ExecutionException ee) {
                Throwable cause = ee.getCause() != null ? ee.getCause() : ee;
                for (int i = start; i < end; i++) {
                    outcomes.add(Outcome.fail(cause, true));
                }
            } catch (RuntimeException cancelled) {
                for (int i = start; i < end; i++) {
                    outcomes.add(Outcome.fail(cancelled, true));
                }
            }
        }
        return new Batch<>(outcomes, interrupted);
    }

    private static <T> Outcome<T> runSequentially(Input<T> input) {
        try {
            return Outcome.ok(input.parser.call(), false);
        } catch (Throwable t) {
            return Outcome.fail(t, false);
        }
    }

    public static void recordSessionStarted() {
        SESSIONS.increment();
    }

    public static void recordSessionAborted() {
        ABORTED_SESSIONS.increment();
    }

    public static void recordPreparsedFiles(int count) {
        if (count > 0) {
            PREPARSED_FILES.add(count);
        }
    }

    public static void recordReplayedFiles(int count) {
        if (count > 0) {
            REPLAYED_FILES.add(count);
        }
    }

    public static void recordRedoneFiles(int count) {
        if (count > 0) {
            REDONE_FILES.add(count);
        }
    }

    public static void recordFailedFiles(int count) {
        if (count > 0) {
            FAILED_FILES.add(count);
        }
    }

    public static void recordConditionFallbacks(int count) {
        if (count > 0) {
            CONDITION_FALLBACKS.add(count);
        }
    }

    public static void recordListingMismatch() {
        LISTING_MISMATCHES.increment();
    }

    /** TRACE-level helper; callers only use it for rare setup failures. */
    public static void debug(String message, Throwable error) {
        LOGGER.debug(message, error);
    }

    public static long getWorkerTasks() {
        return WORKER_TASKS.sum();
    }

    public static long getPreparsedFiles() {
        return PREPARSED_FILES.sum();
    }

    public static long getReplayedFiles() {
        return REPLAYED_FILES.sum();
    }

    public static long getRedoneFiles() {
        return REDONE_FILES.sum();
    }

    public static long getFailedFiles() {
        return FAILED_FILES.sum();
    }

    public static long getConditionFallbacks() {
        return CONDITION_FALLBACKS.sum();
    }

    public static long getSessions() {
        return SESSIONS.sum();
    }

    public static long getAbortedSessions() {
        return ABORTED_SESSIONS.sum();
    }

    public static long getListingMismatches() {
        return LISTING_MISMATCHES.sum();
    }

    /** Status reset used by tests and by the diagnostics command. */
    public static void resetDiag() {
        WORKER_TASKS.reset();
        PREPARSED_FILES.reset();
        REPLAYED_FILES.reset();
        REDONE_FILES.reset();
        FAILED_FILES.reset();
        CONDITION_FALLBACKS.reset();
        SESSIONS.reset();
        ABORTED_SESSIONS.reset();
        LISTING_MISMATCHES.reset();
    }
}
