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

    /**
     * Files per worker task. The old 1-file/1-Callable scheme created 218,683 FutureTasks in
     * ATM10; chunking at 256 keeps the same per-file outcome contract with ~854 tasks.
     */
    static final int CHUNK_SIZE = 256;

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
        return parseAllChunked(tasks, CHUNK_SIZE, AtmMemOptWorkers.getPool());
    }

    /**
     * Package-private pure chunk helper (unit-testable with any executor): submits one task per
     * chunk of {@code chunkSize} files, flattens results in exact input order, and keeps the
     * original per-file {@link ParseOutcome} contract - a failing file is recorded as a failed
     * outcome and never aborts the rest of its chunk. On caller interruption, unfinished chunks
     * are cancelled and their files are retried sequentially on the calling thread, one by one;
     * already-completed chunks are reused. The interrupt flag is restored only AFTER the whole
     * fallback loop (PR #26 fix) so sequential I/O is not killed by ClosedByInterruptException.
     */
    static <T> List<ParseOutcome<T>> parseAllChunked(List<Callable<T>> tasks, int chunkSize,
                                                     ExecutorService executor) {
        int n = tasks.size();
        List<ParseOutcome<T>> outcomes = new ArrayList<>(n);
        if (n == 0) {
            return outcomes;
        }
        int step = Math.max(1, chunkSize);
        int chunkCount = (n + step - 1) / step;
        List<Future<List<ParseOutcome<T>>>> futures = new ArrayList<>(chunkCount);
        List<Integer> chunkSizes = new ArrayList<>(chunkCount);
        for (int from = 0; from < n; from += step) {
            int startIdx = from;
            int endIdx = Math.min(n, from + step);
            chunkSizes.add(endIdx - startIdx);
            futures.add(executor.submit(() -> {
                List<ParseOutcome<T>> chunkOut = new ArrayList<>(endIdx - startIdx);
                for (int i = startIdx; i < endIdx; i++) {
                    // Per-file semantics: one malformed file must not lose the others.
                    try {
                        chunkOut.add(ParseOutcome.ok(tasks.get(i).call()));
                    } catch (Throwable t) {
                        chunkOut.add(ParseOutcome.fail(t));
                    }
                }
                return chunkOut;
            }));
        }
        for (int c = 0; c < chunkCount; c++) {
            int expected = chunkSizes.get(c);
            List<ParseOutcome<T>> chunkOut;
            try {
                chunkOut = futures.get(c).get();
            } catch (InterruptedException e) {
                FALLBACKS.increment();
                for (int j = c; j < chunkCount; j++) {
                    int chunkStart = j * step;
                    int chunkEnd = Math.min(n, chunkStart + step);
                    Future<List<ParseOutcome<T>>> future = futures.get(j);
                    if (future.isDone()) {
                        // A worker already produced this chunk's results: reuse them instead of
                        // re-running the files, and keep 'outcomes' aligned with the input tasks.
                        try {
                            outcomes.addAll(future.get());
                        } catch (InterruptedException ie) {
                            // get() on a completed future must not block; keep the flag clear
                            // until the whole fallback has finished.
                            outcomes.addAll(failedChunk(chunkSizes.get(j), ie));
                        } catch (ExecutionException ee) {
                            Throwable cause = ee.getCause() != null ? ee.getCause() : ee;
                            outcomes.addAll(failedChunk(chunkSizes.get(j), cause));
                        } catch (Throwable t) {
                            outcomes.addAll(failedChunk(chunkSizes.get(j), t));
                        }
                    } else {
                        future.cancel(true);
                        // Sequential retry is per file, exactly like the pre-chunk behaviour.
                        for (int i = chunkStart; i < chunkEnd; i++) {
                            try {
                                outcomes.add(ParseOutcome.ok(tasks.get(i).call()));
                            } catch (Throwable t) {
                                outcomes.add(ParseOutcome.fail(t));
                            }
                        }
                    }
                }
                // Deliberately last: restoring earlier makes fallback I/O fail immediately.
                Thread.currentThread().interrupt();
                break;
            } catch (ExecutionException e) {
                Throwable cause = e.getCause() != null ? e.getCause() : e;
                chunkOut = failedChunk(expected, cause);
            }
            outcomes.addAll(chunkOut);
        }
        return outcomes;
    }

    private static <T> List<ParseOutcome<T>> failedChunk(int size, Throwable failure) {
        List<ParseOutcome<T>> out = new ArrayList<>(size);
        ParseOutcome<T> marker = ParseOutcome.fail(failure);
        for (int i = 0; i < size; i++) {
            out.add(marker);
        }
        return out;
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

        ResourceLocation[] fileLocs = new ResourceLocation[size];
        ResourceLocation[] ids = new ResourceLocation[size];
        Resource[] resourceArr = new Resource[size];

        int idx = 0;
        for (Map.Entry<ResourceLocation, Resource> entry : resources.entrySet()) {
            ResourceLocation fileLoc = entry.getKey();
            fileLocs[idx] = fileLoc;
            ids[idx] = converter.fileToId(fileLoc);
            resourceArr[idx] = entry.getValue();
            idx++;
        }

        // Chunk directly over Resource[] with zero per-file lambda allocations
        // (eliminates 650k+ Callable/ReaderSupplier/JsonParser lambdas on ATM10's 218k files).
        List<ParseOutcome<JsonElement>> outcomes =
                parseResourcesChunked(resourceArr, gson, CHUNK_SIZE, AtmMemOptWorkers.getPool());
        Logger log = vanillaLogger != null ? vanillaLogger : LOGGER;
        for (int i = 0; i < size; i++) {
            ResourceLocation fileLoc = fileLocs[i];
            ResourceLocation id = ids[i];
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

    private static List<ParseOutcome<JsonElement>> parseResourcesChunked(
            Resource[] resources, Gson gson, int chunkSize, ExecutorService executor) {
        int n = resources.length;
        List<ParseOutcome<JsonElement>> outcomes = new ArrayList<>(n);
        if (n == 0) {
            return outcomes;
        }
        int step = Math.max(1, chunkSize);
        int chunkCount = (n + step - 1) / step;
        List<Future<List<ParseOutcome<JsonElement>>>> futures = new ArrayList<>(chunkCount);
        int[] chunkSizes = new int[chunkCount];
        int cIdx = 0;
        for (int from = 0; from < n; from += step) {
            int startIdx = from;
            int endIdx = Math.min(n, from + step);
            chunkSizes[cIdx++] = endIdx - startIdx;
            futures.add(executor.submit(() -> {
                List<ParseOutcome<JsonElement>> chunkOut = new ArrayList<>(endIdx - startIdx);
                for (int i = startIdx; i < endIdx; i++) {
                    try (Reader reader = resources[i].openAsReader()) {
                        chunkOut.add(ParseOutcome.ok(GsonHelper.fromJson(gson, reader, JsonElement.class)));
                    } catch (Throwable t) {
                        chunkOut.add(ParseOutcome.fail(t));
                    }
                }
                return chunkOut;
            }));
        }
        for (int c = 0; c < chunkCount; c++) {
            int expected = chunkSizes[c];
            List<ParseOutcome<JsonElement>> chunkOut;
            try {
                chunkOut = futures.get(c).get();
            } catch (InterruptedException e) {
                FALLBACKS.increment();
                for (int j = c; j < chunkCount; j++) {
                    int chunkStart = j * step;
                    int chunkEnd = Math.min(n, chunkStart + step);
                    Future<List<ParseOutcome<JsonElement>>> future = futures.get(j);
                    if (future.isDone()) {
                        try {
                            outcomes.addAll(future.get());
                        } catch (InterruptedException ie) {
                            outcomes.addAll(failedChunk(chunkSizes[j], ie));
                        } catch (ExecutionException ee) {
                            Throwable cause = ee.getCause() != null ? ee.getCause() : ee;
                            outcomes.addAll(failedChunk(chunkSizes[j], cause));
                        } catch (Throwable t) {
                            outcomes.addAll(failedChunk(chunkSizes[j], t));
                        }
                    } else {
                        future.cancel(true);
                        for (int i = chunkStart; i < chunkEnd; i++) {
                            try (Reader reader = resources[i].openAsReader()) {
                                outcomes.add(ParseOutcome.ok(GsonHelper.fromJson(gson, reader, JsonElement.class)));
                            } catch (Throwable t) {
                                outcomes.add(ParseOutcome.fail(t));
                            }
                        }
                    }
                }
                Thread.currentThread().interrupt();
                break;
            } catch (ExecutionException e) {
                Throwable cause = e.getCause() != null ? e.getCause() : e;
                chunkOut = failedChunk(expected, cause);
            }
            outcomes.addAll(chunkOut);
        }
        return outcomes;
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

    /**
     * Opens one Reader per file and closes it on every path, including parse failures and
     * worker interruption. Package-private so the close contract can be unit-tested directly.
     */
    static <T> T readAndParse(ReaderOpener opener, ReaderParser<T> parser) throws IOException {
        try (Reader reader = opener.open()) {
            return parser.parse(reader);
        }
    }

    @FunctionalInterface
    interface ReaderOpener {
        Reader open() throws IOException;
    }

    @FunctionalInterface
    interface ReaderParser<T> {
        T parse(Reader reader);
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
