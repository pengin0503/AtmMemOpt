package com.atmmemopt.opt.startup;

import com.atmmemopt.config.AtmMemOptConfig;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Predicate;

/**
 * Module 32: bounded parallel execution of vanilla recipe-listener decode tasks.
 *
 * The caller supplies one {@link Callable} per recipe (the exact vanilla
 * {@code Recipe.CONDITIONAL_CODEC.parse(...).getOrThrow(...)} call) and consumes the returned
 * outcomes in the original input order. No Minecraft types are stored here, and no result
 * is ever re-ordered: the vanilla assembly loop remains on the calling thread.
 *
 * Safety net:
 * - any exception from a worker is caught per recipe and retried sequentially on the caller;
 * - the serializer type is learned into a per-JVM in-memory blocklist (in addition to the
 *   configured {@code parallelRecipeDecodeBlocklist}) only when that retry succeeds: a retry
 *   that fails too is a deterministic decode error, not evidence of thread-unsafety;
 * - fatal JVM errors (OOM / ThreadDeath / LinkageError) are never retried or learned;
 * - small recipe sets skip the pool entirely and use the exact vanilla path;
 * - when the caller supplies an emptiness predicate, a worker's empty result (e.g. an
 *   Optional.empty() from misjudged conditions) is re-run once on the calling thread: thread-
 *   sensitive state can silently turn a real recipe into a condition skip without throwing,
 *   which the exception-driven fallback retry cannot detect.
 */
public final class RecipeParallelDecodeHelper {
    /** One recipe decode unit; {@code serializerType} may be null when the JSON has no type. */
    public static final class Input<T> {
        public final String recipeId;
        public final String serializerType;
        public final Callable<T> decoder;

        public Input(String recipeId, String serializerType, Callable<T> decoder) {
            this.recipeId = recipeId;
            this.serializerType = serializerType;
            this.decoder = decoder;
        }
    }

    /** Decode outcome for one recipe, always aligned with its input. */
    public static final class Attempt<T> {
        public final T value;
        public final Throwable error;
        /** True when the first decode attempt ran on a worker (used for status diagnostics). */
        public final boolean parallelAttempted;
        /** True when a worker failure was retried on the calling thread. */
        public final boolean fallbackRetry;
        /** True when a worker's empty result was replaced by a sequential non-empty result. */
        public final boolean recoveredFromEmpty;

        private Attempt(T value, Throwable error, boolean parallelAttempted, boolean fallbackRetry,
                boolean recoveredFromEmpty) {
            this.value = value;
            this.error = error;
            this.parallelAttempted = parallelAttempted;
            this.fallbackRetry = fallbackRetry;
            this.recoveredFromEmpty = recoveredFromEmpty;
        }

        /** Module 35: a value served from the memo cache needs no decoder invocation. */
        public static <T> Attempt<T> cached(T value) {
            return new Attempt<>(value, null, false, false, false);
        }
    }

    /**
     * Recipes per worker task. ATM10 decodes ~87k-99k recipes; chunking at 256 cuts
     * FutureTask / LinkedBlockingQueue submissions by ~250x while keeping per-recipe
     * error isolation and live learned-blocklist short-circuiting inside in-flight chunks.
     */
    static final int CHUNK_SIZE = 256;

    /** Internal per-recipe outcome produced inside a worker chunk. */
    private static final class WorkerSlot<T> {
        private static final WorkerSlot<?> DEFERRED = new WorkerSlot<>(null, null, true);

        final T value;
        final Throwable error;
        final boolean deferred;

        private WorkerSlot(T value, Throwable error, boolean deferred) {
            this.value = value;
            this.error = error;
            this.deferred = deferred;
        }

        static <T> WorkerSlot<T> ok(T value) {
            return new WorkerSlot<>(value, null, false);
        }

        static <T> WorkerSlot<T> fail(Throwable error) {
            return new WorkerSlot<>(null, error, false);
        }

