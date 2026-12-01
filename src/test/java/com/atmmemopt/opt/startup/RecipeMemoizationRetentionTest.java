package com.atmmemopt.opt.startup;

import net.minecraft.server.Bootstrap;
import net.neoforged.neoforge.common.conditions.WithConditions;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Wave 17 / M35: SoftReference retention.
 *
 * <p>The invariant under test is the project's governing rule: eviction is a pure cache
 * concern. A reclaimed value must be indistinguishable from a value that was never stored, so
 * the M32 path re-decodes it from the same key inputs and obtains the identical recipe, in the
 * identical order, with the identical skip/error behaviour.
 *
 * <p>The "apply" model below mirrors {@code RecipeManagerMixin} exactly: build the key from
 * {@code globalKey|index|id|jsonHash}, look it up, and on a miss decode through the normal
 * path and store only a successful decode. {@code reclaimForTest} clears a SoftReference the
 * same way the GC does, deterministically.
 */
class RecipeMemoizationRetentionTest {
    private static final String GLOBAL = "wave17-global-key";
    private static final long SEED = 0x5EED_0000_0000_17A1L;

    @BeforeAll
    static void allowMinecraftClassesWithoutFullBootstrap() throws Exception {
        Field flag = Bootstrap.class.getDeclaredField("isBootstrapped");
        flag.setAccessible(true);
        flag.set(null, true);
    }

    @BeforeEach
    @AfterEach
    void cleanState() {
        RecipeMemoizationHelper.clearCache();
        RecipeMemoizationHelper.resetDiag();
        RecipeMemoizationHelper.applyEnabled(true);
    }

    private record Input(String id, String json) {
    }

    private record Output(String id, int index, boolean skip, String value, String error) {
    }

    private static final class Run {
        final List<Output> outputs = new ArrayList<>();
        int decodes;
        String fingerprint;
    }

    /** Deterministic decoder: the exact same JSON must always produce the exact same value. */
    private static Optional<WithConditions<String>> decode(String json) {
        if (json.contains("\"fail\":true")) {
            // Mirrors a broken recipe JSON: the codec throws and M32 never stores it.
            throw new IllegalArgumentException("decode-failed:" + json);
        }
        if (json.contains("\"skip\":true")) {
            return Optional.empty(); // SKIP marker: conditions not met.
        }
        return Optional.of(new WithConditions<>("decoded:" + json));
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static void storeRaw(String key, Optional<WithConditions<String>> decoded) {
        RecipeMemoizationHelper.store(key, (Optional) decoded);
    }

    @SuppressWarnings("unchecked")
    private static Optional<WithConditions<String>> cachedValue(RecipeMemoizationHelper.Cached cached) {
        return (Optional<WithConditions<String>>) (Optional<?>) cached.decoded;
    }

    private static String memoKey(int index, Input input) {
        return RecipeMemoizationPolicy.recipeKey(
                GLOBAL, index, input.id,
                RecipeMemoizationPolicy.sha256Hex(List.of(input.json)));
    }

    /** Strict M32-shaped apply: cache hit reuses the value; miss decodes then stores. */
    private static Run runApply(List<Input> inputs) {
        Run run = new Run();
        for (int index = 0; index < inputs.size(); index++) {
            Input input = inputs.get(index);
            String key = memoKey(index, input);
            Optional<RecipeMemoizationHelper.Cached> hit = RecipeMemoizationHelper.lookup(key);
            Optional<WithConditions<String>> decoded = null;
            String error = null;
            if (hit.isPresent()) {
                decoded = cachedValue(hit.get());
            } else {
                run.decodes++;
                try {
                    decoded = decode(input.json);
                    storeRaw(key, decoded); // only a successful decode is stored
                } catch (RuntimeException failure) {
                    error = failure.getMessage();
                }
            }
            boolean skip = error == null && decoded.isEmpty();
            run.outputs.add(new Output(input.id, index, skip,
                    skip ? null : (error == null ? decoded.get().carrier() : null), error));
        }
        run.fingerprint = fingerprint(run.outputs);
        return run;
    }

    /** Reference with no cache involvement at all: every input freshly decoded, input order. */
    private static Run runFreshReference(List<Input> inputs) {
        Run run = new Run();
        for (int index = 0; index < inputs.size(); index++) {
            Input input = inputs.get(index);
            run.decodes++;
            Optional<WithConditions<String>> decoded = null;
            String error = null;
            try {
                decoded = decode(input.json);
            } catch (RuntimeException failure) {
                error = failure.getMessage();
            }
            boolean skip = error == null && decoded.isEmpty();
            run.outputs.add(new Output(input.id, index, skip,
                    skip ? null : (error == null ? decoded.get().carrier() : null), error));
        }
        run.fingerprint = fingerprint(run.outputs);
        return run;
    }

    private static String fingerprint(List<Output> outputs) {
        List<String> lines = new ArrayList<>(outputs.size());
        for (Output output : outputs) {
            String payload = output.error != null ? "<error:" + output.error + ">"
                    : output.skip ? "<skip>" : output.value;
            lines.add(output.id + "\0" + payload);
        }
        return RecipeMemoizationPolicy.sha256Hex(lines);
    }

    private static List<Input> sampleInputs(int count, long seed) {
        Random random = new Random(seed);
        List<Input> inputs = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            String json = "{\"type\":\"minecraft:shaped\",\"n\":" + i + "}";
            int roll = random.nextInt(13);
            if (roll == 0) {
                json = "{\"type\":\"minecraft:shaped\",\"fail\":true,\"n\":" + i + "}";
            } else if (roll == 1) {
                json = "{\"type\":\"minecraft:shaped\",\"skip\":true,\"n\":" + i + "}";
            }
            inputs.add(new Input("wave17:recipe_" + i, json));
        }
        return inputs;
    }

