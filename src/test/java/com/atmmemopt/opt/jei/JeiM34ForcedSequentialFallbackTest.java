package com.atmmemopt.opt.jei;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Wave 33 Finding 1 regression test (M34):
 * Verifies that when any worker fails in a category ({@code forcedSequential == true}),
 * every recipe in the category is sequentially redone rather than silently skipped,
 * hidden/unhandled recipes (whose sequential supplier returns {@code null}) are still
 * skipped, and all doubtful {@link JeiParallelAddRecipesHelper.Precomputed} states fail
 * closed to sequential redo.
 */
class JeiM34ForcedSequentialFallbackTest {

    @Test
    void forcedSequentialRedoesEveryRecipeAndStillSkipsHidden() {
        List<String> recipes = List.of("r0", "r1_hidden", "r2_worker_fails", "r3", "r4_hidden");
        Set<String> hidden = Set.of("r1_hidden", "r4_hidden");

        ExecutorService exec = Executors.newFixedThreadPool(2);
        try {
            JeiParallelAddRecipesHelper.Batch batch = JeiParallelAddRecipesHelper.precomputeChunks(
                    recipes,
                    2,
                    recipe -> {
                        if ("r2_worker_fails".equals(recipe)) {
                            return JeiParallelAddRecipesHelper.Precomputed.failed(new IllegalStateException("worker boom"));
                        }
                        if (hidden.contains(recipe)) {
                            return JeiParallelAddRecipesHelper.Precomputed.skipped();
                        }
                        // Normal precomputed result (null supplier here is fine because forcedSequential ignores batch.results)
                        return JeiParallelAddRecipesHelper.Precomputed.ok(null, null);
                    },
                    exec
            );

            assertTrue(batch.anyFailure, "worker failure must mark batch.anyFailure");
            assertEquals(1, batch.failures);

            boolean forcedSequential = batch.anyFailure;
            List<String> added = new ArrayList<>();
            List<String> redoneRecipes = new ArrayList<>();
            int redone = 0;

            for (int i = 0; i < recipes.size(); i++) {
                String recipe = recipes.get(i);
                JeiParallelAddRecipesHelper.Precomputed precomputed = forcedSequential
                        ? null
                        : batch.results.get(i);

                String resolvedSupplier;
                if (JeiParallelAddRecipesHelper.needsSequentialRedo(forcedSequential, precomputed)) {
                    redone++;
                    redoneRecipes.add(recipe);
                    // Mirrors JeiParallelAddRecipesHelper.sequentialSupplier: null for hidden/unhandled.
                    resolvedSupplier = hidden.contains(recipe) ? null : "seq:" + recipe;
                } else if (precomputed.skipped) {
                    continue;
                } else {
                    resolvedSupplier = "pre:" + recipe;
                }
                if (resolvedSupplier == null) {
                    continue;
                }
                added.add(recipe);
            }

            assertEquals(recipes.size(), redone, "every recipe in a failed category must enter sequential redo");
            assertEquals(recipes, redoneRecipes, "recipes must be redone in exact original order");
            assertEquals(List.of("r0", "r2_worker_fails", "r3"), added,
                    "all non-hidden recipes must be added and hidden recipes must remain skipped");
        } finally {
            exec.shutdownNow();
        }
    }

    @Test
    void needsSequentialRedoFailsClosedOnAllDoubtfulPrecomputedStates() {
        // forcedSequential == true always forces redo regardless of Precomputed state
        assertTrue(JeiParallelAddRecipesHelper.needsSequentialRedo(true, null));
        assertTrue(JeiParallelAddRecipesHelper.needsSequentialRedo(true, JeiParallelAddRecipesHelper.Precomputed.skipped()));
        assertTrue(JeiParallelAddRecipesHelper.needsSequentialRedo(true, JeiParallelAddRecipesHelper.Precomputed.failed(null)));
        assertTrue(JeiParallelAddRecipesHelper.needsSequentialRedo(true, JeiParallelAddRecipesHelper.Precomputed.failed(new RuntimeException("x"))));

        // forcedSequential == false: fail-closed for null, failed(ex), failed(null), and ok(null, null)
        assertTrue(JeiParallelAddRecipesHelper.needsSequentialRedo(false, null));
        assertTrue(JeiParallelAddRecipesHelper.needsSequentialRedo(false, JeiParallelAddRecipesHelper.Precomputed.failed(new RuntimeException("x"))));
        assertTrue(JeiParallelAddRecipesHelper.needsSequentialRedo(false, JeiParallelAddRecipesHelper.Precomputed.failed(null)));
        assertTrue(JeiParallelAddRecipesHelper.needsSequentialRedo(false, JeiParallelAddRecipesHelper.Precomputed.ok(null, null)));

        // Explicitly skipped is NOT redone when forcedSequential == false
        assertFalse(JeiParallelAddRecipesHelper.needsSequentialRedo(false, JeiParallelAddRecipesHelper.Precomputed.skipped()));
    }
}
