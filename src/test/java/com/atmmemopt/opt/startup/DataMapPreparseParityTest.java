package com.atmmemopt.opt.startup;

import com.google.gson.JsonElement;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.mojang.serialization.Codec;
import com.mojang.serialization.JsonOps;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.common.conditions.ConditionalOps;
import net.neoforged.neoforge.common.conditions.ICondition;
import net.neoforged.neoforge.registries.datamaps.DataMapFile;
import net.neoforged.neoforge.registries.datamaps.DataMapType;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Module 46 parity: the pre-parse path must produce exactly the same per-resource values and
 * errors as the sequential vanilla {@code readData} body, and a unit containing any error must
 * be replayed through the stock sequential code path (never filtered).
 */
class DataMapPreparseParityTest {

    private enum Kind {VALUE, CONDITION_SKIP, MALFORMED}

    /** One simulated data-map resource file. */
    private static final class Case {
        final Kind kind;
        final String value;
        final RuntimeException failure;

        Case(Kind kind, String value, RuntimeException failure) {
            this.kind = kind;
            this.value = value;
            this.failure = failure;
        }

        Callable<Optional<String>> parser() {
            return switch (kind) {
                case VALUE -> () -> Optional.of(value);
                case CONDITION_SKIP -> Optional::empty;
                case MALFORMED -> () -> {
                    throw failure;
                };
            };
        }
    }

    private static final class Unit {
        final String name;
        final List<Case> files;

        Unit(String name, List<Case> files) {
            this.name = name;
            this.files = files;
        }
    }

    /** Mirrors vanilla readData: parse each file, collect successes, log/skip Exceptions. */
    private static final class SequentialResult {
        final List<Optional<String>> values = new ArrayList<>();
        final List<Throwable> errors = new ArrayList<>();
    }

    private static SequentialResult sequentialUnit(Unit unit) {
        SequentialResult result = new SequentialResult();
        for (Case file : unit.files) {
            try {
                result.values.add(file.parser().call());
            } catch (Exception e) {
                // Vanilla catch (Exception) -> LOGGER.error + skip this resource.
                result.errors.add(e);
            }
        }
        return result;
    }

    /** Mirrors the mixin: cache only all-success units, otherwise run stock readData. */
    private static SequentialResult optimizedUnit(Unit unit, DataMapPreparseSession session,
                                                  List<DataMapPreparseHelper.Input<Optional<String>>> flat) {
        int start = flat.size();
        for (Case file : unit.files) {
            flat.add(new DataMapPreparseHelper.Input<>(unit.name, file.parser()));
        }
        List<Object> identityResources = new ArrayList<>(unit.files.size());
        for (int i = 0; i < unit.files.size(); i++) {
            identityResources.add(new Object());
        }
        DataMapPreparseHelper.Batch<Optional<String>> batch =
                DataMapPreparseHelper.parseAll(flat, true);
        boolean allOk = true;
        List<Optional<String>> parsed = new ArrayList<>(unit.files.size());
        for (int i = 0; i < unit.files.size(); i++) {
            DataMapPreparseHelper.Outcome<Optional<String>> outcome = batch.outcomes.get(start + i);
            if (outcome.error != null) {
                allOk = false;
                break;
            }
            parsed.add(outcome.value);
        }
        if (!allOk) {
            // Exact fail-closed path: run the original sequential reader for the whole unit.
            return sequentialUnit(unit);
        }
        assertTrue(session.register("registry", unit.name, identityResources, parsed));
        @SuppressWarnings("unchecked")
        List<Optional<String>> replay = (List<Optional<String>>) (List<?>)
                session.findReplay("registry", unit.name, identityResources);
        assertNotNull(replay, "identity-matched unit must replay");
        SequentialResult result = new SequentialResult();
        result.values.addAll(replay);
        return result;
    }

    private static void assertParity(SequentialResult expected, SequentialResult actual, String context) {
        assertEquals(expected.values.size(), actual.values.size(), context + ": value count");
        for (int i = 0; i < expected.values.size(); i++) {
            assertEquals(expected.values.get(i), actual.values.get(i), context + ": value " + i);
        }
        assertEquals(expected.errors.size(), actual.errors.size(), context + ": error count");
        for (int i = 0; i < expected.errors.size(); i++) {
            Throwable want = expected.errors.get(i);
            Throwable got = actual.errors.get(i);
            assertSame(want, got, context + ": error identity at " + i);
        }
    }