    private static int failingCount(List<Input> inputs) {
        int count = 0;
        for (Input input : inputs) {
            if (input.json().contains("\"fail\":true")) {
                count++;
            }
        }
        return count;
    }

    private static void assertIdentical(Run expected, Run actual, String context) {
        assertEquals(expected.outputs, actual.outputs, context + ": loaded set/order/values");
        assertEquals(expected.fingerprint, actual.fingerprint, context + ": collection fingerprint");
    }

    @Test
    void reclaimedEntriesRedecodeToIdenticalValuesAndFingerprint() {
        List<Input> inputs = sampleInputs(300, SEED);

        Run cold = runApply(inputs); // populates the memo
        Run retained = runApply(inputs); // every stored value must hit
        assertEquals(failingCount(inputs), retained.decodes,
                "a retained cache re-decodes only the always-failing recipes");
        assertIdentical(cold, retained, "retained");

        // Simulate GC reclaiming a deterministic subset under memory pressure.
        long reclaimedBefore = RecipeMemoizationHelper.getReclaimedCount();
        long redecodedBefore = RecipeMemoizationHelper.getRedecodedCount();
        int reclaimed = 0;
        for (int index = 0; index < inputs.size(); index++) {
            if (index % 3 == 0 && RecipeMemoizationHelper.reclaimForTest(memoKey(index, inputs.get(index)))) {
                reclaimed++;
            }
        }
        assertTrue(reclaimed > 0, "test must actually reclaim entries");
        Run afterReclaim = runApply(inputs);
        assertIdentical(cold, afterReclaim, "partially reclaimed");

        assertEquals(reclaimed, RecipeMemoizationHelper.getReclaimedCount() - reclaimedBefore,
                "every reclaimed value is observed exactly once");
        assertEquals(reclaimed, RecipeMemoizationHelper.getRedecodedCount() - redecodedBefore,
                "every observed reclaim forces exactly one fresh decode");
        // Broken JSONs are never stored, so they decode on every run; all other entries decode
        // only because they were reclaimed.
        assertEquals(retained.decodes + reclaimed, afterReclaim.decodes,
                "re-decode count must be exactly the reclaimed entries plus the always-failing ones");
    }

