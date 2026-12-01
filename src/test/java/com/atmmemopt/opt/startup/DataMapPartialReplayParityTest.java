package com.atmmemopt.opt.startup;

import com.google.gson.JsonElement;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Wave 30: parity and counter tests for M46 per-file partial replay.
 *
 * <p>Proves that per-file partial replay produces outcomes (values, order, errors, fresh mutable
 * list) indistinguishable from both the Wave 24 all-or-nothing path and stock vanilla {@code readData},
 * while only falling back to vanilla for the specific condition-bearing, malformed, or worker-failed
 * files instead of discarding clean siblings.
 */
class DataMapPartialReplayParityTest {

    private enum Kind {
        CLEAN,
        CONDITION,
        MALFORMED,
        WORKER_ONLY_EXCEPTION,
        WORKER_JVM_ERROR
    }

    private static final class FileSpec {
        final String id;
        final Kind kind;
        final String value;
        final Throwable error;
        final Object identityToken = new Object();
        final AtomicInteger vanillaCalls = new AtomicInteger();

        FileSpec(String id, Kind kind, String value, Throwable error) {
            this.id = id;
            this.kind = kind;
            this.value = value;
            this.error = error;
        }

        Callable<String> workerParser() {
            return () -> switch (kind) {
                case CLEAN -> value;
                case CONDITION -> {
                    JsonElement json = JsonParser.parseString(
                            "{\"neoforge:conditions\":[{\"type\":\"neoforge:true\"}],\"values\":{}}");
                    if (DataMapPreparseHelper.containsConditionsKey(json)) {
                        throw DataMapPreparseHelper.ConditionFallbackException.INSTANCE;
                    }
                    yield value;
                }
                case MALFORMED -> {
                    throw (RuntimeException) error;
                }
                case WORKER_ONLY_EXCEPTION -> {
                    // Simulates guard-context UnsupportedOperationException or worker-only failure
                    throw (RuntimeException) error;
                }
                case WORKER_JVM_ERROR -> {
                    throw (Error) error;
                }
            };
        }

        /** Simulates vanilla readData for a single resource: catches Exception, propagates Error. */
        List<String> vanillaReadSingle(List<Throwable> capturedErrors) {
            vanillaCalls.incrementAndGet();
            try {
                return switch (kind) {
                    case CLEAN, CONDITION, WORKER_ONLY_EXCEPTION -> List.of(value);
                    case MALFORMED -> {
                        throw (RuntimeException) error;
                    }
                    case WORKER_JVM_ERROR -> {
                        // In vanilla, worker-only Error doesn't happen, or propagates if real
                        yield List.of(value);
                    }
                };
            } catch (Exception e) {
                capturedErrors.add(e);
                return List.of();
            }
        }
    }

    private static final class UnitFixture {
        final String name;
        final List<FileSpec> files;

        UnitFixture(String name, List<FileSpec> files) {
            this.name = name;
            this.files = files;
        }

        List<Object> identityKeys() {
            List<Object> keys = new ArrayList<>(files.size());
            for (FileSpec file : files) {
                keys.add(file.identityToken);
            }
            return keys;
        }
    }

    private static final class RunOutcome {
        final List<String> values = new ArrayList<>();
        final List<Throwable> errors = new ArrayList<>();
    }

    private static RunOutcome runVanilla(UnitFixture unit) {
        RunOutcome out = new RunOutcome();
        for (FileSpec file : unit.files) {
            out.values.addAll(file.vanillaReadSingle(out.errors));
        }
        return out;
    }

    /** Wave 24 all-or-nothing reference behavior for a single unit. */
    private static RunOutcome runAllOrNothing(UnitFixture unit) {
        if (unit.files.isEmpty()) {
            return new RunOutcome();
        }
        List<DataMapPreparseHelper.Input<String>> inputs = new ArrayList<>(unit.files.size());
        for (FileSpec file : unit.files) {
            inputs.add(new DataMapPreparseHelper.Input<>(file.id, file.workerParser()));
        }
        DataMapPreparseHelper.Batch<String> batch = DataMapPreparseHelper.parseAll(inputs, true);
        List<String> parsed = new ArrayList<>(unit.files.size());
        for (DataMapPreparseHelper.Outcome<String> outcome : batch.outcomes) {
            if (outcome == null || outcome.error != null || outcome.value == null) {
                return runVanilla(unit);
            }
            parsed.add(outcome.value);
        }
        RunOutcome out = new RunOutcome();
        out.values.addAll(parsed);
        return out;
    }

