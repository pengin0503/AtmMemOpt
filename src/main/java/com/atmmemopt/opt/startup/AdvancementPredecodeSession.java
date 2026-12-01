package com.atmmemopt.opt.startup;

import com.atmmemopt.opt.concurrent.AtmMemOptWorkers;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraft.advancements.Advancement;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.common.conditions.ConditionalOps;
import net.neoforged.neoforge.common.conditions.ICondition;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Module 47: per-apply pre-decode session for {@code ServerAdvancementManager.apply}.
 *
 * <p>This is a pure, caller-thread-owned session. It runs the exact vanilla decode body
 * ({@link ICondition#getWithWithConditionsCodec}) for <em>condition-free</em> advancement
 * JSON on the shared bounded worker pool, joins every worker before returning, and keys the
 * outcomes by {@link JsonElement} identity. The vanilla {@code apply} loop still performs
 * every {@code validate}, {@code builder.put}, tree build and field write in the exact
 * original order; the mixin only substitutes the decoded {@link Optional} (or rethrows the
 * exact cached throwable) at the original {@code lambda$apply$0} call site.
 *
 * <p>Fail-closed rules (all mandatory):
 * <ul>
 *   <li>below {@link #MIN_ENTRIES} no session is built (the caller runs the exact vanilla loop);</li>
 *   <li>entries whose JSON is a {@link JsonObject} with {@code neoforge:conditions} are ineligible;</li>
 *   <li>a {@link JsonElement} instance used by more than one entry is ineligible (ambiguous replay);</li>
 *   <li>null JSON, rejected/interrupted chunks, {@link ExecutionException}, or any captured
 *       {@link Error} discards the whole session;</li>
 *   <li>no content hashing, no cross-reload map, no reuse of {@link Advancement} objects.</li>
 * </ul>
 *
 * <p>No Minecraft state is read or written here beyond the read-only registry ops/decode; no
 * worker touches the listener's map, builder, tree, registries or profiler.
 */
public final class AdvancementPredecodeSession {
    /** Entries per worker task, matching M37/M46 chunking. */
    static final int CHUNK_SIZE = 256;

    /** Below this input size the caller runs the exact vanilla loop (no session, no workers). */
    static final int MIN_ENTRIES = 64;

    /** Depth cap for recursive {@code neoforge:conditions} scanning; exceeding it fails closed. */
    private static final int MAX_CONDITION_SCAN_DEPTH = 64;

    // Cumulative diagnostic counters for /atmmemopt status.
    private static final AtomicLong TOTAL_SESSIONS = new AtomicLong();
    private static final AtomicLong TOTAL_PREDECODED = new AtomicLong();
    private static final AtomicLong TOTAL_REPLAYED = new AtomicLong();
    private static final AtomicLong TOTAL_FALLBACKS = new AtomicLong();
    private static final AtomicLong TOTAL_CONDITION_FALLBACKS = new AtomicLong();
    private static final AtomicLong TOTAL_ABORTED_SESSIONS = new AtomicLong();

    /** The exact vanilla decode body; a functional interface keeps the session unit-testable. */
    @FunctionalInterface
    interface Decoder {
        Optional<Advancement> decode(JsonElement json) throws Exception;
    }

    /** One entry's decode outcome. Exactly one of {@link #value}/{@link #error} is meaningful. */
    public static final class Outcome {
        public final Optional<Advancement> value;
        public final Throwable error;

        private Outcome(Optional<Advancement> value, Throwable error) {
            this.value = value;
            this.error = error;
        }

        static Outcome ok(Optional<Advancement> value) {
            return new Outcome(value, null);
        }

        static Outcome fail(Throwable error) {
            return new Outcome(null, error);
        }
    }

    /** Result of a build attempt: {@code session == null} means "run the exact vanilla loop". */
    public static final class Build {
        public static final Build NONE = new Build(null, false);

        public final AdvancementPredecodeSession session;
        /** True when a caller interruption was cleared and must be restored after the vanilla loop. */
        public final boolean restoreInterrupt;

        private Build(AdvancementPredecodeSession session, boolean restoreInterrupt) {
            this.session = session;
            this.restoreInterrupt = restoreInterrupt;
        }
    }

    private final IdentityHashMap<JsonElement, Outcome> outcomes;
    private final ConditionalOps<JsonElement> ops;
    private final int inputs;
    private final int eligible;
    private final int conditionBearing;
    private final int predecoded;
    private final int errors;

    private int hookCalls;
    private int replayed;
    private int liveFallbacks;

    private AdvancementPredecodeSession(
            IdentityHashMap<JsonElement, Outcome> outcomes,
            ConditionalOps<JsonElement> ops,
            int inputs,
            int eligible,
            int conditionBearing,
            int predecoded,
            int errors
    ) {
        this.outcomes = outcomes;
        this.ops = ops;
        this.inputs = inputs;
        this.eligible = eligible;
        this.conditionBearing = conditionBearing;
        this.predecoded = predecoded;
        this.errors = errors;
    }

    /**
     * Production entry point: pre-decodes every eligible entry of {@code input} with the exact
     * vanilla body. Returns {@link Build#NONE} when disabled, too small, or on any doubt.
     */
    public static Build build(Map<ResourceLocation, JsonElement> input,
                              ConditionalOps<JsonElement> ops,
                              boolean enabled) {
        if (!enabled || input == null || input.size() < MIN_ENTRIES || ops == null) {
            return Build.NONE;
        }
        return build(input, enabled, json ->
                ICondition.getWithWithConditionsCodec(Advancement.CONDITIONAL_CODEC, ops, json),
                ops);
    }

    /** Testable overload with an explicit decoder; still obeys every production rule. */
    static Build build(Map<ResourceLocation, JsonElement> input, boolean enabled, Decoder decoder) {
        return build(input, enabled, decoder, null);
    }

    private static Build build(Map<ResourceLocation, JsonElement> input,
                               boolean enabled,
                               Decoder decoder,
                               ConditionalOps<JsonElement> ops) {
        if (!enabled || input == null || input.isEmpty() || input.size() < MIN_ENTRIES || decoder == null) {
            return Build.NONE;
        }
        // A caller already interrupted before the pre-decode: submit nothing, leave the flag
        // clear so the vanilla loop can run, and report that it must be restored afterwards.
        if (Thread.currentThread().isInterrupted()) {
            Thread.interrupted();
            recordAbortedSession();
            return new Build(null, true);
        }

        // Pass 1: count JsonElement identities (null is ineligible because its identity cannot
        // distinguish entries). Pass 2 walks the exact map iteration order to build the work
        // list, so eligibility never reorders the caller's decode.
        IdentityHashMap<JsonElement, Integer> identityCounts = new IdentityHashMap<>();
        for (Map.Entry<ResourceLocation, JsonElement> entry : input.entrySet()) {
            JsonElement json = entry.getValue();
            if (json != null) {
                identityCounts.merge(json, 1, Integer::sum);
            }
        }

        List<JsonElement> eligibleInputs = new ArrayList<>(input.size());
        int conditionBearing = 0;
        for (Map.Entry<ResourceLocation, JsonElement> entry : input.entrySet()) {
            JsonElement json = entry.getValue();
            if (json == null) {
                continue;
            }
            if (containsConditionsKey(json)) {
                conditionBearing++;
                continue;
            }
            if (identityCounts.getOrDefault(json, 0) != 1) {
                // Duplicate JSON identity: both entries stay ineligible (vanilla decodes live).
                continue;
            }
            eligibleInputs.add(json);
        }

        if (conditionBearing > 0) {
            TOTAL_CONDITION_FALLBACKS.addAndGet(conditionBearing);
        }

        int eligible = eligibleInputs.size();
        if (eligible == 0) {
            return Build.NONE;
        }

        int n = eligibleInputs.size();
        int chunkCount = (n + CHUNK_SIZE - 1) / CHUNK_SIZE;
        ExecutorService pool = AtmMemOptWorkers.getPool();
        List<Future<Outcome[]>> futures = new ArrayList<>(chunkCount);

        for (int c = 0; c < chunkCount; c++) {
            int start = c * CHUNK_SIZE;
            int end = Math.min(n, start + CHUNK_SIZE);
            try {
                futures.add(pool.submit(() -> {
                    Outcome[] slots = new Outcome[end - start];
                    for (int k = 0; k < slots.length; k++) {
                        if (Thread.currentThread().isInterrupted()) {
                            for (int j = k; j < slots.length; j++) {
                                slots[j] = Outcome.fail(new InterruptedException(
                                        "M47 advancement predecode worker interrupted"));
                            }
                            break;
                        }
                        JsonElement json = eligibleInputs.get(start + k);
                        try {
                            Optional<Advancement> value = decoder.decode(json);
                            slots[k] = value == null
                                    ? Outcome.fail(new IllegalStateException(
                                            "M47 advancement predecode returned null"))
                                    : Outcome.ok(value);
                        } catch (Throwable t) {
                            slots[k] = Outcome.fail(t);
                        }
                    }
                    return slots;
                }));
            } catch (RuntimeException rejected) {
                // Rejection/shutdown race: discard the session and let vanilla run. Cancel any
                // queued chunk so it cannot start; a running chunk is read-only and may finish.
                cancelNotDone(futures);
                recordAbortedSession();
                return Build.NONE;
            }
        }

        IdentityHashMap<JsonElement, Outcome> outcomes = new IdentityHashMap<>();
        int predecoded = 0;
        int errors = 0;
        for (int c = 0; c < chunkCount; c++) {
            // Every chunk was appended by the sequential submit loop above; a submit failure
            // returns Build.NONE immediately, so this index is always present.
            Future<Outcome[]> future = futures.get(c);
            try {
                Outcome[] slots = future.get();
                if (slots == null || slots.length != Math.min(n, c * CHUNK_SIZE + CHUNK_SIZE) - c * CHUNK_SIZE) {
                    cancelNotDone(futures);
                    recordAbortedSession();
                    return Build.NONE;
                }
                for (int k = 0; k < slots.length; k++) {
                    Outcome outcome = slots[k];
                    if (outcome == null) {
                        cancelNotDone(futures);
                        recordAbortedSession();
                        return Build.NONE;
                    }
                    if (outcome.error != null) {
                        if (outcome.error instanceof InterruptedException
                                || outcome.error instanceof Error) {
                            // An interrupted worker or JVM-level Error means partial/uncertain
                            // outcomes; fail closed immediately instead of waiting on remaining chunks.
                            cancelNotDone(futures);
                            recordAbortedSession();
                            return Build.NONE;
                        }
                        errors++;
                        // Non-Error worker exceptions are NOT stored in outcomes: lookup(json)
                        // returns null so the calling thread falls back to sequential vanilla
                        // decoding, recovering any parallel-only codec race while preserving exact
                        // vanilla error/skip behavior for genuinely broken advancements.
                        continue;
                    }
                    if (outcome.value == null || outcome.value.isEmpty()) {
                        // Empty worker outcomes are NOT stored in outcomes so they are re-verified
                        // sequentially on the calling thread.
                        continue;
                    }
                    predecoded++;
                    outcomes.put(eligibleInputs.get(c * CHUNK_SIZE + k), outcome);
                }
            } catch (InterruptedException interrupted) {
                // Abandon the session: cancel every chunk that has not completed, never
                // interrupt a running chunk, clear the flag for the caller's vanilla fallback.
                cancelNotDone(futures);
                recordAbortedSession();
                Thread.interrupted();
                return new Build(null, true);
            } catch (ExecutionException | CancellationException failure) {
                cancelNotDone(futures);
                recordAbortedSession();
                return Build.NONE;
            } catch (RuntimeException failure) {
                cancelNotDone(futures);
                recordAbortedSession();
                return Build.NONE;
            }
        }

        TOTAL_SESSIONS.incrementAndGet();
        if (predecoded > 0) {
            TOTAL_PREDECODED.addAndGet(predecoded);
        }
        return new Build(new AdvancementPredecodeSession(
                outcomes, ops, input.size(), eligible, conditionBearing, predecoded, errors), false);
    }

    /**
     * Returns {@code true} if {@code json} contains NeoForge's {@code neoforge:conditions} key at
     * any depth (top-level or nested inside objects/arrays). Fails closed to {@code true} if the
     * recursion depth exceeds {@link #MAX_CONDITION_SCAN_DEPTH}.
     */
    static boolean containsConditionsKey(JsonElement json) {
        return containsConditionsKey(json, 0);
    }

    private static boolean containsConditionsKey(JsonElement json, int depth) {
        if (json == null || json.isJsonPrimitive() || json.isJsonNull()) {
            return false;
        }
        if (depth >= MAX_CONDITION_SCAN_DEPTH) {
            return true;
        }
        if (json instanceof JsonObject obj) {
            if (obj.has(ConditionalOps.DEFAULT_CONDITIONS_KEY)) {
                return true;
            }
            for (Map.Entry<String, JsonElement> entry : obj.entrySet()) {
                if (containsConditionsKey(entry.getValue(), depth + 1)) {
                    return true;
                }
            }
            return false;
        }
        if (json instanceof JsonArray arr) {
            for (JsonElement element : arr) {
                if (containsConditionsKey(element, depth + 1)) {
                    return true;
                }
            }
            return false;
        }
        return false;
    }

    /** Cancel queued (not-yet-started) chunks without interrupting a running read-only chunk. */
    private static void cancelNotDone(List<Future<Outcome[]>> futures) {
        for (Future<Outcome[]> pending : futures) {
            if (pending != null && !pending.isDone()) {
                pending.cancel(false);
            }
        }
    }

    /**
     * Returns the pre-decoded outcome for this exact JSON instance, or {@code null} when the
     * entry is ineligible (condition-bearing, duplicate identity, null, or not pre-decoded).
     * The caller records the live-fallback counter; a null result never means "skip".
     */
    public Outcome lookup(JsonElement json) {
        return json == null ? null : outcomes.get(json);
    }

    /**
     * Production replay decision: return the cached {@link Optional} or rethrow the exact
     * cached throwable, so the vanilla {@code catch (Exception)} logs and skips the same entry
     * (and an {@link Error} aborts at the same point). Kept here rather than in the mixin so
     * the replay contract is directly testable.
     */
    public static Optional<Advancement> valueOrRethrow(Outcome outcome) {
        Throwable error = outcome.error;
        if (error != null) {
            if (error instanceof RuntimeException runtime) {
                throw runtime;
            }
            if (error instanceof Error jvmError) {
                throw jvmError;
            }
            throw new RuntimeException(error);
        }
        return outcome.value;
    }

    public void recordHookCall() {
        hookCalls++;
    }

    public void recordReplay() {
        replayed++;
        TOTAL_REPLAYED.incrementAndGet();
    }

    public void recordLiveFallback() {
        liveFallbacks++;
        TOTAL_FALLBACKS.incrementAndGet();
    }

    public static void recordAbortedSession() {
        TOTAL_ABORTED_SESSIONS.incrementAndGet();
    }

    public static long getTotalSessions() {
        return TOTAL_SESSIONS.get();
    }

    public static long getTotalPredecoded() {
        return TOTAL_PREDECODED.get();
    }

    public static long getTotalReplayed() {
        return TOTAL_REPLAYED.get();
    }

    public static long getTotalFallbacks() {
        return TOTAL_FALLBACKS.get();
    }

    public static long getTotalConditionFallbacks() {
        return TOTAL_CONDITION_FALLBACKS.get();
    }

    public static long getTotalAbortedSessions() {
        return TOTAL_ABORTED_SESSIONS.get();
    }

    static void resetStatsForTesting() {
        TOTAL_SESSIONS.set(0);
        TOTAL_PREDECODED.set(0);
        TOTAL_REPLAYED.set(0);
        TOTAL_FALLBACKS.set(0);
        TOTAL_CONDITION_FALLBACKS.set(0);
        TOTAL_ABORTED_SESSIONS.set(0);
    }

    /** Decode ops used by this session (diagnostics/equivalence only; never identity-compared). */
    ConditionalOps<JsonElement> ops() {
        return ops;
    }

    public int inputCount() {
        return inputs;
    }

    public int eligibleCount() {
        return eligible;
    }

    public int conditionBearingCount() {
        return conditionBearing;
    }

    public int predecodedCount() {
        return predecoded;
    }

    public int errorCount() {
        return errors;
    }

    public int hookCalls() {
        return hookCalls;
    }

    public int replayedCount() {
        return replayed;
    }

    public int liveFallbacks() {
        return liveFallbacks;
    }
}
