package com.atmmemopt.opt.startup;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
/**
 * P1 (PARALLEL == SEQUENTIAL). Guards the historical PR #30/#31 recipe-loss bug: the M32
 * parallel recipe decode silently dropped ~1,132 recipes relative to the vanilla sequential
 * path. Every synthetic input here must produce exactly the same per-recipe outcome as a
 * plain sequential reference implemented in this test.
 */
class PropertyRecipeParallelEquivalenceTest {

    /** Fixed seed: every reported counterexample must be reproducible. */
    private static final long SEED = 0x5EED_0000_0000_0032L;

    /** Sequential reference: one decoder call per input, in input order, never off-thread. */
    private static List<ReferenceAttempt<Integer>> sequentialReference(
            List<RecipeParallelDecodeHelper.Input<Integer>> inputs) {
        List<ReferenceAttempt<Integer>> reference = new ArrayList<>(inputs.size());
        for (RecipeParallelDecodeHelper.Input<Integer> input : inputs) {
            try {
                reference.add(new ReferenceAttempt<>(input.decoder.call(), null));
            } catch (Throwable failure) {
                reference.add(new ReferenceAttempt<>(null, failure));
            }
        }
        return reference;
    }

    private record ReferenceAttempt<T>(T value, Throwable error) {
    }

    private static void assertSameOutcomes(
            List<ReferenceAttempt<Integer>> reference,
            List<RecipeParallelDecodeHelper.Attempt<Integer>> actual,
            String context) {
        assertEquals(reference.size(), actual.size(), context + ": recipe count");
        for (int i = 0; i < reference.size(); i++) {
            ReferenceAttempt<Integer> expected = reference.get(i);
            RecipeParallelDecodeHelper.Attempt<Integer> got = actual.get(i);
            if (expected.error == null) {
                assertNull(got.error, context + ": recipe " + i + " must decode");
                assertEquals(expected.value, got.value, context + ": value at " + i);
            } else {
                assertNotNull(got.error, context + ": recipe " + i + " must fail");
                // The decoder throws one fixed exception instance, so failure identity is
                // observable and must survive the worker/retry path unchanged.
                assertSame(expected.error, got.error, context + ": failure at " + i);
                assertNull(got.value, context + ": failed recipe has no value at " + i);
            }
        }
    }

    @Test
    void p1ParallelDecodeEqualsSequentialAtChunkBoundariesWithDuplicatesAndFailures() {
        int[] sizes = {0, 1, 2, 254, 255, 256, 257, 258, 512, 777};
        Random random = new Random(SEED);
        for (int iteration = 0; iteration < 240; iteration++) {
            int size = sizes[iteration % sizes.length];
            List<RecipeParallelDecodeHelper.Input<Integer>> inputs = new ArrayList<>(size);
            for (int i = 0; i < size; i++) {
                Integer value = iteration * 1_000 + i;
                // Deterministic failure: worker and sequential retry see the SAME throwable,
                // so a retry can never turn a vanilla decode error into a success.
                RuntimeException failure = new IllegalArgumentException("p1-case-" + iteration + "-idx-" + i);
                boolean fails = random.nextInt(11) == 0;
                // Deliberately reused ids/types: duplicate keys must not change the outcome.
                String id = "p1_test:recipe_" + (i % Math.max(1, size / 3));
                String type = (i % 7 == 0) ? null : "p1_test:type_" + iteration + "_" + (i % 5);
                inputs.add(new RecipeParallelDecodeHelper.Input<>(id, type,
                        fails ? () -> {
                            throw failure;
                        } : () -> value));
            }

            List<ReferenceAttempt<Integer>> reference = sequentialReference(inputs);
            List<RecipeParallelDecodeHelper.Attempt<Integer>> parallel =
                    RecipeParallelDecodeHelper.decodeAll(inputs, true);
            assertSameOutcomes(reference, parallel, "parallel size=" + size + " case=" + iteration);

            // The sequential production path must agree as well (it is the vanilla shape).
            List<RecipeParallelDecodeHelper.Attempt<Integer>> sequential =
                    RecipeParallelDecodeHelper.decodeAll(inputs, false);
            assertSameOutcomes(reference, sequential, "sequential size=" + size + " case=" + iteration);
        }
    }

    @Test
    void p1ParallelDecodeEqualsSequentialForLargeInputsWithDuplicateKeys() {
        Random random = new Random(SEED ^ 0x1234_5678_0000_0032L);
        int[] sizes = {1_024, 2_048};
        for (int iteration = 0; iteration < 24; iteration++) {
            int size = sizes[iteration % sizes.length];
            List<RecipeParallelDecodeHelper.Input<Integer>> inputs = new ArrayList<>(size);
            for (int i = 0; i < size; i++) {
                Integer value = iteration * 10_000 + i;
                RuntimeException failure = new IllegalStateException("p1-large-" + iteration + "-" + i);
                boolean fails = random.nextInt(23) == 0;
                // Heavy key duplication: many recipes share one id and serializer type.
                inputs.add(new RecipeParallelDecodeHelper.Input<>("p1_test:large_recipe",
                        "p1_test:large_type_" + iteration,
                        fails ? () -> {
                            throw failure;
                        } : () -> value));
            }
            assertSameOutcomes(sequentialReference(inputs),
                    RecipeParallelDecodeHelper.decodeAll(inputs, true),
                    "large parallel size=" + size + " case=" + iteration);
        }
    }
}