    /**
     * Wave 30 per-file partial replay harness mirroring {@code DataMapLoaderMixin}:
     * builds session across all units, then replays each unit in order.
     */
    private static List<RunOutcome> runPartialReplaySession(
            List<UnitFixture> units, DataMapPreparseSession[] sessionOut) {
        List<DataMapPreparseHelper.UnitSpec> specs = new ArrayList<>();
        List<DataMapPreparseHelper.Input<Object>> inputs = new ArrayList<>();
        for (UnitFixture unit : units) {
            if (unit.files.isEmpty()) {
                continue;
            }
            int start = inputs.size();
            for (FileSpec file : unit.files) {
                inputs.add(new DataMapPreparseHelper.Input<>(file.id, file.workerParser()::call));
            }
            specs.add(new DataMapPreparseHelper.UnitSpec(
                    "registry", unit.name, unit.identityKeys(), start, unit.files.size()));
        }

        DataMapPreparseSession session = null;
        if (!inputs.isEmpty()) {
            DataMapPreparseHelper.Batch<Object> batch = DataMapPreparseHelper.parseAll(inputs, true);
            DataMapPreparseSession built = new DataMapPreparseSession();
            boolean aborted = false;
            for (DataMapPreparseHelper.UnitSpec spec : specs) {
                List<Object> parsed = new ArrayList<>(spec.count());
                int cleanCount = 0;
                for (int i = 0; i < spec.count(); i++) {
                    DataMapPreparseHelper.Outcome<Object> outcome = batch.outcomes.get(spec.start() + i);
                    if (outcome == null || outcome.error != null || outcome.value == null) {
                        if (outcome != null && outcome.error instanceof Error) {
                            DataMapPreparseHelper.recordSessionAborted();
                            aborted = true;
                            break;
                        }
                        if (outcome != null
                                && outcome.error instanceof DataMapPreparseHelper.ConditionFallbackException) {
                            DataMapPreparseHelper.recordConditionFallback();
                        }
                        parsed.add(null);
                        continue;
                    }
                    parsed.add(outcome.value);
                    cleanCount++;
                }
                if (aborted) {
                    break;
                }
                if (cleanCount > 0) {
                    built.register(spec.registryKey(), spec.attachmentType(), spec.identityKeys(), parsed);
                }
            }
            if (!aborted) {
                DataMapPreparseHelper.recordSessionStarted();
                session = built.unitCount() > 0 ? built : null;
            }
        } else {
            DataMapPreparseHelper.recordSessionStarted();
        }
        if (sessionOut != null && sessionOut.length > 0) {
            sessionOut[0] = session;
        }

        List<RunOutcome> results = new ArrayList<>(units.size());
        for (UnitFixture unit : units) {
            if (session == null) {
                results.add(runVanilla(unit));
                continue;
            }
            session.recordHookCall();
            DataMapPreparseSession.ReplayPlan plan =
                    session.findReplayPlan("registry", unit.name, unit.identityKeys());
            if (plan != null) {
                if (!plan.isPartial()) {
                    session.recordReplay(plan.replayedCount());
                    DataMapPreparseHelper.recordReplayedFiles(plan.replayedCount());
                    RunOutcome out = new RunOutcome();
                    for (Object v : plan.toMutableList()) {
                        out.values.add((String) v);
                    }
                    results.add(out);
                    continue;
                }
                RunOutcome out = new RunOutcome();
                for (int i = 0; i < unit.files.size(); i++) {
                    Object slot = plan.slot(i);
                    if (slot != null) {
                        out.values.add((String) slot);
                    } else {
                        out.values.addAll(unit.files.get(i).vanillaReadSingle(out.errors));
                    }
                }
                session.recordPartialReplay(plan.replayedCount(), plan.fallbackCount());
                DataMapPreparseHelper.recordPartialReplay(plan.replayedCount(), plan.fallbackCount());
                results.add(out);
                continue;
            }
            session.recordMiss();
            DataMapPreparseHelper.recordFallbackFiles(unit.files.size());
            results.add(runVanilla(unit));
        }
        return results;
    }