    @Test
    void onAndOffProduceIdenticalValuesAndErrorsIncludingMalformedAndConditionGated() {
        DataMapPreparseHelper.resetDiag();
        List<Case> cases = List.of(
                new Case(Kind.VALUE, "plain", null),
                new Case(Kind.CONDITION_SKIP, null, null),
                new Case(Kind.MALFORMED, null, new JsonParseException("bad json A")),
                new Case(Kind.VALUE, "after-error", null),
                new Case(Kind.VALUE, "duplicate", null),
                new Case(Kind.VALUE, "duplicate", null),
                new Case(Kind.MALFORMED, null, new JsonParseException("bad json B")),
                new Case(Kind.CONDITION_SKIP, null, null));
        List<DataMapPreparseHelper.Input<Optional<String>>> inputs = new ArrayList<>();
        for (int i = 0; i < cases.size(); i++) {
            inputs.add(new DataMapPreparseHelper.Input<>("file-" + i, cases.get(i).parser()));
        }
        DataMapPreparseHelper.Batch<Optional<String>> off =
                DataMapPreparseHelper.parseAll(inputs, false);
        long workerTasksAfterOff = DataMapPreparseHelper.getWorkerTasks();
        DataMapPreparseHelper.Batch<Optional<String>> on =
                DataMapPreparseHelper.parseAll(inputs, true);

        assertFalse(off.interrupted);
        assertFalse(on.interrupted);
        assertEquals(inputs.size(), off.outcomes.size());
        assertEquals(inputs.size(), on.outcomes.size());
        for (int i = 0; i < inputs.size(); i++) {
            DataMapPreparseHelper.Outcome<Optional<String>> expected = off.outcomes.get(i);
            DataMapPreparseHelper.Outcome<Optional<String>> actual = on.outcomes.get(i);
            assertEquals(expected.value, actual.value, "value at " + i);
            if (expected.error == null) {
                assertNull(actual.error, "unexpected error at " + i);
            } else {
                assertNotNull(actual.error, "missing error at " + i);
                assertEquals(expected.error.getClass(), actual.error.getClass(), "error type at " + i);
                assertEquals(expected.error.getMessage(), actual.error.getMessage(), "error message at " + i);
            }
            assertFalse(expected.parallelAttempted, "OFF must run on the caller");
            assertTrue(actual.parallelAttempted, "ON must run on a worker");
        }
        assertTrue(DataMapPreparseHelper.getPreparsedFiles() >= 5,
                "successfully pre-parsed values (including condition skips) must be counted");
        assertTrue(DataMapPreparseHelper.getWorkerTasks() > workerTasksAfterOff,
                "ON must submit worker tasks");
    }

    @Test
    void malformedUnitFallsBackToExactSequentialReadDataAndIsNeverFiltered() {
        Unit good = new Unit("good", List.of(
                new Case(Kind.VALUE, "one", null),
                new Case(Kind.CONDITION_SKIP, null, null),
                new Case(Kind.VALUE, "two", null)));
        Unit bad = new Unit("bad", List.of(
                new Case(Kind.VALUE, "kept-before-error", null),
                new Case(Kind.MALFORMED, null, new JsonParseException("bad json")),
                new Case(Kind.VALUE, "kept-after-error", null)));

        DataMapPreparseSession session = new DataMapPreparseSession();
        List<DataMapPreparseHelper.Input<Optional<String>>> flat = new ArrayList<>();
        SequentialResult goodOptimized = optimizedUnit(good, session, flat);
        SequentialResult badOptimized = optimizedUnit(bad, session, flat);

        assertParity(sequentialUnit(good), goodOptimized, "good unit");
        assertParity(sequentialUnit(bad), badOptimized, "bad unit");
        assertTrue(session.findReplay("registry", "good", List.of()) == null,
                "lookup must require the exact resource list size/content");
        // Condition-gated entries remain in the replayed list: they are values, not a filter.
        assertEquals(Optional.empty(), goodOptimized.values.get(1));
    }

    @Test
    void flagOffPathStartsNoWorkersAndRunsOnTheCallerThread() {
        DataMapPreparseHelper.resetDiag();
        List<DataMapPreparseHelper.Input<Optional<String>>> inputs = new ArrayList<>();
        for (int i = 0; i < 1000; i++) {
            int index = i;
            inputs.add(new DataMapPreparseHelper.Input<>("f" + i, () -> Optional.of("v" + index)));
        }
        DataMapPreparseHelper.Batch<Optional<String>> batch =
                DataMapPreparseHelper.parseAll(inputs, false);
        assertEquals(0L, DataMapPreparseHelper.getWorkerTasks(),
                "flag-off/sequential path must not submit any worker task");
        assertEquals(0L, DataMapPreparseHelper.getPreparsedFiles(),
                "sequential path must not claim pre-parsed work");
        assertEquals(inputs.size(), batch.outcomes.size());
        for (int i = 0; i < inputs.size(); i++) {
            assertFalse(batch.outcomes.get(i).parallelAttempted);
            assertEquals(Optional.of("v" + i), batch.outcomes.get(i).value);
        }
    }

