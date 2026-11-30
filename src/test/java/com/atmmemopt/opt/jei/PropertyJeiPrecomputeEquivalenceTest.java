package com.atmmemopt.opt.jei;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Random;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * P1 (PARALLEL == SEQUENTIAL). Guards the historical PR #30/#31 recipe-loss class of bug:
 * M34's chunked JEI addRecipes precomputation must produce the same per-recipe result and the
 * same failure/skip counts as a plain sequential precompute loop over the same recipes.
 */
class PropertyJeiPrecomputeEquivalenceTest {

    private static final long SEED = 0x5EED_0000_0000_0034L;

    /** Deterministic worker: same item index always yields the same value/skip/failure. */
    private static JeiParallelAddRecipesHelper.Precomputed compute(int item, int iteration) {
        if (item % 13 == 0) {
            return JeiParallelAddRecipesHelper.Precomputed.skipped();
        }
        if (item % 17 == 5) {
            return JeiParallelAddRecipesHelper.Precomputed.failed(
                    new IllegalStateException("p1-jei-fail-" + iteration + "-" + item));
        }
        IdentityHashMap<Object, Object> uids = new IdentityHashMap<>();
        // IdentityHashMap compares values by identity, so intern the synthetic UID to make
        // the sequential reference and the parallel helper directly comparable.
        uids.put("uid", ("p1-jei-uid-" + iteration + "-" + item).intern());
        return JeiParallelAddRecipesHelper.Precomputed.ok(null, uids);
    }

    private record ReferenceBatch(List<JeiParallelAddRecipesHelper.Precomputed> results,
                                  boolean anyFailure, int failures, int skipped) {
    }

    private static ReferenceBatch sequentialReference(List<Integer> items, int iteration) {
        List<JeiParallelAddRecipesHelper.Precomputed> results = new ArrayList<>(items.size());
        int failures = 0;
        int skipped = 0;
        for (Integer item : items) {
            JeiParallelAddRecipesHelper.Precomputed precomputed = compute(item, iteration);
            results.add(precomputed);
            if (precomputed.failure != null) {
                failures++;
            }
            if (precomputed.skipped) {
                skipped++;
            }
        }
        return new ReferenceBatch(results, failures > 0, failures, skipped);
    }

    private static void assertSameBatch(ReferenceBatch expected,
                                        JeiParallelAddRecipesHelper.Batch actual, String context) {
        assertEquals(expected.results.size(), actual.results.size(), context + ": recipe count");
        assertEquals(expected.anyFailure, actual.anyFailure, context + ": anyFailure");
        assertEquals(expected.failures, actual.failures, context + ": failures");
        assertEquals(expected.skipped, actual.skipped, context + ": skipped");
        for (int i = 0; i < expected.results.size(); i++) {
            JeiParallelAddRecipesHelper.Precomputed want = expected.results.get(i);
            JeiParallelAddRecipesHelper.Precomputed got = actual.results.get(i);
            assertEquals(want.skipped, got.skipped, context + ": skipped at " + i);
            if (want.failure == null) {
                assertNull(got.failure, context + ": no failure at " + i);
            } else {
                assertNotNull(got.failure, context + ": failure at " + i);
                assertEquals(want.failure.getMessage(), got.failure.getMessage(), context + ": failure message at " + i);
                assertEquals(want.failure.getClass(), got.failure.getClass(), context + ": failure type at " + i);
            }
            if (want.uids == null) {
                assertNull(got.uids, context + ": no uids at " + i);
            } else {
                assertEquals(want.uids, got.uids, context + ": uid map at " + i);
            }
            assertFalse(got.skipped && got.failure != null, context + ": skip/failure are exclusive at " + i);
        }
    }

