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
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Wave 27: locks the newly audited {@code ironfurnaces} and {@code framedblocks} namespaces
 * across both default allowlist sites ({@link AtmMemOptConfig#JEI_PARALLEL_CATEGORY_ALLOWLIST}
 * and {@link JeiParallelAddRecipesHelper}), verifies {@code BUILTIN_BLOCKED} precedence,
 * confirms Wave 27 NO-GO namespaces remain excluded, and verifies parallel-vs-sequential
 * merge parity.
 */
class M34Wave27AllowlistExpansionTest {

    private static final List<String> WAVE27_ADDED = List.of("ironfurnaces", "framedblocks");
    private static final List<String> WAVE27_NO_GO = List.of(
            "domum_ornamentum", "sfm", "jei_mekanism_multiblocks", "oritech");

    private record TestRecipe(String namespace, int index) {
    }

    private static JeiParallelAddRecipesHelper.Precomputed compute(TestRecipe recipe) {
        if (recipe.index() % 11 == 0) {
            return JeiParallelAddRecipesHelper.Precomputed.skipped();
        }
        IdentityHashMap<Object, Object> uids = new IdentityHashMap<>();
        uids.put("recipe", recipe);
        uids.put("uid", recipe.namespace() + ":uid:" + recipe.index());
        return JeiParallelAddRecipesHelper.Precomputed.ok(null, uids);
    }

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

    private static ExecutorService daemonPool(int threads) {
        AtomicInteger threadSeq = new AtomicInteger();
        return Executors.newFixedThreadPool(threads, task -> {
            Thread worker = new Thread(task, "M34-wave27-test-worker-" + threadSeq.incrementAndGet());
            worker.setDaemon(true);
            return worker;
        });
    }

    @Test
    void wave27AddedNamespacesArePresentInBothDefaultSitesAndNotBuiltinBlocked() {
        Set<String> configDefaults = JeiParallelCategoryPolicy.parseNamespaces(
                AtmMemOptConfig.JEI_PARALLEL_CATEGORY_ALLOWLIST.getDefault());

        for (String namespace : WAVE27_ADDED) {
            assertTrue(JeiParallelCategoryPolicy.isAllowed(namespace, configDefaults),
                    namespace + " must be in AtmMemOptConfig.JEI_PARALLEL_CATEGORY_ALLOWLIST default");
        }

        List<ResourceLocation> sampleCategories = List.of(
                ResourceLocation.fromNamespaceAndPath("ironfurnaces", "generator_regular"),
                ResourceLocation.fromNamespaceAndPath("ironfurnaces", "generator_blasting"),
                ResourceLocation.fromNamespaceAndPath("ironfurnaces", "generator_smoking"),
                ResourceLocation.fromNamespaceAndPath("framedblocks", "framing_saw")
        );
        for (ResourceLocation category : sampleCategories) {
            assertTrue(JeiParallelAddRecipesHelper.shouldParallelize(category),
                    category + " must be parallelized by JeiParallelAddRecipesHelper default allowlist");
            assertFalse(JeiParallelAddRecipesHelper.BUILTIN_BLOCKED.contains(category.toString()),
                    category + " must not be shadowed by BUILTIN_BLOCKED");
        }
    }

    @Test
    void builtinBlocklistStillWinsOverAllowlist() {
        Set<String> configDefaults = JeiParallelCategoryPolicy.parseNamespaces(
                AtmMemOptConfig.JEI_PARALLEL_CATEGORY_ALLOWLIST.getDefault());
        assertTrue(configDefaults.contains("create"));
        assertTrue(configDefaults.contains("mekanism"));

        assertFalse(JeiParallelAddRecipesHelper.shouldParallelize(
                ResourceLocation.fromNamespaceAndPath("create", "sequenced_assembly")),
                "BUILTIN_BLOCKED must override allowlisted namespace create");
        assertFalse(JeiParallelAddRecipesHelper.shouldParallelize(
                ResourceLocation.fromNamespaceAndPath("mekanism", "activating")),
                "BUILTIN_BLOCKED must override allowlisted namespace mekanism");
        assertEquals(25, JeiParallelAddRecipesHelper.BUILTIN_BLOCKED.size(),
                "BUILTIN_BLOCKED must remain unchanged at 25 categories");
    }

    @Test
    void wave27NoGoNamespacesRemainExcludedFromAllowlist() {
        Set<String> configDefaults = JeiParallelCategoryPolicy.parseNamespaces(
                AtmMemOptConfig.JEI_PARALLEL_CATEGORY_ALLOWLIST.getDefault());

        for (String namespace : WAVE27_NO_GO) {
            assertFalse(JeiParallelCategoryPolicy.isAllowed(namespace, configDefaults),
                    "NO-GO namespace " + namespace + " must stay off config default allowlist");
            assertFalse(JeiParallelAddRecipesHelper.shouldParallelize(
                    ResourceLocation.fromNamespaceAndPath(namespace, "sample")),
                    "NO-GO namespace " + namespace + " must stay sequential in helper");
        }
    }

    @Test
    void wave27AddedNamespacesProduceIdenticalStateParallelVsSequential() {
        ExecutorService pool = daemonPool(4);
        try {
            for (String namespace : WAVE27_ADDED) {
                List<TestRecipe> recipes = new ArrayList<>(600);
                for (int i = 0; i < 600; i++) {
                    recipes.add(new TestRecipe(namespace, i));
                }
                JeiParallelAddRecipesHelper.Batch batch = JeiParallelAddRecipesHelper.precomputeChunks(
                        recipes, JeiParallelAddRecipesHelper.CHUNK_SIZE,
                        M34Wave27AllowlistExpansionTest::compute, pool);
                assertFalse(batch.anyFailure);
                assertEquals(recipes.size(), batch.results.size());
                assertEquals(sequentialMerge(recipes), parallelMerge(recipes, batch),
                        namespace + " must produce identical final JEI state parallel vs sequential");
            }
        } finally {
            pool.shutdownNow();
        }
    }
}
