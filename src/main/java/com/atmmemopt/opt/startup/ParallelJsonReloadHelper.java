package com.atmmemopt.opt.startup;

import com.atmmemopt.config.AtmMemOptConfig;
import com.atmmemopt.opt.concurrent.AtmMemOptWorkers;
import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonParseException;
import net.minecraft.resources.FileToIdConverter;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.util.GsonHelper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.Reader;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.LongAdder;

/**
 * Module 37 (World Load / Reload): Parallelizes JSON file reading and Gson parsing in
 * {@code SimpleJsonResourceReloadListener.scanDirectory} when a directory has at least
 * {@code parallelJsonReloadMinFiles} entries (default 256).
 *
 * Guarantees:
 * - Deterministic insertion order into the target map matching vanilla's {@code listMatchingResources} order.
 * - Exact vanilla duplicate-ID exception and {@code Couldn't parse data file} error logging.
 * - Uses the shared self-expiring daemon pool {@link AtmMemOptWorkers} (zero idle threads/RAM
 *   during gameplay); any interruption falls back sequentially.
 */
public final class ParallelJsonReloadHelper {
    private static final Logger LOGGER = LoggerFactory.getLogger("AtmMemOptParallelJson");

    private static volatile boolean enabled = true;
    private static volatile int minFiles = 256;

    private static final LongAdder DIRECTORIES_PARALLELIZED = new LongAdder();
    private static final LongAdder FILES_PARSED_PARALLEL = new LongAdder();
    private static final LongAdder FALLBACKS = new LongAdder();

    private ParallelJsonReloadHelper() {
    }

    public static void refreshConfig() {
        if (AtmMemOptConfig.isSpecLoaded()) {
            try {
                enabled = AtmMemOptConfig.ENABLE_PARALLEL_JSON_RELOAD.get();
                minFiles = AtmMemOptConfig.PARALLEL_JSON_RELOAD_MIN_FILES.get();
                return;
            } catch (IllegalStateException ignored) {
            }
        }
        enabled = AtmMemOptConfig.getEarlyBoolean("enableParallelJsonReload", true);
    }

    public static boolean isEnabled() {
        return enabled;
    }

    public static int getMinFiles() {
        return minFiles;
    }

    public static int workerCount() {
        return AtmMemOptWorkers.workerCount();
    }

    /**
     * Pure helper for unit tests and production: executes parsing tasks in parallel on the
     * shared self-expiring daemon pool and returns results in the exact input order.
     */
    public static <T> List<ParseOutcome<T>> parseAllParallel(List<Callable<T>> tasks) {
        int n = tasks.size();
        List<ParseOutcome<T>> outcomes = new ArrayList<>(n);
        if (n == 0) {
            return outcomes;
        }
        ExecutorService pool = AtmMemOptWorkers.getPool();
        List<Future<ParseOutcome<T>>> futures = new ArrayList<>(n);
        for (Callable<T> task : tasks) {
            futures.add(pool.submit(() -> {
                try {
                    return ParseOutcome.ok(task.call());
                } catch (Throwable t) {
                    return ParseOutcome.fail(t);
                }
            }));
        }
        for (int i = 0; i < n; i++) {
            try {
                outcomes.add(futures.get(i).get());
            } catch (InterruptedException e) {
                FALLBACKS.increment();
                // Cancel unfinished tasks and finish sequentially on the calling thread.
                // The interrupt flag is intentionally restored only AFTER this loop: fallback
                // tasks perform real I/O (resource.openAsReader()), which can fail immediately
                // with ClosedByInterruptException if the flag is already set.
                for (int j = i; j < n; j++) {
                    Future<ParseOutcome<T>> future = futures.get(j);
                    if (future.isDone()) {
                        // A worker already produced this result: reuse it instead of re-running
                        // the task, and keep 'outcomes' index-aligned with the input tasks.
                        try {
                            outcomes.add(future.get());
                        } catch (InterruptedException ie) {
                            // get() on a completed future must not block; keep the flag clear
                            // until the whole fallback has finished.
                            outcomes.add(ParseOutcome.fail(ie));
                        } catch (ExecutionException ee) {
                            outcomes.add(ParseOutcome.fail(ee.getCause() != null ? ee.getCause() : ee));
                        } catch (Throwable t) {
                            outcomes.add(ParseOutcome.fail(t));
                        }
                    } else {
                        future.cancel(true);
                        try {
                            outcomes.add(ParseOutcome.ok(tasks.get(j).call()));
                        } catch (Throwable t) {
                            outcomes.add(ParseOutcome.fail(t));
                        }
                    }
                }
                Thread.currentThread().interrupt();
                break;
            } catch (ExecutionException e) {
                outcomes.add(ParseOutcome.fail(e.getCause() != null ? e.getCause() : e));
            }
        }
        return outcomes;
    }