        @SuppressWarnings("unchecked")
        static <T> WorkerSlot<T> deferred() {
            return (WorkerSlot<T>) DEFERRED;
        }
    }

    private static final java.util.concurrent.atomic.AtomicInteger WORKER_SEQ =
            new java.util.concurrent.atomic.AtomicInteger();
    private static final AtomicLong LAST_RECIPE_COUNT = new AtomicLong();
    private static final AtomicLong LAST_FALLBACK_RETRIES = new AtomicLong();
    private static final AtomicLong TOTAL_FALLBACK_RETRIES = new AtomicLong();
    private static final AtomicLong LAST_WORKER_EMPTIES = new AtomicLong();
    private static final AtomicLong LAST_RECOVERED = new AtomicLong();
    private static final AtomicLong LAST_CONFIRMED_SKIPS = new AtomicLong();
    private static volatile String lastFingerprint = "0";
    private static volatile String lastParallel = "skipped";
    private static final Set<String> LEARNED_BLOCKLIST = ConcurrentHashMap.newKeySet();
    private static volatile Set<String> configuredBlocklist = Collections.emptySet();
    private static volatile int configuredThreshold = RecipeParallelDecodePolicy.DEFAULT_MIN_RECIPES;
    private static volatile boolean configuredEnabled = true;

    private RecipeParallelDecodeHelper() {
    }

    /** Called from mod config load/reload (both physical sides). */
    public static void refreshConfig() {
        String raw;
        int threshold;
        boolean enabled;
        try {
            raw = AtmMemOptConfig.PARALLEL_RECIPE_DECODE_BLOCKLIST.get();
            threshold = AtmMemOptConfig.PARALLEL_RECIPE_DECODE_MIN_RECIPES.get();
            enabled = AtmMemOptConfig.ENABLE_PARALLEL_RECIPE_DECODE.get();
        } catch (IllegalStateException notLoaded) {
            raw = AtmMemOptConfig.getEarlyString("parallelRecipeDecodeBlocklist", "");
            threshold = RecipeParallelDecodePolicy.DEFAULT_MIN_RECIPES;
            enabled = AtmMemOptConfig.getEarlyBoolean("enableParallelRecipeDecode", true);
        }
        configuredBlocklist = RecipeParallelDecodePolicy.parseBlocklist(raw);
        configuredThreshold = threshold;
        configuredEnabled = enabled;
    }

    /**
     * M32's own toggle. With M35 enabled the shared mixin is applied even when M32 is off, so
     * the parallel path must be gated here as well (misses then decode sequentially).
     */
    public static boolean isParallelEnabled() {
        return configuredEnabled;
    }

    /** True when a recipe set is large enough to justify the parallel path. */
    public static boolean shouldUseParallel(int recipeCount) {
        return RecipeParallelDecodePolicy.shouldParallelize(recipeCount, configuredThreshold);
    }

    /** True when this serializer type must be decoded on the calling thread. */
    public static boolean isBlocklisted(String serializerType) {
        return RecipeParallelDecodePolicy.isBlocklisted(serializerType, configuredBlocklist, LEARNED_BLOCKLIST);
    }

    /** Decodes all inputs with no emptiness re-verification (historical behavior). */
    public static <T> List<Attempt<T>> decodeAll(List<Input<T>> inputs, boolean parallel) {
        return decodeAll(inputs, parallel, null);
    }