    @Test
    void p1ChunkedJeiPrecomputeEqualsSequentialAcrossChunkBoundariesAndDuplicates() {
        int[] sizes = {0, 1, 2, 255, 256, 257, 258, 512, 777, 1_024};
        int[] chunkSizes = {1, 7, 256};
        Random random = new Random(SEED);
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            for (int iteration = 0; iteration < 240; iteration++) {
                final int caseNo = iteration;
                int size = sizes[iteration % sizes.length];
                int chunkSize = chunkSizes[(iteration / sizes.length) % chunkSizes.length];
                List<Integer> items = new ArrayList<>(size);
                for (int i = 0; i < size; i++) {
                    // Duplicated item values exercise duplicate recipe keys; the reference
                    // still sees one precomputed result per occurrence.
                    items.add(random.nextInt(Math.max(1, size / 2)));
                }
                Function<Integer, JeiParallelAddRecipesHelper.Precomputed> worker =
                        item -> compute(item, caseNo);
                assertSameBatch(sequentialReference(items, iteration),
                        JeiParallelAddRecipesHelper.precomputeChunks(items, chunkSize, worker, pool),
                        "chunked size=" + size + " chunk=" + chunkSize + " case=" + iteration);
            }
        } finally {
            pool.shutdownNow();
        }
    }

    /**
     * Sequential model of the documented worker-exception contract: when one item throws,
     * the WHOLE chunk is marked failed (the caller then redoes that category sequentially).
     */
    private static ReferenceBatch chunkedThrowingReference(List<Integer> items, int chunkSize, int caseNo) {
        List<JeiParallelAddRecipesHelper.Precomputed> results = new ArrayList<>(items.size());
        int failures = 0;
        int skipped = 0;
        for (int start = 0; start < items.size(); start += chunkSize) {
            int end = Math.min(items.size(), start + chunkSize);
            boolean chunkFailed = false;
            String chunkFailureMessage = null;
            for (int i = start; i < end; i++) {
                int item = items.get(i);
                if (item == 7 || item == 256) {
                    chunkFailed = true;
                    if (chunkFailureMessage == null) {
                        chunkFailureMessage = "p1-jei-throw-" + caseNo + "-" + item;
                    }
                }
            }
            for (int i = start; i < end; i++) {
                JeiParallelAddRecipesHelper.Precomputed result = chunkFailed
                        ? JeiParallelAddRecipesHelper.Precomputed.failed(
                                new IllegalArgumentException(chunkFailureMessage))
                        : compute(items.get(i), caseNo);
                results.add(result);
                if (result.failure != null) {
                    failures++;
                }
                if (result.skipped) {
                    skipped++;
                }
            }
        }
        return new ReferenceBatch(results, failures > 0, failures, skipped);
    }

    /** P2 (M-01/M-02): chunked precompute must never mutate the caller's items list. */
    @Test
    void p2ChunkedJeiPrecomputeDoesNotMutateCallerItemsList() {
        Random random = new Random(SEED ^ 0x2222_0000_0000_0034L);
        ExecutorService pool = Executors.newFixedThreadPool(3);
        try {
            for (int iteration = 0; iteration < 200; iteration++) {
                int size = random.nextInt(600);
                List<Integer> items = new ArrayList<>(size);
                for (int i = 0; i < size; i++) {
                    items.add(i % 29);
                }
                List<Integer> before = new ArrayList<>(items);
                Function<Integer, JeiParallelAddRecipesHelper.Precomputed> worker =
                        item -> JeiParallelAddRecipesHelper.Precomputed.ok(null, new IdentityHashMap<>());
                JeiParallelAddRecipesHelper.precomputeChunks(items, 1 + random.nextInt(256), worker, pool);
                assertEquals(before, items, "case=" + iteration + ": items list must be untouched");
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void p1ChunkedJeiPrecomputeWorkerExceptionsMatchSequentialChunkModel() {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        int[] chunkSizes = {1, 256};
        try {
            for (int iteration = 0; iteration < 40; iteration++) {
                final int caseNo = iteration;
                int size = 255 + (iteration % 4); // 255..258, across the 256 boundary
                List<Integer> items = new ArrayList<>(size);
                for (int i = 0; i < size; i++) {
                    items.add(i);
                }
                Function<Integer, JeiParallelAddRecipesHelper.Precomputed> throwingWorker = item -> {
                    if (item == 7 || item == 256) {
                        throw new IllegalArgumentException("p1-jei-throw-" + caseNo + "-" + item);
                    }
                    return compute(item, caseNo);
                };
                int chunkSize = chunkSizes[iteration % chunkSizes.length];
                JeiParallelAddRecipesHelper.Batch actual =
                        JeiParallelAddRecipesHelper.precomputeChunks(items, chunkSize, throwingWorker, pool);
                assertEquals(size, actual.results.size());
                assertTrue(actual.anyFailure, "case=" + iteration);
                assertSameBatch(chunkedThrowingReference(items, chunkSize, caseNo), actual,
                        "throwing chunk=" + chunkSize + " case=" + iteration);
            }
        } finally {
            pool.shutdownNow();
        }
    }
}