    @Test
    void realDataMapFileCodecParityIncludingMalformedJson() throws Exception {
        ResourceKey<Registry<Integer>> registryKey =
                ResourceKey.createRegistryKey(ResourceLocation.fromNamespaceAndPath("wave15", "test_registry"));
        DataMapType<Integer, Integer> type = DataMapType.builder(
                ResourceLocation.fromNamespaceAndPath("wave15", "test_map"), registryKey, Codec.INT).build();
        Codec<DataMapFile<Integer, Integer>> codec = DataMapFile.codec(registryKey, type);
        ConditionalOps<JsonElement> ops = new ConditionalOps<>(
                RegistryAccess.EMPTY.createSerializationContext(JsonOps.INSTANCE),
                ICondition.IContext.EMPTY);

        String okJson = "{\"replace\":false,\"values\":{"
                + "\"wave15:one\":5,\"wave15:two\":{\"value\":7,\"replace\":true}},"
                + "\"remove\":[\"wave15:one\"]}";
        String badJson = "{\"values\":{";
        List<DataMapPreparseHelper.Input<DataMapFile<Integer, Integer>>> inputs = List.of(
                new DataMapPreparseHelper.Input<>("ok", () -> {
                    JsonElement json = JsonParser.parseString(okJson);
                    return codec.decode(ops, json).getOrThrow().getFirst();
                }),
                new DataMapPreparseHelper.Input<>("bad", () -> {
                    JsonElement json = JsonParser.parseString(badJson);
                    return codec.decode(ops, json).getOrThrow().getFirst();
                }));

        DataMapPreparseHelper.Batch<DataMapFile<Integer, Integer>> off =
                DataMapPreparseHelper.parseAll(inputs, false);
        DataMapPreparseHelper.Batch<DataMapFile<Integer, Integer>> on =
                DataMapPreparseHelper.parseAll(inputs, true);
        assertEquals(inputs.size(), off.outcomes.size());
        assertEquals(inputs.size(), on.outcomes.size());

        DataMapFile<Integer, Integer> offFile = off.outcomes.get(0).value;
        DataMapFile<Integer, Integer> onFile = on.outcomes.get(0).value;
        assertNotNull(offFile);
        assertNotNull(onFile);
        assertEquals(offFile.replace(), onFile.replace());
        assertEquals(offFile.values(), onFile.values());
        assertEquals(offFile.removals(), onFile.removals());
        assertEquals(2, onFile.values().size());
        assertEquals(1, onFile.removals().size());

        assertNull(off.outcomes.get(0).error);
        assertNull(on.outcomes.get(0).error);
        assertNotNull(off.outcomes.get(1).error, "malformed JSON must produce a vanilla error");
        assertNotNull(on.outcomes.get(1).error, "worker must capture the same malformed-JSON error");
        assertEquals(off.outcomes.get(1).error.getClass(), on.outcomes.get(1).error.getClass());
    }

    @Test
    void guardContextFailsClosedOnAnyTagConditionAccess() {
        // The shared ConditionContext must never be warmed during prepare (stale TagManager
        // result); workers get a guard that makes tag conditions fail closed to the
        // sequential vanilla readData.
        assertThrows(UnsupportedOperationException.class,
                () -> DataMapPreparseGuardContext.INSTANCE.getAllTags(null));
    }

    @Test
    void interruptionAbortsPreparseAndLeavesFlagClearForTheCaller() {
        DataMapPreparseHelper.resetDiag();
        AtomicInteger calls = new AtomicInteger();
        java.util.concurrent.CountDownLatch blocker = new java.util.concurrent.CountDownLatch(1);
        List<DataMapPreparseHelper.Input<Optional<String>>> inputs = new ArrayList<>();
        for (int i = 0; i < 512; i++) {
            inputs.add(new DataMapPreparseHelper.Input<>("i" + i, () -> {
                calls.incrementAndGet();
                blocker.await();
                return Optional.of("v");
            }));
        }
        try {
            Thread.currentThread().interrupt();
            DataMapPreparseHelper.Batch<Optional<String>> batch =
                    DataMapPreparseHelper.parseAll(inputs, true);
            assertTrue(batch.interrupted, "an already-interrupted caller aborts the batch");
            assertEquals(inputs.size(), batch.outcomes.size(),
                    "outcomes stay aligned with inputs even when interrupted");
            assertFalse(Thread.currentThread().isInterrupted(),
                    "the flag is left clear so the caller's vanilla load can finish");
        } finally {
            // Never leave a blocker-blocked chunk occupying the shared pool after this test.
            blocker.countDown();
            Thread.interrupted();
        }
    }

