package com.atmmemopt.opt.startup;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RecipeParallelDecodeHelperTest {

    private static RecipeParallelDecodeHelper.Input<Integer> valueInput(int value) {
        return new RecipeParallelDecodeHelper.Input<>("test:recipe_" + value, null, () -> value);
    }

    /** Mirrors the production predicate: Optional.empty() is the vanilla condition-skip marker. */
    private static boolean isEmpty(Optional<Integer> value) {
        return value.isEmpty();
    }

    private static boolean onWorker() {
        return Thread.currentThread().getName().startsWith("AtmMemOpt-RecipeDecode");
    }

    @Test
    void parallelDecodeKeepsOriginalOrderAndUsesWorkers() {
        List<RecipeParallelDecodeHelper.Input<Integer>> inputs = new ArrayList<>();
        for (int i = 0; i < 256; i++) {
            inputs.add(valueInput(i));
        }
        List<RecipeParallelDecodeHelper.Attempt<Integer>> attempts =
                RecipeParallelDecodeHelper.decodeAll(inputs, true);

        assertEquals(inputs.size(), attempts.size());
        for (int i = 0; i < attempts.size(); i++) {
            assertEquals(i, attempts.get(i).value);
            assertNull(attempts.get(i).error);
            assertTrue(attempts.get(i).parallelAttempted);
            assertFalse(attempts.get(i).fallbackRetry);
        }
    }

    @Test
    void sequentialPathNeverTouchesWorkers() {
        List<RecipeParallelDecodeHelper.Input<Integer>> inputs = new ArrayList<>();
        for (int i = 0; i < 16; i++) {
            inputs.add(valueInput(i));
        }
        List<RecipeParallelDecodeHelper.Attempt<Integer>> attempts =
                RecipeParallelDecodeHelper.decodeAll(inputs, false);

        assertEquals(inputs.size(), attempts.size());
        for (int i = 0; i < attempts.size(); i++) {
            assertEquals(i, attempts.get(i).value);
            assertFalse(attempts.get(i).parallelAttempted);
        }
    }

    @Test
    void workerFailureWithSuccessfulSequentialRetryLearnsTheSerializerType() {
        String type = "atmmemopt_test:flaky_" + System.nanoTime();
        assertFalse(RecipeParallelDecodeHelper.isBlocklisted(type));
        int learnedBefore = RecipeParallelDecodeHelper.getLearnedBlocklistSize();

        AtomicBoolean firstCall = new AtomicBoolean(true);
        RecipeParallelDecodeHelper.Input<String> flaky = new RecipeParallelDecodeHelper.Input<>(
                "atmmemopt_test:flaky_recipe", type, () -> {
                    if (firstCall.getAndSet(false)) {
                        throw new IllegalArgumentException("simulated non-thread-safe serializer");
                    }
                    return "recovered";
                });

        List<RecipeParallelDecodeHelper.Attempt<String>> attempts =
                RecipeParallelDecodeHelper.decodeAll(List.of(flaky), true);

        assertEquals(1, attempts.size());
        assertEquals("recovered", attempts.get(0).value);
        assertNull(attempts.get(0).error);
        assertFalse(attempts.get(0).parallelAttempted);
        assertTrue(attempts.get(0).fallbackRetry);
        // The type is now permanently sequential for this JVM, and the learned counter
        // records exactly one newly learned type.
        assertTrue(RecipeParallelDecodeHelper.isBlocklisted(type));
        assertEquals(learnedBefore + 1, RecipeParallelDecodeHelper.getLearnedBlocklistSize());

        AtomicReference<String> ranOnWorker = new AtomicReference<>();
        RecipeParallelDecodeHelper.Input<String> later = new RecipeParallelDecodeHelper.Input<>(
                "atmmemopt_test:later_recipe", type, () -> {
                    ranOnWorker.set(Thread.currentThread().getName());
                    return "later";
                });
        List<RecipeParallelDecodeHelper.Attempt<String>> laterAttempts =
                RecipeParallelDecodeHelper.decodeAll(List.of(later), true);
        assertEquals("later", laterAttempts.get(0).value);
        assertFalse(laterAttempts.get(0).parallelAttempted);
        assertFalse(ranOnWorker.get().startsWith("AtmMemOpt-RecipeDecode-"));
    }

    @Test
    void interruptedCallerDoesNotRunSequentialFallback() {
        String type = "atmmemopt_test:interrupted_" + System.nanoTime();
        // Learn the type first with a parallel-only failure (worker fails, retry succeeds),
        // so the task below is never submitted (null future -> fallback).
        AtomicBoolean firstCall = new AtomicBoolean(true);
        RecipeParallelDecodeHelper.Input<Integer> seed = new RecipeParallelDecodeHelper.Input<>(
                "atmmemopt_test:seed", type, () -> {
                    if (firstCall.getAndSet(false)) {
                        throw new IllegalArgumentException("simulated non-thread-safe serializer");
                    }
                    return 1;
                });
        RecipeParallelDecodeHelper.decodeAll(List.of(seed), true);
        assertTrue(RecipeParallelDecodeHelper.isBlocklisted(type));

        AtomicBoolean decodedSequentially = new AtomicBoolean();
        RecipeParallelDecodeHelper.Input<Integer> blocked = new RecipeParallelDecodeHelper.Input<>(
                "atmmemopt_test:blocked", type, () -> {
                    decodedSequentially.set(true);
                    return 7;
                });

        boolean staleInterrupt = Thread.interrupted();
        try {
            Thread.currentThread().interrupt();
            List<RecipeParallelDecodeHelper.Attempt<Integer>> attempts =
                    RecipeParallelDecodeHelper.decodeAll(List.of(blocked), true);

            assertEquals(1, attempts.size());
            assertNull(attempts.get(0).value);
            assertTrue(attempts.get(0).error instanceof InterruptedException);
            assertFalse(decodedSequentially.get(), "cancelled reload must not decode sequentially");
            assertTrue(Thread.currentThread().isInterrupted(), "interrupt flag must be restored");
        } finally {
            Thread.interrupted();
            if (staleInterrupt) {
                Thread.currentThread().interrupt();
            }
        }
    }

    @Test
    void workerAndSequentialFailureDoesNotLearnTypeAndPreservesError() {
        String type = "atmmemopt_test:always_broken_" + System.nanoTime();
        assertFalse(RecipeParallelDecodeHelper.isBlocklisted(type));
        int learnedBefore = RecipeParallelDecodeHelper.getLearnedBlocklistSize();
        IllegalArgumentException parseError = new IllegalArgumentException("simulated parse error");
        AtomicReference<Throwable> retryError = new AtomicReference<>();
        RecipeParallelDecodeHelper.Input<String> broken = new RecipeParallelDecodeHelper.Input<>(
                "atmmemopt_test:broken_recipe", type, () -> {
                    retryError.set(parseError);
                    throw parseError;
                });

        List<RecipeParallelDecodeHelper.Attempt<String>> attempts =
                RecipeParallelDecodeHelper.decodeAll(List.of(broken), true);

        assertEquals(1, attempts.size());
        assertNull(attempts.get(0).value);
        assertNotNull(attempts.get(0).error);
        assertSame(parseError, attempts.get(0).error, "the retry's error must reach vanilla handling unchanged");
        assertSame(parseError, retryError.get());
        assertFalse(attempts.get(0).parallelAttempted);
        assertTrue(attempts.get(0).fallbackRetry);
        // A deterministic data error must not poison the whole serializer type.
        assertFalse(RecipeParallelDecodeHelper.isBlocklisted(type));
        assertEquals(learnedBefore, RecipeParallelDecodeHelper.getLearnedBlocklistSize());

        // Other recipes of the same type still take the parallel path, and no pending
        // same-type task was cancelled by the failed retry.
        AtomicReference<String> ranOnWorker = new AtomicReference<>();
        RecipeParallelDecodeHelper.Input<String> later = new RecipeParallelDecodeHelper.Input<>(
                "atmmemopt_test:later_broken_type_recipe", type, () -> {
                    ranOnWorker.set(Thread.currentThread().getName());
                    return "later";
                });
        List<RecipeParallelDecodeHelper.Attempt<String>> laterAttempts =
                RecipeParallelDecodeHelper.decodeAll(List.of(later), true);
        assertEquals("later", laterAttempts.get(0).value);
        assertTrue(laterAttempts.get(0).parallelAttempted);
        assertTrue(ranOnWorker.get().startsWith("AtmMemOpt-RecipeDecode-"));
    }

    @Test
    void workerSideEmptyOptionalIsRecoveredBySequentialReVerification() {
        RecipeParallelDecodeHelper.resetDiag();
        int count = 16; // enough inputs to take the worker path; decodeAll takes the flag directly
        List<RecipeParallelDecodeHelper.Input<Optional<Integer>>> inputs = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            int value = i;
            inputs.add(new RecipeParallelDecodeHelper.Input<>(
                    "atmmemopt_test:worker_empty_" + i, null,
                    () -> onWorker() ? Optional.empty() : Optional.of(value)));
        }

        List<RecipeParallelDecodeHelper.Attempt<Optional<Integer>>> attempts =
                RecipeParallelDecodeHelper.decodeAll(inputs, true, value -> isEmpty(value));

        assertEquals(count, attempts.size());
        for (int i = 0; i < count; i++) {
            RecipeParallelDecodeHelper.Attempt<Optional<Integer>> attempt = attempts.get(i);
            assertNull(attempt.error);
            assertTrue(attempt.value.isPresent(), "silently dropped recipe " + i + " must be recovered");
            assertEquals(i, attempt.value.get());
            assertTrue(attempt.parallelAttempted);
            assertFalse(attempt.fallbackRetry);
            assertTrue(attempt.recoveredFromEmpty);
        }
        assertEquals(count, RecipeParallelDecodeHelper.getLastWorkerEmpties());
        assertEquals(count, RecipeParallelDecodeHelper.getLastRecovered());
        assertEquals(0, RecipeParallelDecodeHelper.getLastConfirmedSkips());
        assertTrue(RecipeParallelDecodeHelper.status().contains("recovered=" + count));
    }

    @Test
    void genuineEmptyResultIsDecodedTwiceInParallelAndOnceSequentially() {
        RecipeParallelDecodeHelper.resetDiag();
        AtomicInteger calls = new AtomicInteger();
        RecipeParallelDecodeHelper.Input<Optional<Integer>> alwaysEmpty =
                new RecipeParallelDecodeHelper.Input<>(
                        "atmmemopt_test:always_empty", null, () -> {
                            calls.incrementAndGet();
                            return Optional.empty();
                        });

        List<RecipeParallelDecodeHelper.Attempt<Optional<Integer>>> workerAttempts =
                RecipeParallelDecodeHelper.decodeAll(List.of(alwaysEmpty), true, value -> isEmpty(value));
        assertEquals(Optional.empty(), workerAttempts.get(0).value);
        assertNull(workerAttempts.get(0).error);
        assertFalse(workerAttempts.get(0).recoveredFromEmpty);
        assertEquals(2, calls.get(), "worker decode plus exactly one sequential re-verification");
        assertEquals(1, RecipeParallelDecodeHelper.getLastWorkerEmpties());
        assertEquals(0, RecipeParallelDecodeHelper.getLastRecovered());
        assertEquals(1, RecipeParallelDecodeHelper.getLastConfirmedSkips());

        calls.set(0);
        List<RecipeParallelDecodeHelper.Attempt<Optional<Integer>>> sequentialAttempts =
                RecipeParallelDecodeHelper.decodeAll(List.of(alwaysEmpty), false, value -> isEmpty(value));
        assertEquals(Optional.empty(), sequentialAttempts.get(0).value);
        assertFalse(sequentialAttempts.get(0).parallelAttempted);
        assertFalse(sequentialAttempts.get(0).recoveredFromEmpty);
        assertEquals(1, calls.get(), "the sequential path must not double-decode");
        assertEquals(0, RecipeParallelDecodeHelper.getLastWorkerEmpties());
        assertEquals(0, RecipeParallelDecodeHelper.getLastRecovered());
        assertEquals(0, RecipeParallelDecodeHelper.getLastConfirmedSkips());
    }

    @Test
    void workerExceptionRetryIsUnchangedByEmptyReVerification() {
        RecipeParallelDecodeHelper.resetDiag();
        String type = "atmmemopt_test:worker_throw_" + System.nanoTime();
        AtomicInteger workerCalls = new AtomicInteger();
        RecipeParallelDecodeHelper.Input<Optional<Integer>> flaky =
                new RecipeParallelDecodeHelper.Input<>("atmmemopt_test:worker_throw_recipe", type, () -> {
                    if (onWorker()) {
                        workerCalls.incrementAndGet();
                        throw new IllegalArgumentException("simulated worker-only failure");
                    }
                    return Optional.of(42);
                });

        List<RecipeParallelDecodeHelper.Attempt<Optional<Integer>>> attempts =
                RecipeParallelDecodeHelper.decodeAll(List.of(flaky), true, value -> isEmpty(value));

        assertEquals(1, attempts.size());
        assertEquals(Optional.of(42), attempts.get(0).value);
        assertNull(attempts.get(0).error);
        assertTrue(attempts.get(0).fallbackRetry);
        assertFalse(attempts.get(0).parallelAttempted);
        assertFalse(attempts.get(0).recoveredFromEmpty);
        assertEquals(1, workerCalls.get());
        assertEquals(0, RecipeParallelDecodeHelper.getLastRecovered());
        assertTrue(RecipeParallelDecodeHelper.isBlocklisted(type));
    }

    @Test
    void nullPredicateSkipsReVerificationEntirely() {
        RecipeParallelDecodeHelper.resetDiag();
        AtomicInteger calls = new AtomicInteger();
        RecipeParallelDecodeHelper.Input<Optional<Integer>> empty =
                new RecipeParallelDecodeHelper.Input<>("atmmemopt_test:null_predicate", null, () -> {
                    calls.incrementAndGet();
                    return Optional.empty();
                });

        List<RecipeParallelDecodeHelper.Attempt<Optional<Integer>>> attempts =
                RecipeParallelDecodeHelper.decodeAll(List.of(empty), true, null);
        assertEquals(1, attempts.size());
        assertEquals(Optional.empty(), attempts.get(0).value);
        assertTrue(attempts.get(0).parallelAttempted);
        assertFalse(attempts.get(0).recoveredFromEmpty);
        assertEquals(1, calls.get(), "null predicate must leave the historical single worker decode");
        assertEquals(0, RecipeParallelDecodeHelper.getLastWorkerEmpties());
        assertEquals(0, RecipeParallelDecodeHelper.getLastRecovered());
        assertEquals(0, RecipeParallelDecodeHelper.getLastConfirmedSkips());

        calls.set(0);
        List<RecipeParallelDecodeHelper.Attempt<Optional<Integer>>> historical =
                RecipeParallelDecodeHelper.decodeAll(List.of(empty), true);
        assertEquals(Optional.empty(), historical.get(0).value);
        assertEquals(1, calls.get());
        assertFalse(historical.get(0).recoveredFromEmpty);
        assertEquals(0, RecipeParallelDecodeHelper.getLastRecovered());
    }

    @Test
    void sequentialReVerificationFailureBecomesAnErrorAttempt() {        RecipeParallelDecodeHelper.resetDiag();
        IllegalArgumentException sequentialError = new IllegalArgumentException("re-verification failed");
        RecipeParallelDecodeHelper.Input<Optional<Integer>> emptyOnWorker =
                new RecipeParallelDecodeHelper.Input<>("atmmemopt_test:reverify_throws", null, () -> {
                    if (onWorker()) {
                        return Optional.empty();
                    }
                    throw sequentialError;
                });

        List<RecipeParallelDecodeHelper.Attempt<Optional<Integer>>> attempts =
                RecipeParallelDecodeHelper.decodeAll(List.of(emptyOnWorker), true, value -> isEmpty(value));

        assertEquals(1, attempts.size());
        assertNull(attempts.get(0).value);
        assertSame(sequentialError, attempts.get(0).error);
        assertTrue(attempts.get(0).parallelAttempted);
        assertFalse(attempts.get(0).fallbackRetry);
        assertFalse(attempts.get(0).recoveredFromEmpty);
        assertEquals(1, RecipeParallelDecodeHelper.getLastWorkerEmpties());
        assertEquals(0, RecipeParallelDecodeHelper.getLastRecovered());
        assertEquals(0, RecipeParallelDecodeHelper.getLastConfirmedSkips());
    }

    @Test
    void nullWorkerResultSkipsReVerificationWithoutThrowing() {
        RecipeParallelDecodeHelper.resetDiag();
        RecipeParallelDecodeHelper.Input<Optional<Integer>> nullResult =
                new RecipeParallelDecodeHelper.Input<>("atmmemopt_test:null_result", null, () -> null);

        List<RecipeParallelDecodeHelper.Attempt<Optional<Integer>>> attempts =
                RecipeParallelDecodeHelper.decodeAll(List.of(nullResult), true, value -> isEmpty(value));

        assertEquals(1, attempts.size());
        assertNull(attempts.get(0).value);
        assertNull(attempts.get(0).error);
        assertTrue(attempts.get(0).parallelAttempted);
        assertEquals(0, RecipeParallelDecodeHelper.getLastWorkerEmpties());
        assertEquals(0, RecipeParallelDecodeHelper.getLastRecovered());
    }

    @Test
    void nullSequentialReVerificationResultKeepsOriginalEmpty() {
        RecipeParallelDecodeHelper.resetDiag();
        RecipeParallelDecodeHelper.Input<Optional<Integer>> emptyThenNull =
                new RecipeParallelDecodeHelper.Input<>("atmmemopt_test:reverify_null", null,
                        () -> onWorker() ? Optional.empty() : null);

        List<RecipeParallelDecodeHelper.Attempt<Optional<Integer>>> attempts =
                RecipeParallelDecodeHelper.decodeAll(List.of(emptyThenNull), true, value -> isEmpty(value));

        assertEquals(1, attempts.size());
        assertEquals(Optional.empty(), attempts.get(0).value);
        assertNull(attempts.get(0).error);
        assertFalse(attempts.get(0).recoveredFromEmpty);
        assertEquals(1, RecipeParallelDecodeHelper.getLastWorkerEmpties());
        assertEquals(0, RecipeParallelDecodeHelper.getLastRecovered());
        assertEquals(1, RecipeParallelDecodeHelper.getLastConfirmedSkips());
    }
}