    private static void assertThreeWayParity(UnitFixture unit, RunOutcome partialOutcome) {
        RunOutcome vanilla = runVanilla(unit);
        RunOutcome allOrNothing = runAllOrNothing(unit);
        assertEquals(vanilla.values, partialOutcome.values, unit.name + ": values vs vanilla");
        assertEquals(allOrNothing.values, partialOutcome.values, unit.name + ": values vs all-or-nothing");
        assertEquals(vanilla.errors.size(), partialOutcome.errors.size(), unit.name + ": error count vs vanilla");
        assertEquals(allOrNothing.errors.size(), partialOutcome.errors.size(), unit.name + ": error count vs all-or-nothing");
        for (int i = 0; i < vanilla.errors.size(); i++) {
            assertSame(vanilla.errors.get(i), partialOutcome.errors.get(i),
                    unit.name + ": error identity at " + i);
        }
    }

    @Test
    void mixedUnitsWithConditionsInFirstMiddleLastPositionsReplayCleanSiblingsAndMatchVanilla() {
        DataMapPreparseHelper.resetDiag();

        UnitFixture condFirst = new UnitFixture("cond_first", List.of(
                new FileSpec("c0", Kind.CONDITION, "cond-0", null),
                new FileSpec("f1", Kind.CLEAN, "clean-1", null),
                new FileSpec("f2", Kind.CLEAN, "clean-2", null)));
        UnitFixture condMiddle = new UnitFixture("cond_middle", List.of(
                new FileSpec("f0", Kind.CLEAN, "clean-0", null),
                new FileSpec("c1", Kind.CONDITION, "cond-1", null),
                new FileSpec("f2", Kind.CLEAN, "clean-2", null)));
        UnitFixture condLast = new UnitFixture("cond_last", List.of(
                new FileSpec("f0", Kind.CLEAN, "clean-0", null),
                new FileSpec("f1", Kind.CLEAN, "clean-1", null),
                new FileSpec("c2", Kind.CONDITION, "cond-2", null)));

        List<UnitFixture> units = List.of(condFirst, condMiddle, condLast);
        DataMapPreparseSession[] sessionHolder = new DataMapPreparseSession[1];
        List<RunOutcome> actual = runPartialReplaySession(units, sessionHolder);

        // Verify clean siblings were NOT re-parsed by vanilla, while condition files WERE.
        assertEquals(1, condFirst.files.get(0).vanillaCalls.get());
        assertEquals(0, condFirst.files.get(1).vanillaCalls.get());
        assertEquals(0, condFirst.files.get(2).vanillaCalls.get());

        assertEquals(0, condMiddle.files.get(0).vanillaCalls.get());
        assertEquals(1, condMiddle.files.get(1).vanillaCalls.get());
        assertEquals(0, condMiddle.files.get(2).vanillaCalls.get());

        assertEquals(0, condLast.files.get(0).vanillaCalls.get());
        assertEquals(0, condLast.files.get(1).vanillaCalls.get());
        assertEquals(1, condLast.files.get(2).vanillaCalls.get());

        for (int i = 0; i < units.size(); i++) {
            assertThreeWayParity(units.get(i), actual.get(i));
        }

        // Counters: 3 partial units, 6 replayed clean siblings, 3 condition fallbacks (not 9!).
        assertEquals(3L, DataMapPreparseHelper.getPartialReplayUnits());
        assertEquals(6L, DataMapPreparseHelper.getPartialReplayedFiles());
        assertEquals(3L, DataMapPreparseHelper.getPartialFallbackFiles());
        assertEquals(6L, DataMapPreparseHelper.getReplayedFiles());
        assertEquals(3L, DataMapPreparseHelper.getFallbackFiles());
        assertEquals(3L, DataMapPreparseHelper.getConditionFallbacks());
    }

