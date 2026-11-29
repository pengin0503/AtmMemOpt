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
 * - small recipe sets skip the pool entirely and use the exact vanilla path.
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

        private Attempt(T value, Throwable error, boolean parallelAttempted, boolean fallbackRetry) {
            this.value = value;
            this.error = error;
            this.parallelAttempted = parallelAttempted;
            this.fallbackRetry = fallbackRetry;
        }

        /** Module 35: a value served from the memo cache needs no decoder invocation. */
        public static <T> Attempt<T> cached(T value) {
            return new Attempt<>(value, null, false, false);
        }
    }

    private static final java.util.concurrent.atomic.AtomicInteger WORKER_SEQ =
            new java.util.concurrent.atomic.AtomicInteger();
    private static final AtomicLong LAST_RECIPE_COUNT = new AtomicLong();
    private static final AtomicLong LAST_FALLBACK_RETRIES = new AtomicLong();
    private static final AtomicLong TOTAL_FALLBACK_RETRIES = new AtomicLong();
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

    /**
     * Decodes all inputs, preserving input order. Workers are daemon threads named
     * {@code AtmMemOpt-RecipeDecode-N}, bounded by min(availableProcessors, 8); the
     * common ForkJoinPool is never used. The pool is created only when the parallel path
     * is actually taken and is shut down in a finally block.
     */
    public static <T> List<Attempt<T>> decodeAll(List<Input<T>> inputs, boolean parallel) {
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

        int threads = RecipeParallelDecodePolicy.workerCount(Runtime.getRuntime().availableProcessors());
        ThreadPoolExecutor pool = new ThreadPoolExecutor(
                threads, threads, 1L, TimeUnit.SECONDS, new LinkedBlockingQueue<>(),
                r -> {
                    Thread t = new Thread(r, "AtmMemOpt-RecipeDecode-" + WORKER_SEQ.incrementAndGet());
                    t.setDaemon(true);
                    return t;
                });
        List<Future<T>> futures = new ArrayList<>(Collections.nCopies(inputs.size(), null));
        boolean interrupted = false;
        try {
            for (int i = 0; i < inputs.size(); i++) {
                // Pre-existing config/learned blocklist entries never reach a worker.
                if (isBlocklisted(inputs.get(i).serializerType)) {
                    continue;
                }
                try {
                    futures.set(i, pool.submit(inputs.get(i).decoder));
                } catch (RuntimeException rejected) {
                    // Pool rejected a task (e.g. shutdown race): the remainder runs on the caller.
                    break;
                }
            }
            for (int i = 0; i < inputs.size(); i++) {
                // An interrupted caller must not fall back to sequential decoding: that would
                // keep doing work after a cancelled reload. future.get() below also fails fast
                // with InterruptedException while the flag is set, so skipped/blocklisted
                // entries need the same treatment before runSequentially is reached.
                if (interrupted || Thread.currentThread().isInterrupted()) {
                    interrupted = true;
                    attempts.add(new Attempt<>(null,
                            new InterruptedException("Parallel decode interrupted"), false, false));
                    continue;
                }
                Future<T> future = futures.get(i);
                if (future == null) {
                    attempts.add(runSequentially(inputs.get(i), false));
                    continue;
                }
                T value = null;
                Throwable error = null;
                try {
                    value = future.get();
                } catch (InterruptedException ie) {
                    interrupted = true;
                    Thread.currentThread().interrupt();
                    future.cancel(true);
                    error = ie;
                } catch (ExecutionException ee) {
                    error = ee.getCause() != null ? ee.getCause() : ee;
                } catch (RuntimeException cancelled) {
                    error = cancelled;
                }
                if (error == null) {
                    attempts.add(new Attempt<>(value, null, true, false));
                } else if (isFatal(error) || error instanceof InterruptedException) {
                    // Fatal JVM errors and caller interruption are not serializer failures.
                    attempts.add(new Attempt<>(null, error, true, false));
                } else {
                    // Worker failure: retry on this thread FIRST. A broken recipe (old JSON
                    // format, missing mod reference, typo) fails the same way sequentially;
                    // blocklisting its type would poison every other recipe of that type for
                    // the whole JVM. Only a retry that succeeds proves a parallel-only
                    // (thread-safety) failure worth learning and cancelling pending work for.
                    Attempt<T> retry = runSequentially(inputs.get(i), true);
                    if (retry.error == null) {
                        String learned = learnBlocklistedType(inputs.get(i).serializerType);
                        if (learned != null) {
                            // learnBlocklistedType only returns a non-null value for a new entry.
                            com.atmmemopt.AtmMemOpt.LOGGER.warn(
                                    "[AtmMemOpt] Recipe serializer '{}' failed during parallel decoding; "
                                            + "added it to the learned blocklist and will decode this type "
                                            + "sequentially from now on.", learned);
                            // Newly learned type: also pull any not-yet-started tasks of the same
                            // type back to this thread for the rest of this apply.
                            for (int j = i + 1; j < inputs.size(); j++) {
                                Future<T> pending = futures.get(j);
                                if (pending != null && !pending.isDone()
                                        && RecipeParallelDecodePolicy.isBlocklisted(inputs.get(j).serializerType,
                                                Collections.emptySet(), LEARNED_BLOCKLIST)) {
                                    pending.cancel(true);
                                    futures.set(j, null);
                                }
                            }
                        }
                    }
                    // Both failed: pass the sequential error through unchanged so the mixin's
                    // vanilla-identical handling reports it, without learning the type.
                    attempts.add(retry);
                }
            }
        } finally {
            // Drain any still-running tasks before shutdown so no recipe decoder survives apply.
            for (Future<T> future : futures) {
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
        return attempts;
    }

    private static <T> Attempt<T> runSequentially(Input<T> input, boolean fallbackRetry) {
        try {
            return new Attempt<>(input.decoder.call(), null, false, fallbackRetry);
        } catch (Throwable t) {
            return new Attempt<>(null, t, false, fallbackRetry);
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
                "M32 recipes=%d fp=%s parallel=%s fallbackRetries=%d blocklistedTypes=%d",
                LAST_RECIPE_COUNT.get(), lastFingerprint, lastParallel,
                LAST_FALLBACK_RETRIES.get(), LEARNED_BLOCKLIST.size()
        );
    }

    public static int getLearnedBlocklistSize() {
        return LEARNED_BLOCKLIST.size();
    }

    public static long getTotalFallbackRetries() {
        return TOTAL_FALLBACK_RETRIES.get();
    }

    /** Resets the displayed per-apply counters only; the learned blocklist is safety state and persists. */
    public static void resetDiag() {
        LAST_RECIPE_COUNT.set(0);
        LAST_FALLBACK_RETRIES.set(0);
        lastFingerprint = "0";
        lastParallel = "skipped";
    }
}