    @Test
    void reclaimedEntryIsNeverServedAsSkipOrFailure() {
        List<Input> inputs = sampleInputs(120, SEED ^ 0x55L);
        Run cold = runApply(inputs);

        for (int index = 0; index < inputs.size(); index++) {
            RecipeMemoizationHelper.reclaimForTest(memoKey(index, inputs.get(index)));
        }
        Run afterReclaim = runApply(inputs);

        assertIdentical(cold, afterReclaim, "fully reclaimed");
        assertEquals(inputs.size(), afterReclaim.decodes,
                "a reclaimed entry must always go through a fresh decode");
        for (int index = 0; index < inputs.size(); index++) {
            Input input = inputs.get(index);
            String key = memoKey(index, input);
            Optional<RecipeMemoizationHelper.Cached> stored =
                    RecipeMemoizationHelper.lookup(key);
            if (input.json().contains("\"fail\":true")) {
                assertTrue(stored.isEmpty(),
                        "a broken recipe JSON must never be stored, index=" + index);
            } else {
                assertTrue(stored.isPresent(), "re-decoded entry must be stored again");
                assertEquals(decode(input.json), cachedValue(stored.get()),
                        "re-decoded value must be identical, index=" + index);
            }
        }
        assertEquals(0L, RecipeMemoizationHelper.getClearsByReason().get("manualPurge"),
                "reclamation is not a clear");
        assertTrue(RecipeMemoizationHelper.status().contains("clears=0 "),
                "status must still report zero clears after reclaim-only activity");
    }

    @Test
    void evictionNeverChangesFinalLoadedSetOrOrder() {
        List<Input> inputs = sampleInputs(400, SEED ^ 0x77L);
        Run reference = runFreshReference(inputs);
        assertEquals(inputs.size(), reference.outputs.size());
        assertTrue(reference.outputs.stream().anyMatch(output -> output.error != null),
                "the fixture must exercise decode failures too");
        assertTrue(reference.outputs.stream().anyMatch(output -> output.skip),
                "the fixture must exercise the SKIP marker too");

        // 1) Cold cache.
        assertIdentical(reference, runApply(inputs), "cold");

        // 2) Fully retained cache.
        Run retained = runApply(inputs);
        assertEquals(failingCount(inputs), retained.decodes,
                "only unstoreable broken recipes decode again");
        assertIdentical(reference, retained, "retained");

        // 3) Full reclaim between applies (the memory-pressure scenario).
        for (int index = 0; index < inputs.size(); index++) {
            RecipeMemoizationHelper.reclaimForTest(memoKey(index, inputs.get(index)));
        }
        assertIdentical(reference, runApply(inputs), "after full reclaim");

        // 4) Whole-cache purge (existing clear path).
        RecipeMemoizationHelper.clearCache(RecipeMemoizationHelper.ClearReason.MANUAL_PURGE);
        assertIdentical(reference, runApply(inputs), "after purge");

        // 5) Random partial reclaims across repeated applies: order/set must never drift.
        Random random = new Random(SEED ^ 0x1234L);
        for (int iteration = 0; iteration < 25; iteration++) {
            for (int index = 0; index < inputs.size(); index++) {
                if (random.nextInt(4) == 0) {
                    RecipeMemoizationHelper.reclaimForTest(memoKey(index, inputs.get(index)));
                }
            }
            assertIdentical(reference, runApply(inputs), "partial reclaim iteration=" + iteration);
        }
    }

    @Test
    void everyClearReasonStillEmptiesReclaimedSlotsAndIsCounted() {
        for (RecipeMemoizationHelper.ClearReason reason : RecipeMemoizationHelper.ClearReason.values()) {
            String key = "wave17:clear:" + reason.label();
            RecipeMemoizationHelper.store(key, Optional.empty());
            assertTrue(RecipeMemoizationHelper.reclaimForTest(key),
                    "stored slot must be reclaimable, reason=" + reason.label());
            assertEquals(1, RecipeMemoizationHelper.clear(reason),
                    "the dead slot is still an entry to clear, reason=" + reason.label());
            assertTrue(RecipeMemoizationHelper.lookup(key).isEmpty(), reason.label());
            assertEquals(1L, RecipeMemoizationHelper.getClearsByReason().get(reason.label()), reason.label());
        }
        assertTrue(RecipeMemoizationHelper.status().contains("clearsByReason="),
                "Wave 13 labels must still be reported");
    }

