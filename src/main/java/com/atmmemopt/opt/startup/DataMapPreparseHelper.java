package com.atmmemopt.opt.startup;

import com.atmmemopt.config.AtmMemOptConfig;
import com.atmmemopt.opt.concurrent.AtmMemOptWorkers;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.atomic.LongAdder;

/**
 * Module 46: bounded, read-only pre-parse of {@code DataMapLoader.readData}'s JSON units.
 *
 * <p>This helper never mutates Minecraft state and never decides whether a data-map entry is
 * loaded: it only runs the exact vanilla {@code JsonParser.parseReader -> codec.decode(...)
 * .getOrThrow()} body for each resource and returns the per-resource outcomes in input order.
 * The caller (the DataMapLoader mixin) replays a unit only when <em>every</em> resource in
 * that unit parsed successfully; otherwise it discards the whole unit and lets the stock
 * sequential {@code readData} run, preserving vanilla's per-file catch/log/skip semantics.
 *
 * <p>Workers use the shared self-expiring daemon pool in {@link AtmMemOptWorkers}. Small
 * inputs still go through the caller if {@code parallel == false} (used by tests and by the
 * fail-closed path when the caller-thread ConditionContext warm-up could not be completed).
 */
public final class DataMapPreparseHelper {
    private static final Logger LOGGER = LoggerFactory.getLogger("AtmMemOptDataMapPreparse");

    /** Files per worker task, matching M37's chunking so the shared pool sees few tasks. */
    static final int CHUNK_SIZE = 256;

    /** NeoForge's default conditions key; any file containing it fails closed to vanilla. */
    public static final String CONDITIONS_KEY = "neoforge:conditions";

    private static final LongAdder WORKER_TASKS = new LongAdder();
    private static final LongAdder PREPARSED_FILES = new LongAdder();
    private static final LongAdder REPLAYED_FILES = new LongAdder();
    private static final LongAdder FALLBACK_FILES = new LongAdder();
    private static final LongAdder PARTIAL_REPLAY_UNITS = new LongAdder();
    private static final LongAdder PARTIAL_REPLAYED_FILES = new LongAdder();
    private static final LongAdder PARTIAL_FALLBACK_FILES = new LongAdder();
    private static final LongAdder CONDITION_FALLBACKS = new LongAdder();
    private static final LongAdder SESSIONS = new LongAdder();
    private static final LongAdder ABORTED_SESSIONS = new LongAdder();

    private static volatile boolean enabled;

    /**
     * Sentinel exception thrown on a worker when a data-map JSON contains conditions.
     * The containing unit is discarded and re-run sequentially by vanilla {@code readData}.
     */
    public static final class ConditionFallbackException extends RuntimeException {
        public static final ConditionFallbackException INSTANCE = new ConditionFallbackException();

        private ConditionFallbackException() {
            super("M46: condition-bearing data-map file falls back to vanilla", null, false, false);
        }
    }

    private DataMapPreparseHelper() {
    }

    /** One resource-level parse task. The parser is the exact vanilla readData body. */
    public static final class Input<T> {
        /** Diagnostic id (resource location); never used for logic. */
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

    /**
     * One (registry, data-map type) unit. {@code identityKeys} are stable per-resource
     * identity tokens (the shared {@code PackResources} instance in production); the
     * sequential replay checks these before trusting {@code parsed}.
     */
    public record UnitSpec(Object registryKey, Object attachmentType, List<?> identityKeys,
                           int start, int count) {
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
                enabled = AtmMemOptConfig.ENABLE_DATA_MAP_PREPARSE.get();
                return;
            } catch (IllegalStateException ignored) {
                // fall through to the early file read
            }
        }
        enabled = AtmMemOptConfig.getEarlyBoolean("enableDataMapPreparse", true);
    }

    public static boolean isEnabled() {
        return enabled;
    }

    /**
     * Returns true if {@code element} or any nested object/array contains the
     * {@value #CONDITIONS_KEY} key. Condition-bearing files must never be decoded on
     * pre-parse workers; they fail closed to vanilla {@code readData}.
     */
    public static boolean containsConditionsKey(JsonElement element) {
        if (element == null || element.isJsonNull() || element.isJsonPrimitive()) {
            return false;
        }
        if (element.isJsonObject()) {
            JsonObject obj = element.getAsJsonObject();
            if (obj.has(CONDITIONS_KEY)) {
                return true;
            }
            for (var entry : obj.entrySet()) {
                if (containsConditionsKey(entry.getValue())) {
                    return true;
                }
            }
            return false;
        }
        if (element.isJsonArray()) {
            for (JsonElement child : element.getAsJsonArray()) {
                if (containsConditionsKey(child)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Parses all inputs in exact input order. Per-input throwables are captured, never
     * rethrown, so the caller can decide to fall back for the containing unit. Fatal JVM
     * errors are captured like all other throwables; the caller inspects them and rethrows
     * {@link Error}s before any replay, matching vanilla {@code readData}'s
     * {@code catch (Exception)} boundary.
     */
    public static <T> Batch<T> parseAll(List<Input<T>> inputs, boolean parallel) {
        return ChunkedPreparseExecutor.execute(
                inputs,
                parallel,
                CHUNK_SIZE,
                "DataMap preparse",
                "Malformed DataMap preparse chunk outcome",
                false,
                input -> input.parser,
                WORKER_TASKS::increment,
                PREPARSED_FILES::increment,
                Outcome::new,
                Batch::new
        );
    }

    public static void recordSessionStarted() {
        SESSIONS.increment();
    }

    public static void recordSessionAborted() {
        ABORTED_SESSIONS.increment();
    }

    public static void recordReplayedFiles(int count) {
        if (count > 0) {
            REPLAYED_FILES.add(count);
        }
    }

    public static void recordFallbackFiles(int count) {
        if (count > 0) {
            FALLBACK_FILES.add(count);
        }
    }

    /**
     * Records a partial unit replay: increments total replayed/fallback file counters as well
     * as the partial-unit-specific counters so partial vs. full replay is directly observable.
     */
    public static void recordPartialReplay(int replayedCount, int fallbackCount) {
        PARTIAL_REPLAY_UNITS.increment();
        if (replayedCount > 0) {
            REPLAYED_FILES.add(replayedCount);
            PARTIAL_REPLAYED_FILES.add(replayedCount);
        }
        if (fallbackCount > 0) {
            FALLBACK_FILES.add(fallbackCount);
            PARTIAL_FALLBACK_FILES.add(fallbackCount);
        }
    }

    public static void recordConditionFallback() {
        CONDITION_FALLBACKS.increment();
    }

    /** TRACE-level helper; the mixin only needs it for rare warm-up failures. */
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

    public static long getFallbackFiles() {
        return FALLBACK_FILES.sum();
    }

    public static long getPartialReplayUnits() {
        return PARTIAL_REPLAY_UNITS.sum();
    }

    public static long getPartialReplayedFiles() {
        return PARTIAL_REPLAYED_FILES.sum();
    }

    public static long getPartialFallbackFiles() {
        return PARTIAL_FALLBACK_FILES.sum();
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

    /** Status reset used by tests and by the diagnostics command. */
    public static void resetDiag() {
        WORKER_TASKS.reset();
        PREPARSED_FILES.reset();
        REPLAYED_FILES.reset();
        FALLBACK_FILES.reset();
        PARTIAL_REPLAY_UNITS.reset();
        PARTIAL_REPLAYED_FILES.reset();
        PARTIAL_FALLBACK_FILES.reset();
        CONDITION_FALLBACKS.reset();
        SESSIONS.reset();
        ABORTED_SESSIONS.reset();
    }
}
