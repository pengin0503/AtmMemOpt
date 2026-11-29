package com.atmmemopt.opt.startup;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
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
}