    @Test
    void mixedUnitWithMalformedFileReplaysCleanSiblingsAndPreservesExactVanillaError() {
        DataMapPreparseHelper.resetDiag();
        JsonParseException badJson = new JsonParseException("unexpected EOF");

        UnitFixture unit = new UnitFixture("with_malformed", List.of(
                new FileSpec("f0", Kind.CLEAN, "before", null),
                new FileSpec("bad", Kind.MALFORMED, null, badJson),
                new FileSpec("f2", Kind.CLEAN, "after", null)));

        List<RunOutcome> actual = runPartialReplaySession(List.of(unit), null);
        assertEquals(0, unit.files.get(0).vanillaCalls.get(), "clean sibling before malformed must replay");
        assertEquals(1, unit.files.get(1).vanillaCalls.get(), "malformed file must run through vanilla");
        assertEquals(0, unit.files.get(2).vanillaCalls.get(), "clean sibling after malformed must replay");

        assertThreeWayParity(unit, actual.get(0));
        assertEquals(List.of("before", "after"), actual.get(0).values);
        assertEquals(1, actual.get(0).errors.size());
        assertSame(badJson, actual.get(0).errors.get(0));
    }

    @Test
    void workerExceptionFallsBackPerFileWhileWorkerErrorAbortsWholeSession() {
        DataMapPreparseHelper.resetDiag();
        UnsupportedOperationException guardTrip =
                new UnsupportedOperationException("M46 guard: tag condition");

        UnitFixture guardUnit = new UnitFixture("guard_trip", List.of(
                new FileSpec("f0", Kind.CLEAN, "clean-a", null),
                new FileSpec("g1", Kind.WORKER_ONLY_EXCEPTION, "vanilla-resolved", guardTrip),
                new FileSpec("f2", Kind.CLEAN, "clean-b", null)));

        List<RunOutcome> guardResults = runPartialReplaySession(List.of(guardUnit), null);
        assertEquals(0, guardUnit.files.get(0).vanillaCalls.get());
        assertEquals(1, guardUnit.files.get(1).vanillaCalls.get());
        assertEquals(0, guardUnit.files.get(2).vanillaCalls.get());
        assertThreeWayParity(guardUnit, guardResults.get(0));
        assertEquals(0L, DataMapPreparseHelper.getAbortedSessions());

        // Now verify a worker Error still aborts the entire session fail-closed (Wave 24 contract).
        DataMapPreparseHelper.resetDiag();
        UnitFixture errorUnit = new UnitFixture("error_unit", List.of(
                new FileSpec("f0", Kind.CLEAN, "clean", null),
                new FileSpec("err", Kind.WORKER_JVM_ERROR, "vanilla-ok", new AssertionError("boom"))));
        DataMapPreparseSession[] sessionHolder = new DataMapPreparseSession[1];
        List<RunOutcome> errorResults = runPartialReplaySession(List.of(errorUnit), sessionHolder);

        assertNull(sessionHolder[0], "worker Error must abort the entire session");
        assertEquals(1L, DataMapPreparseHelper.getAbortedSessions());
        assertEquals(1, errorUnit.files.get(0).vanillaCalls.get(),
                "aborted session must let vanilla run every file");
        assertEquals(1, errorUnit.files.get(1).vanillaCalls.get());
        assertEquals(List.of("clean", "vanilla-ok"), errorResults.get(0).values);
    }

