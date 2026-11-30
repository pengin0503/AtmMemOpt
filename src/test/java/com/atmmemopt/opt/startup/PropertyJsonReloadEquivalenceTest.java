package com.atmmemopt.opt.startup;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * P1 (PARALLEL == SEQUENTIAL). Guards the historical PR #30/#31 recipe-loss class of bug:
 * M37's chunked JSON reload must keep every per-file value/error, in the exact input order,
 * that a plain sequential parse loop would produce.
 */
class PropertyJsonReloadEquivalenceTest {

    private static final long SEED = 0x5EED_0000_0000_0037L;

    private static List<ParallelJsonReloadHelper.ParseOutcome<String>> sequentialReference(
            List<Callable<String>> tasks) {
        List<ParallelJsonReloadHelper.ParseOutcome<String>> reference = new ArrayList<>(tasks.size());
        for (Callable<String> task : tasks) {
            try {
                reference.add(ParallelJsonReloadHelper.ParseOutcome.ok(task.call()));
            } catch (Throwable failure) {
                reference.add(ParallelJsonReloadHelper.ParseOutcome.fail(failure));
            }
        }
        return reference;
    }

    private static void assertSameOutcomes(
            List<ParallelJsonReloadHelper.ParseOutcome<String>> reference,
            List<ParallelJsonReloadHelper.ParseOutcome<String>> actual,
            String context) {
        assertEquals(reference.size(), actual.size(), context + ": parsed file count");
        for (int i = 0; i < reference.size(); i++) {
            var expected = reference.get(i);
            var got = actual.get(i);
            if (expected.error == null) {
                assertNull(got.error, context + ": file " + i + " must parse");
                assertEquals(expected.value, got.value, context + ": value at " + i);
            } else {
                assertNotNull(got.error, context + ": file " + i + " must fail");
                assertSame(expected.error, got.error, context + ": error at " + i);
                assertNull(got.value, context + ": failed file has no value at " + i);
            }
        }
    }

    @Test
    void p1ChunkedJsonReloadEqualsSequentialAcrossChunkBoundariesAndDuplicates() {
        int[] sizes = {0, 1, 2, 255, 256, 257, 258, 512, 777};
        int[] chunkSizes = {1, 2, 7, 256};
        Random random = new Random(SEED);
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            for (int iteration = 0; iteration < 260; iteration++) {
                int size = sizes[iteration % sizes.length];
                int chunkSize = chunkSizes[(iteration / sizes.length) % chunkSizes.length];
                List<Callable<String>> tasks = new ArrayList<>(size);
                for (int i = 0; i < size; i++) {
                    String value = new String("p1-json-" + iteration + "-" + (i % Math.max(1, size / 4)));
                    RuntimeException failure = new IllegalArgumentException("p1-json-fail-" + iteration + "-" + i);
                    boolean fails = random.nextInt(13) == 0;
                    // Duplicate task bodies occur on purpose: duplicate "file ids" must not
                    // change which outcome lands at which index.
                    tasks.add(fails ? () -> {
                        throw failure;
                    } : () -> value);
                }
                assertSameOutcomes(sequentialReference(tasks),
                        ParallelJsonReloadHelper.parseAllChunked(tasks, chunkSize, pool),
                        "chunked size=" + size + " chunk=" + chunkSize + " case=" + iteration);
            }
        } finally {
            pool.shutdownNow();
        }
    }

    /** P2 (M-01/M-02): the chunk helper must never mutate the caller's task list. */
    @Test
    void p2ChunkedJsonReloadDoesNotMutateCallerTaskList() {
        Random random = new Random(SEED ^ 0x2222_0000_0000_0037L);
        ExecutorService pool = Executors.newFixedThreadPool(3);
        try {
            for (int iteration = 0; iteration < 200; iteration++) {
                int size = random.nextInt(600);
                List<Callable<String>> tasks = new ArrayList<>(size);
                for (int i = 0; i < size; i++) {
                    tasks.add(() -> "v");
                }
                List<Callable<String>> before = new ArrayList<>(tasks);
                ParallelJsonReloadHelper.parseAllChunked(tasks, 1 + random.nextInt(256), pool);
                assertEquals(before.size(), tasks.size());
                for (int i = 0; i < size; i++) {
                    assertTrue(before.get(i) == tasks.get(i), "task " + i + " must be preserved");
                }
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void p1ParallelJsonEntryPointEqualsSequentialReference() {
        Random random = new Random(SEED ^ 0x1234_5678_0000_0037L);
        for (int iteration = 0; iteration < 20; iteration++) {
            int size = 255 + (iteration % 4); // 255, 256, 257, 258 around the default chunk boundary
            List<Callable<String>> tasks = new ArrayList<>(size);
            for (int i = 0; i < size; i++) {
                String value = new String("p1-json-public-" + iteration + "-" + i);
                RuntimeException failure = new IllegalStateException("p1-json-public-fail-" + iteration + "-" + i);
                boolean fails = random.nextInt(17) == 0;
                tasks.add(fails ? () -> {
                    throw failure;
                } : () -> value);
            }
            assertSameOutcomes(sequentialReference(tasks),
                    ParallelJsonReloadHelper.parseAllParallel(tasks),
                    "public parallel size=" + size + " case=" + iteration);
        }
    }
}