    @Test
    void containsConditionsKeyDetectsTopLevelAndNestedConditions() {
        JsonElement plain = JsonParser.parseString(
                "{\"replace\":false,\"values\":{\"a:b\":1},\"remove\":[\"a:c\"]}");
        JsonElement topLevel = JsonParser.parseString(
                "{\"neoforge:conditions\":[{\"type\":\"neoforge:mod_loaded\",\"modid\":\"foo\"}],\"values\":{}}");
        JsonElement nestedValue = JsonParser.parseString(
                "{\"values\":{\"a:b\":{\"neoforge:conditions\":[{\"type\":\"neoforge:false\"}],\"value\":1}}}");
        JsonElement nestedRemove = JsonParser.parseString(
                "{\"remove\":[{\"neoforge:conditions\":[{\"type\":\"neoforge:true\"}],\"value\":\"a:b\"}]}");

        assertFalse(DataMapPreparseHelper.containsConditionsKey(null));
        assertFalse(DataMapPreparseHelper.containsConditionsKey(plain));
        assertTrue(DataMapPreparseHelper.containsConditionsKey(topLevel));
        assertTrue(DataMapPreparseHelper.containsConditionsKey(nestedValue));
        assertTrue(DataMapPreparseHelper.containsConditionsKey(nestedRemove));
    }

    @Test
    void conditionBearingUnitFailsClosedWithoutCallingCodecAndIncrementsCounter() {
        DataMapPreparseHelper.resetDiag();
        AtomicInteger codecCallsOnWorker = new AtomicInteger();
        String condJson = "{\"neoforge:conditions\":[{\"type\":\"neoforge:mod_loaded\",\"modid\":\"example\"}],\"values\":{}}";

        List<DataMapPreparseHelper.Input<String>> inputs = List.of(
                new DataMapPreparseHelper.Input<>("cond", () -> {
                    JsonElement json = JsonParser.parseString(condJson);
                    if (DataMapPreparseHelper.containsConditionsKey(json)) {
                        throw DataMapPreparseHelper.ConditionFallbackException.INSTANCE;
                    }
                    codecCallsOnWorker.incrementAndGet();
                    return "should-not-decode";
                }));

        DataMapPreparseHelper.Batch<String> batch = DataMapPreparseHelper.parseAll(inputs, true);
        assertFalse(batch.interrupted);
        assertEquals(1, batch.outcomes.size());
        assertEquals(0, codecCallsOnWorker.get(),
                "condition-bearing JSON must never invoke codec.decode on a worker");
        assertSame(DataMapPreparseHelper.ConditionFallbackException.INSTANCE, batch.outcomes.get(0).error);

        DataMapPreparseHelper.recordConditionFallback();
        assertEquals(1L, DataMapPreparseHelper.getConditionFallbacks());
    }

    @Test
    void emptyInputsProduceEmptyBatchWithoutSubmittingWorkers() {
        DataMapPreparseHelper.resetDiag();
        DataMapPreparseHelper.Batch<String> empty = DataMapPreparseHelper.parseAll(List.of(), true);
        DataMapPreparseHelper.Batch<String> nullBatch = DataMapPreparseHelper.parseAll(null, true);

        assertFalse(empty.interrupted);
        assertTrue(empty.outcomes.isEmpty());
        assertFalse(nullBatch.interrupted);
        assertTrue(nullBatch.outcomes.isEmpty());
        assertEquals(0L, DataMapPreparseHelper.getWorkerTasks(),
                "empty inputs must not submit any worker task");
    }

    @Test
    void workerExceptionAndErrorAreCapturedFailClosedWithoutPartialAdoption() {
        DataMapPreparseHelper.resetDiag();
        RuntimeException injected = new IllegalStateException("injected worker failure");
        AssertionError injectedError = new AssertionError("injected worker error");

        List<DataMapPreparseHelper.Input<String>> inputs = List.of(
                new DataMapPreparseHelper.Input<>("ok", () -> "valid"),
                new DataMapPreparseHelper.Input<>("null-value", () -> null),
                new DataMapPreparseHelper.Input<>("runtime-ex", () -> {
                    throw injected;
                }),
                new DataMapPreparseHelper.Input<>("jvm-error", () -> {
                    throw injectedError;
                }));

        DataMapPreparseHelper.Batch<String> batch = DataMapPreparseHelper.parseAll(inputs, true);
        assertFalse(batch.interrupted);
        assertEquals(4, batch.outcomes.size());
        assertEquals("valid", batch.outcomes.get(0).value);
        assertNull(batch.outcomes.get(0).error);
        assertNull(batch.outcomes.get(1).value);
        assertNull(batch.outcomes.get(1).error);
        assertSame(injected, batch.outcomes.get(2).error);
        assertSame(injectedError, batch.outcomes.get(3).error);
    }
}