    @Test
    void clearIsCountedSeparatelyFromReclamation() {
        String key = "wave17:clear-vs-reclaim";
        RecipeMemoizationHelper.store(key, Optional.empty());
        RecipeMemoizationHelper.reclaimForTest(key);
        assertTrue(RecipeMemoizationHelper.lookup(key).isEmpty(), "reclaimed lookup misses");
        assertEquals(1L, RecipeMemoizationHelper.getReclaimedCount());
        assertEquals(1L, RecipeMemoizationHelper.getRedecodedCount());

        RecipeMemoizationHelper.clearCache(RecipeMemoizationHelper.ClearReason.MANUAL_PURGE);
        RecipeMemoizationHelper.store(key, Optional.empty());
        assertEquals(1L, RecipeMemoizationHelper.getRedecodedCount(),
                "a normal store after a clear is not a re-decode");
        assertEquals(1L, RecipeMemoizationHelper.getClearsByReason().get("manualPurge"),
                "purge is attributed to its own clear reason");
        assertTrue(RecipeMemoizationHelper.status().contains("reclaimed=1"),
                RecipeMemoizationHelper.status());
    }

    @Test
    void capacityPrunesReclaimedSlotsWithoutChangingLiveResults() throws Exception {
        Field maxEntries = RecipeMemoizationHelper.class.getDeclaredField("maxEntries");
        maxEntries.setAccessible(true);
        Object previous = maxEntries.get(null);
        try {
            maxEntries.setInt(null, 3);
            for (int i = 0; i < 3; i++) {
                RecipeMemoizationHelper.store("wave17:cap:" + i, Optional.empty());
            }
            for (int i = 0; i < 3; i++) {
                RecipeMemoizationHelper.reclaimForTest("wave17:cap:" + i);
            }
            long reclaimedBefore = RecipeMemoizationHelper.getReclaimedCount();
            RecipeMemoizationHelper.store("wave17:cap:new", Optional.empty());
            assertTrue(RecipeMemoizationHelper.status().contains("cache=1/3"),
                    "dead slots must be pruned so the live cache can refill: "
                            + RecipeMemoizationHelper.status());
            assertEquals(3L, RecipeMemoizationHelper.getReclaimedCount() - reclaimedBefore,
                    "pruned dead slots are counted as reclaimed");
            assertTrue(RecipeMemoizationHelper.lookup("wave17:cap:new").isPresent());
        } finally {
            maxEntries.set(null, previous);
        }
    }

    @Test
    void pruneNeverDropsARestoredLiveEntry() throws Exception {
        Field maxEntries = RecipeMemoizationHelper.class.getDeclaredField("maxEntries");
        maxEntries.setAccessible(true);
        Object previous = maxEntries.get(null);
        try {
            maxEntries.setInt(null, 3);
            RecipeMemoizationHelper.store("wave17:stale:a", Optional.empty());
            RecipeMemoizationHelper.store("wave17:stale:b", Optional.empty());
            RecipeMemoizationHelper.store("wave17:stale:c", Optional.empty());
            // Reclaim a, then re-store it before any prune polls the queue: the old
            // reference is still enqueued while a fresh live reference owns the key.
            assertTrue(RecipeMemoizationHelper.reclaimForTest("wave17:stale:a"));
            assertTrue(RecipeMemoizationHelper.lookup("wave17:stale:a").isEmpty(),
                    "reclaimed lookup misses and drops the dead slot");
            RecipeMemoizationHelper.store("wave17:stale:a", Optional.empty());
            assertTrue(RecipeMemoizationHelper.lookup("wave17:stale:a").isPresent(),
                    "re-stored entry must be live again");
            long reclaimedBefore = RecipeMemoizationHelper.getReclaimedCount();
            // Filling the cache forces a prune; the stale queued reference must not
            // delete the live entry stored under the same key.
            RecipeMemoizationHelper.store("wave17:stale:d", Optional.empty());
            assertTrue(RecipeMemoizationHelper.lookup("wave17:stale:a").isPresent(),
                    "prune must never drop a live entry re-stored under a reclaimed key");
            assertTrue(RecipeMemoizationHelper.lookup("wave17:stale:d").isEmpty(),
                    "the cache is full, so the new key is still refused");
            assertEquals(reclaimedBefore, RecipeMemoizationHelper.getReclaimedCount(),
                    "the stale queued reference must not be counted as a fresh reclaim");
        } finally {
            maxEntries.set(null, previous);
        }
    }

    @Test
    void statusExposesRetentionCountersOnOneLine() {
        String status = RecipeMemoizationHelper.status();
        assertTrue(status.contains("reclaimed="), status);
        assertTrue(status.contains("redecoded="), status);
        assertTrue(status.contains(" live="), status);
        assertTrue(status.contains("clearsByReason="), status);
        assertFalse(status.contains("\n"), "status must stay a single line");
    }
}
