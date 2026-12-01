package com.atmmemopt.opt.jei;

import com.atmmemopt.config.AtmMemOptConfig;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Wave 20: locks the newly audited {@code modern_industrialization} namespace and proves that
 * its recipes go through the existing M34 chunked precompute + ordered sequential merge with
 * exactly the same final per-recipe state as a pure sequential registration.
 *
 * <p>The test intentionally models the two worker-visible outputs M34 merges (skipped vs.
 * installed recipe/UID identity map), not the JEI library itself, so it stays deterministic
 * and game-environment-free like the other M34 policy tests.
 */
class M34ModernIndustrializationParityTest {

    private static final String NAMESPACE = "modern_industrialization";
    private static final int RECIPES = 700; // spans multiple 256-item chunks

    private record TestRecipe(int index) {
    }

    /** Fake per-recipe precompute result: a UID map keyed by the recipe identity. */
    private static JeiParallelAddRecipesHelper.Precomputed compute(TestRecipe recipe) {
        if (recipe.index() % 13 == 0) {
            return JeiParallelAddRecipesHelper.Precomputed.skipped();
        }
        IdentityHashMap<Object, Object> uids = new IdentityHashMap<>();
        uids.put("recipe", recipe);
        uids.put("uid", NAMESPACE + ":uid:" + recipe.index());
        return JeiParallelAddRecipesHelper.Precomputed.ok(null, uids);
    }

    /** Pure sequential reference, including M34's skip semantics. */
    private static Map<Object, Object> sequentialMerge(List<TestRecipe> recipes) {
        Map<Object, Object> merged = new LinkedHashMap<>();
        for (TestRecipe recipe : recipes) {
            JeiParallelAddRecipesHelper.Precomputed result = compute(recipe);
            if (!result.skipped) {
                merged.put(recipe, result.uids.get("uid"));
            }
        }
        return merged;
    }

    /**
     * Mirrors JeiAddRecipesParallelMixin's merge policy: if any worker failed, the whole
     * category is redone sequentially; otherwise results are merged in exact input order.
     */
    private static Map<Object, Object> parallelMerge(List<TestRecipe> recipes,
                                                     JeiParallelAddRecipesHelper.Batch batch) {
        Map<Object, Object> merged = new LinkedHashMap<>();
        for (int i = 0; i < recipes.size(); i++) {
            JeiParallelAddRecipesHelper.Precomputed result = batch.anyFailure
                    ? compute(recipes.get(i))
                    : batch.results.get(i);
            if (!result.skipped) {
                merged.put(recipes.get(i), result.uids.get("uid"));
            }
        }
        return merged;
    }

    private static List<TestRecipe> recipes() {
        List<TestRecipe> recipes = new ArrayList<>(RECIPES);
        for (int i = 0; i < RECIPES; i++) {
            recipes.add(new TestRecipe(i));
        }
        return recipes;
    }

    /** Daemon threads, so a hung test cannot keep the JVM alive (Gemini review on PR #45). */
    private static ExecutorService daemonPool(int threads) {
        return Executors.newFixedThreadPool(threads, task -> {
            Thread worker = new Thread(task, "M34-MI-test-worker");
            worker.setDaemon(true);
            return worker;
        });
    }

    @Test
    void modernIndustrializationIsOnTheDefaultAllowlistAndIsNotBuiltinBlocked() {
        Set<String> defaults = JeiParallelCategoryPolicy.parseNamespaces(
                AtmMemOptConfig.JEI_PARALLEL_CATEGORY_ALLOWLIST.getDefault());
        assertTrue(JeiParallelCategoryPolicy.isAllowed(NAMESPACE, defaults),
                "modern_industrialization must be on the audited default allowlist");

        ResourceLocation machineCategory =
                ResourceLocation.fromNamespaceAndPath(NAMESPACE, "pulverizer");
        assertTrue(JeiParallelAddRecipesHelper.shouldParallelize(machineCategory),
                "an MI category must take the parallel path");
        assertFalse(JeiParallelAddRecipesHelper.BUILTIN_BLOCKED.contains(machineCategory.toString()),
                "MI categories must not be silently shadowed by a builtin block");
    }

    @Test
    void modernIndustrializationParallelPrecomputeProducesIdenticalStateToSequential() {
        List<TestRecipe> recipes = recipes();
        ExecutorService pool = daemonPool(4);
        try {
            JeiParallelAddRecipesHelper.Batch batch = JeiParallelAddRecipesHelper.precomputeChunks(
                    recipes, JeiParallelAddRecipesHelper.CHUNK_SIZE,
                    M34ModernIndustrializationParityTest::compute, pool);
            assertFalse(batch.anyFailure);
            assertEquals(recipes.size(), batch.results.size(), "one result per recipe in input order");

            Map<Object, Object> sequential = sequentialMerge(recipes);
            Map<Object, Object> parallel = parallelMerge(recipes, batch);
            assertEquals(sequential, parallel,
                    "MI recipes must produce identical final JEI state parallel vs sequential");
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void modernIndustrializationWorkerFailureFallsBackToExactSequentialState() {
        List<TestRecipe> recipes = recipes();
        ExecutorService pool = daemonPool(3);
        try {
            JeiParallelAddRecipesHelper.Batch batch = JeiParallelAddRecipesHelper.precomputeChunks(
                    recipes, JeiParallelAddRecipesHelper.CHUNK_SIZE,
                    recipe -> {
                        if (recipe.index() == 257) {
                            throw new IllegalStateException("mi-worker-failure");
                        }
                        return compute(recipe);
                    }, pool);
            assertTrue(batch.anyFailure, "a worker failure must force category-wide sequential redo");

            assertEquals(sequentialMerge(recipes), parallelMerge(recipes, batch),
                    "fallback must reproduce the exact sequential merge");
        } finally {
            pool.shutdownNow();
        }
    }
}