    /**
     * Parallel drop-in for {@code SimpleJsonResourceReloadListener.scanDirectory}.
     * Returns {@code true} if handled in parallel, {@code false} if caller should run vanilla.
     */
    public static boolean scanDirectoryParallel(
            ResourceManager resourceManager,
            String directory,
            Gson gson,
            Map<ResourceLocation, JsonElement> output,
            Logger vanillaLogger
    ) {
        if (!enabled) {
            return false;
        }
        FileToIdConverter converter = FileToIdConverter.json(directory);
        Map<ResourceLocation, Resource> resources = converter.listMatchingResources(resourceManager);
        int size = resources.size();
        if (size < minFiles) {
            return false;
        }

        List<ResourceLocation> fileLocs = new ArrayList<>(size);
        List<ResourceLocation> ids = new ArrayList<>(size);
        List<Callable<JsonElement>> tasks = new ArrayList<>(size);

        for (Map.Entry<ResourceLocation, Resource> entry : resources.entrySet()) {
            ResourceLocation fileLoc = entry.getKey();
            ResourceLocation id = converter.fileToId(fileLoc);
            Resource resource = entry.getValue();
            fileLocs.add(fileLoc);
            ids.add(id);
            tasks.add(() -> {
                try (Reader reader = resource.openAsReader()) {
                    return GsonHelper.fromJson(gson, reader, JsonElement.class);
                }
            });
        }

        List<ParseOutcome<JsonElement>> outcomes = parseAllParallel(tasks);
        Logger log = vanillaLogger != null ? vanillaLogger : LOGGER;
        for (int i = 0; i < size; i++) {
            ResourceLocation fileLoc = fileLocs.get(i);
            ResourceLocation id = ids.get(i);
            ParseOutcome<JsonElement> outcome = outcomes.get(i);
            if (outcome.error != null) {
                Throwable err = outcome.error;
                if (err instanceof IllegalArgumentException || err instanceof IOException || err instanceof JsonParseException) {
                    log.error("Couldn't parse data file {} from {}", id, fileLoc, err);
                } else if (err instanceof RuntimeException re) {
                    throw re;
                } else if (err instanceof Error e) {
                    throw e;
                } else {
                    log.error("Couldn't parse data file {} from {}", id, fileLoc, err);
                }
                continue;
            }
            JsonElement prev = output.put(id, outcome.value);
            if (prev != null) {
                throw new IllegalStateException("Duplicate data file ignored with ID " + id);
            }
        }

        DIRECTORIES_PARALLELIZED.increment();
        FILES_PARSED_PARALLEL.add(size);
        return true;
    }

    public static long getDirectoriesParallelized() {
        return DIRECTORIES_PARALLELIZED.sum();
    }

    public static long getFilesParsedParallel() {
        return FILES_PARSED_PARALLEL.sum();
    }

    public static long getFallbacks() {
        return FALLBACKS.sum();
    }

    public static final class ParseOutcome<T> {
        public final T value;
        public final Throwable error;

        private ParseOutcome(T value, Throwable error) {
            this.value = value;
            this.error = error;
        }

        public static <T> ParseOutcome<T> ok(T value) {
            return new ParseOutcome<>(value, null);
        }

        public static <T> ParseOutcome<T> fail(Throwable error) {
            return new ParseOutcome<>(null, error);
        }
    }
}