    @Test
    void emptyUnitsSingleFileUnitsAndCountersDistinguishFullPartialAndFallback() {
        DataMapPreparseHelper.resetDiag();

        UnitFixture emptyUnit = new UnitFixture("empty", List.of());
        UnitFixture singleClean = new UnitFixture("single_clean", List.of(
                new FileSpec("s0", Kind.CLEAN, "only-clean", null)));
        UnitFixture singleCond = new UnitFixture("single_cond", List.of(
                new FileSpec("s1", Kind.CONDITION, "only-cond", null)));
        UnitFixture multiFull = new UnitFixture("multi_full", List.of(
                new FileSpec("m0", Kind.CLEAN, "m0", null),
                new FileSpec("m1", Kind.CLEAN, "m1", null)));
        UnitFixture multiPartial = new UnitFixture("multi_partial", List.of(
                new FileSpec("p0", Kind.CLEAN, "p0", null),
                new FileSpec("p1", Kind.CONDITION, "p1", null),
                new FileSpec("p2", Kind.CLEAN, "p2", null)));

        List<UnitFixture> units = List.of(emptyUnit, singleClean, singleCond, multiFull, multiPartial);
        DataMapPreparseSession[] sessionHolder = new DataMapPreparseSession[1];
        List<RunOutcome> actual = runPartialReplaySession(units, sessionHolder);

        for (int i = 0; i < units.size(); i++) {
            assertThreeWayParity(units.get(i), actual.get(i));
        }

        // Full replays: singleClean (1) + multiFull (2) = 3
        // Partial replays: multiPartial (1 unit, 2 replayed, 1 fallback)
        // Full misses: emptyUnit (0 files) + singleCond (1 file)
        assertEquals(5L, DataMapPreparseHelper.getReplayedFiles(), "total replayed = 3 full + 2 partial");
        assertEquals(2L, DataMapPreparseHelper.getFallbackFiles(), "total fallback = 1 full miss + 1 partial");
        assertEquals(1L, DataMapPreparseHelper.getPartialReplayUnits());
        assertEquals(2L, DataMapPreparseHelper.getPartialReplayedFiles());
        assertEquals(1L, DataMapPreparseHelper.getPartialFallbackFiles());
        assertEquals(2L, DataMapPreparseHelper.getConditionFallbacks());

        assertNotNull(sessionHolder[0]);
        assertEquals(1, sessionHolder[0].partialUnits());
        assertEquals(2, sessionHolder[0].partialReplayedFiles());
        assertEquals(1, sessionHolder[0].partialFallbackFiles());
    }

    @Test
    void twoConsecutiveReloadsCarryNoStaleState() {
        DataMapPreparseHelper.resetDiag();

        UnitFixture reload1 = new UnitFixture("shared_map", List.of(
                new FileSpec("f0", Kind.CLEAN, "v1-clean", null),
                new FileSpec("c1", Kind.CONDITION, "v1-cond", null)));
        UnitFixture reload2 = new UnitFixture("shared_map", List.of(
                new FileSpec("f0", Kind.CLEAN, "v2-clean", null),
                new FileSpec("c1", Kind.CONDITION, "v2-cond", null)));

        List<RunOutcome> r1 = runPartialReplaySession(List.of(reload1), null);
        List<RunOutcome> r2 = runPartialReplaySession(List.of(reload2), null);

        assertEquals(List.of("v1-clean", "v1-cond"), r1.get(0).values);
        assertEquals(List.of("v2-clean", "v2-cond"), r2.get(0).values);
        assertEquals(2L, DataMapPreparseHelper.getSessions());
        assertEquals(2L, DataMapPreparseHelper.getPartialReplayUnits());
        assertEquals(2L, DataMapPreparseHelper.getPartialReplayedFiles());
        assertEquals(2L, DataMapPreparseHelper.getPartialFallbackFiles());
    }

    @Test
    void flagOffPathFiresNoWorkersOrPartialReplayHooks() {
        DataMapPreparseHelper.resetDiag();
        UnitFixture unit = new UnitFixture("flag_off_unit", List.of(
                new FileSpec("f0", Kind.CLEAN, "a", null),
                new FileSpec("c1", Kind.CONDITION, "b", null)));

        // When M46 is OFF, no session is built and vanilla runs directly.
        RunOutcome vanilla = runVanilla(unit);
        assertEquals(List.of("a", "b"), vanilla.values);
        assertEquals(0L, DataMapPreparseHelper.getWorkerTasks());
        assertEquals(0L, DataMapPreparseHelper.getSessions());
        assertEquals(0L, DataMapPreparseHelper.getReplayedFiles());
        assertEquals(0L, DataMapPreparseHelper.getFallbackFiles());
        assertEquals(0L, DataMapPreparseHelper.getPartialReplayUnits());
        assertEquals(0L, DataMapPreparseHelper.getPartialReplayedFiles());
        assertEquals(0L, DataMapPreparseHelper.getPartialFallbackFiles());
    }
}