    /**
     * Decodes all inputs, preserving input order. Workers are daemon threads named
     * {@code AtmMemOpt-RecipeDecode-N}, bounded by min(availableProcessors, 8); the
     * common ForkJoinPool is never used. The pool is created only when the parallel path
     * is actually taken and is shut down in a finally block.
     *
     * @param isEmptyResult nullable predicate recognizing a "no recipe" value; when non-null,
     *        every empty result produced on a worker with no error is re-run once on the calling
     *        thread before this method returns (silent condition misjudgments never throw, so the
     *        exception-driven fallback retry cannot see them)
     */
    public static <T> List<Attempt<T>> decodeAll(List<Input<T>> inputs, boolean parallel,
            Predicate<T> isEmptyResult) {
        LAST_WORKER_EMPTIES.set(0);
        LAST_RECOVERED.set(0);
        LAST_CONFIRMED_SKIPS.set(0);
        List<Attempt<T>> attempts = new ArrayList<>(inputs.size());
        if (inputs.isEmpty()) {
            return attempts;
        }
        if (!parallel) {
            for (Input<T> input : inputs) {
                attempts.add(runSequentially(input, false));
            }
            return attempts;
        }

        int n = inputs.size();
        int step = CHUNK_SIZE;
        int chunkCount = (n + step - 1) / step;
        int threads = RecipeParallelDecodePolicy.workerCount(Runtime.getRuntime().availableProcessors());
        ThreadPoolExecutor pool = new ThreadPoolExecutor(
                threads, threads, 1L, TimeUnit.SECONDS, new LinkedBlockingQueue<>(),
                r -> {
                    Thread t = new Thread(r, "AtmMemOpt-RecipeDecode-" + WORKER_SEQ.incrementAndGet());
                    t.setDaemon(true);
                    return t;
                });
        List<Future<WorkerSlot<T>[]>> chunkFutures = new ArrayList<>(Collections.nCopies(chunkCount, null));
        boolean interrupted = false;
        try {
            for (int c = 0; c < chunkCount; c++) {
                int startIdx = c * step;
                int endIdx = Math.min(n, startIdx + step);
                boolean anyEligible = false;
                for (int i = startIdx; i < endIdx; i++) {
                    if (!isBlocklisted(inputs.get(i).serializerType)) {
                        anyEligible = true;
                        break;
                    }
                }
                // Pre-blocklisted chunks never touch a worker.
                if (!anyEligible) {
                    continue;
                }
                final int chunkStart = startIdx;
                final int chunkEnd = endIdx;
                try {
                    chunkFutures.set(c, pool.submit(() -> {
                        @SuppressWarnings("unchecked")
                        WorkerSlot<T>[] slots = new WorkerSlot[chunkEnd - chunkStart];
                        for (int k = 0; k < slots.length; k++) {
                            if (Thread.currentThread().isInterrupted()) {
                                slots[k] = WorkerSlot.fail(new InterruptedException("Parallel decode worker interrupted"));
                                continue;
                            }
                            Input<T> input = inputs.get(chunkStart + k);
                            // Re-check live learned blocklist inside in-flight chunks so newly learned
                            // non-thread-safe serializers stop running on workers immediately.
                            if (isBlocklisted(input.serializerType)) {
                                slots[k] = WorkerSlot.deferred();
                                continue;
                            }
                            try {
                                slots[k] = WorkerSlot.ok(input.decoder.call());
                            } catch (Throwable t) {
                                slots[k] = WorkerSlot.fail(t);
                            }
                        }
                        return slots;
                    }));
                } catch (RuntimeException rejected) {
                    // Pool rejected a chunk (e.g. shutdown race): remaining chunks run on caller.
                    break;
                }
            }

            for (int c = 0; c < chunkCount; c++) {
                int startIdx = c * step;
                int endIdx = Math.min(n, startIdx + step);
                if (interrupted || Thread.currentThread().isInterrupted()) {
                    interrupted = true;
                    for (int i = startIdx; i < endIdx; i++) {
                        attempts.add(new Attempt<>(null,
                                new InterruptedException("Parallel decode interrupted"), false, false, false));
                    }
                    continue;
                }
                Future<WorkerSlot<T>[]> future = chunkFutures.get(c);
                if (future == null) {
                    for (int i = startIdx; i < endIdx; i++) {
                        if (interrupted || Thread.currentThread().isInterrupted()) {
                            interrupted = true;
                            attempts.add(new Attempt<>(null,
                                    new InterruptedException("Parallel decode interrupted"), false, false, false));
                        } else {
                            attempts.add(runSequentially(inputs.get(i), false));
                        }
                    }
                    continue;
                }
                WorkerSlot<T>[] slots = null;
                Throwable chunkError = null;
                try {
                    slots = future.get();
                } catch (InterruptedException ie) {
                    interrupted = true;
                    Thread.currentThread().interrupt();
                    future.cancel(true);
                    chunkError = ie;
                } catch (ExecutionException ee) {
                    chunkError = ee.getCause() != null ? ee.getCause() : ee;
                } catch (RuntimeException cancelled) {
                    chunkError = cancelled;
                }
                if (chunkError != null || slots == null) {
                    Throwable err = chunkError != null ? chunkError : new IllegalStateException("Null worker chunk");
                    for (int i = startIdx; i < endIdx; i++) {
                        attempts.add(new Attempt<>(null, err, true, false, false));
                    }
                    continue;
                }
                for (int k = 0; k < slots.length; k++) {
                    int i = startIdx + k;
                    if (interrupted || Thread.currentThread().isInterrupted()) {
                        interrupted = true;
                        attempts.add(new Attempt<>(null,
                                new InterruptedException("Parallel decode interrupted"), false, false, false));
                        continue;
                    }
                    WorkerSlot<T> slot = slots[k];
                    if (slot == null || slot.deferred) {
                        attempts.add(runSequentially(inputs.get(i), false));
                        continue;
                    }
                    Throwable error = slot.error;
                    if (error == null) {
                        attempts.add(new Attempt<>(slot.value, null, true, false, false));
                    } else if (isFatal(error) || error instanceof InterruptedException) {
                        // Fatal JVM errors and caller interruption are not serializer failures.
                        attempts.add(new Attempt<>(null, error, true, false, false));
                    } else {
                        // Worker failure: retry on this thread FIRST. Only a retry that succeeds
                        // proves a parallel-only (thread-safety) failure worth learning.
                        Attempt<T> retry = runSequentially(inputs.get(i), true);
                        if (retry.error == null) {
                            String learned = learnBlocklistedType(inputs.get(i).serializerType);
                            if (learned != null) {
                                com.atmmemopt.AtmMemOpt.LOGGER.warn(
                                        "[AtmMemOpt] Recipe serializer '{}' failed during parallel decoding; "
                                                + "added it to the learned blocklist and will decode this type "
                                                + "sequentially from now on.", learned);
                            }
                        }
                        attempts.add(retry);
                    }
                }
            }
        } finally {
            // Drain any still-running chunks before shutdown so no recipe decoder survives apply.
            for (Future<WorkerSlot<T>[]> future : chunkFutures) {
                if (future != null && !future.isDone()) {
                    future.cancel(true);
                }
            }
            pool.shutdown();
            try {
                if (!pool.awaitTermination(5L, TimeUnit.SECONDS)) {
                    pool.shutdownNow();
                }
            } catch (InterruptedException ie) {
                interrupted = true;
                pool.shutdownNow();
            }
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
        if (isEmptyResult != null) {
            reverifyEmptyWorkerResults(inputs, attempts, isEmptyResult);
        }
        return attempts;
    }

    /**
     * Second correctness net: a worker can return an empty result instead of throwing when
     * lazily-initialized, thread-sensitive state is misjudged during decode. Re-run exactly
     * those attempts on the calling thread; errors, sequential attempts, blocklisted entries
     * and memo hits never reach this method.
     */
    private static <T> void reverifyEmptyWorkerResults(
            List<Input<T>> inputs, List<Attempt<T>> attempts, Predicate<T> isEmptyResult) {
        int workerEmpties = 0;
        int recovered = 0;
        int confirmedSkips = 0;
        for (int i = 0; i < attempts.size(); i++) {
            Attempt<T> attempt = attempts.get(i);
            if (!attempt.parallelAttempted || attempt.error != null || attempt.value == null
                    || !isEmptyResult.test(attempt.value)) {
                continue;
            }
            workerEmpties++;
            // One sequential decode, on this thread, for exactly this input.
            Attempt<T> sequential = runSequentially(inputs.get(i), false);
            if (sequential.error != null) {
                // Let the mixin's vanilla-identical error handling log the parsing error.
                attempts.set(i, new Attempt<>(null, sequential.error, true, false, false));
            } else if (sequential.value == null || isEmptyResult.test(sequential.value)) {
                // Genuine condition skip: keep the original empty result, no recovery.
                // A null sequential decode is discarded the same way (never stored).
                confirmedSkips++;
            } else {
                recovered++;
                attempts.set(i, new Attempt<>(sequential.value, null, true, false, true));
            }
        }
        LAST_WORKER_EMPTIES.set(workerEmpties);
        LAST_RECOVERED.set(recovered);
        LAST_CONFIRMED_SKIPS.set(confirmedSkips);
    }

    private static <T> Attempt<T> runSequentially(Input<T> input, boolean fallbackRetry) {
        try {
            return new Attempt<>(input.decoder.call(), null, false, fallbackRetry, false);
        } catch (Throwable t) {
            return new Attempt<>(null, t, false, fallbackRetry, false);
        }
    }

    private static boolean isFatal(Throwable t) {
        // ThreadDeath is deprecated for removal; match it by name without a compile-time reference.
        return t instanceof VirtualMachineError || t instanceof LinkageError
                || "java.lang.ThreadDeath".equals(t.getClass().getName());
    }

    /** @return the type newly added to the learned blocklist, or null if nothing new was learned. */
    private static String learnBlocklistedType(String serializerType) {
        if (serializerType != null && !serializerType.isEmpty() && LEARNED_BLOCKLIST.add(serializerType)) {
            return serializerType;
        }
        return null;
    }

    /** Records one completed apply for the order-sensitive self-check. */
    public static void recordApply(List<String> loadedRecipeIds, boolean parallelUsed, int fallbackRetries) {
        LAST_RECIPE_COUNT.set(loadedRecipeIds.size());
        lastFingerprint = RecipeParallelDecodePolicy.fingerprintHex(loadedRecipeIds);
        lastParallel = parallelUsed ? "used" : "skipped";
        LAST_FALLBACK_RETRIES.set(fallbackRetries);
        TOTAL_FALLBACK_RETRIES.addAndGet(fallbackRetries);
        com.atmmemopt.AtmMemOpt.LOGGER.debug("[AtmMemOpt] M32 self-check: {}", status());
    }

    /** Last-apply diagnostics, also shown in /atmmemopt status. */
    public static String status() {
        return String.format(
                "M32 recipes=%d fp=%s parallel=%s fallbackRetries=%d blocklistedTypes=%d recovered=%d",
                LAST_RECIPE_COUNT.get(), lastFingerprint, lastParallel,
                LAST_FALLBACK_RETRIES.get(), LEARNED_BLOCKLIST.size(), LAST_RECOVERED.get()
        );
    }

    public static int getLearnedBlocklistSize() {
        return LEARNED_BLOCKLIST.size();
    }

    public static long getTotalFallbackRetries() {
        return TOTAL_FALLBACK_RETRIES.get();
    }

    /** Worker-produced empty results seen in the last decodeAll call. */
    public static long getLastWorkerEmpties() {
        return LAST_WORKER_EMPTIES.get();
    }

    /** Empty worker results re-decoded successfully on the calling thread in the last decodeAll call. */
    public static long getLastRecovered() {
        return LAST_RECOVERED.get();
    }

    /** Empty worker results confirmed empty by the sequential re-verification. */
    public static long getLastConfirmedSkips() {
        return LAST_CONFIRMED_SKIPS.get();
    }

    /** Resets the displayed per-apply counters only; the learned blocklist is safety state and persists. */
    public static void resetDiag() {
        LAST_RECIPE_COUNT.set(0);
        LAST_FALLBACK_RETRIES.set(0);
        LAST_WORKER_EMPTIES.set(0);
        LAST_RECOVERED.set(0);
        LAST_CONFIRMED_SKIPS.set(0);
        lastFingerprint = "0";
        lastParallel = "skipped";
    }
}
