package com.atmmemopt.opt.jei;

import mezz.jei.api.ingredients.subtypes.UidContext;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Unit tests for M33/M34 regression fixes:
 * - M33: O(1) distinctUid tracking & recordDirect() bypass path
 * - M34: built-in blocked categories & chunked precomputation preserving order/failure semantics
 */
class JeiM33M34RegressionFixTest {

    @Test
    void m33RecordDirectTracksDistinctUidsAccuratelyWithoutCaching() {
        // Distinct tracking is diagnostic opt-in (default OFF); enable it for this ON-path test.
        JeiUidMemoizationHelper.applyDiagnosticsFlag(true);
        try {
            JeiUidMemoizationHelper.resetDiag();
            JeiUidMemoizationHelper.beginRegistration();
            try {
                // Duplicate UIDs across many calls must only count once per UidContext.
                for (int i = 0; i < 100; i++) {
                    JeiUidMemoizationHelper.recordDirect(UidContext.Ingredient, "item_a");
                    JeiUidMemoizationHelper.recordDirect(UidContext.Ingredient, "item_b");
                    JeiUidMemoizationHelper.recordDirect(UidContext.Recipe, "item_a");
                }
                JeiUidMemoizationHelper.recordDirect(UidContext.Recipe, "item_c");

                assertEquals(0, JeiUidMemoizationHelper.getCacheSize(), "bypass path must not populate cache");
                assertEquals(0, JeiUidMemoizationHelper.getHits());
                assertEquals(0, JeiUidMemoizationHelper.getMisses());
                assertEquals(301, JeiUidMemoizationHelper.getUidComputations());
                assertEquals(2, JeiUidMemoizationHelper.getDistinctIngredientUids());
                assertEquals(2, JeiUidMemoizationHelper.getDistinctRecipeUids());
                assertFalse(JeiUidMemoizationHelper.isTruncated());
            } finally {
                JeiUidMemoizationHelper.endRegistration();
            }
            // Snapshot survives endRegistration() after cache is cleared.
            assertEquals(2, JeiUidMemoizationHelper.getDistinctIngredientUids());
            assertEquals(2, JeiUidMemoizationHelper.getDistinctRecipeUids());
        } finally {
            JeiUidMemoizationHelper.resetDiag();
            JeiUidMemoizationHelper.applyDiagnosticsFlag(false);
        }
    }

    @Test
    void m34BuiltinBlockedCategoriesAreSequentialAndCounted() {
        assertTrue(JeiParallelAddRecipesHelper.BUILTIN_BLOCKED.contains("create:sequenced_assembly"));
        assertTrue(JeiParallelAddRecipesHelper.blockedCategoryCount() >= JeiParallelAddRecipesHelper.BUILTIN_BLOCKED.size());

        // Even when create/mekanism are allowlisted, built-in blocked categories must stay sequential.
        ResourceLocation seqAssembly = ResourceLocation.fromNamespaceAndPath("create", "sequenced_assembly");
        assertFalse(JeiParallelAddRecipesHelper.shouldParallelize(seqAssembly));

        // resetDiag() must preserve built-in blocked categories.
        JeiParallelAddRecipesHelper.resetDiag();
        assertTrue(JeiParallelAddRecipesHelper.blockedCategoryCount() >= JeiParallelAddRecipesHelper.BUILTIN_BLOCKED.size());
        assertFalse(JeiParallelAddRecipesHelper.shouldParallelize(seqAssembly));
    }

    @Test
    void m34ChunkedPrecomputePreservesExactOrderAndFailureSemantics() {
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            int total = 700; // 3 chunks at CHUNK_SIZE=256 (256 + 256 + 188)
            List<Integer> items = new ArrayList<>(total);
            for (int i = 0; i < total; i++) {
                items.add(i);
            }
            AtomicInteger tasksExecuted = new AtomicInteger();
            JeiParallelAddRecipesHelper.Batch batch = JeiParallelAddRecipesHelper.precomputeChunks(
                    items,
                    JeiParallelAddRecipesHelper.CHUNK_SIZE,
                    idx -> {
                        if (idx % JeiParallelAddRecipesHelper.CHUNK_SIZE == 0) {
                            tasksExecuted.incrementAndGet();
                        }
                        if (idx == 300) {
                            return JeiParallelAddRecipesHelper.Precomputed.skipped();
                        }
                        IdentityHashMap<Object, Object> uids = new IdentityHashMap<>();
                        uids.put("k", idx);
                        return JeiParallelAddRecipesHelper.Precomputed.ok(null, uids);
                    },
                    pool
            );

            assertEquals(3, tasksExecuted.get(), "700 items with chunkSize=256 must run as 3 chunks");
            assertEquals(total, batch.results.size());
            assertFalse(batch.anyFailure);
            assertEquals(0, batch.failures);
            assertEquals(1, batch.skipped);
            for (int i = 0; i < total; i++) {
                JeiParallelAddRecipesHelper.Precomputed p = batch.results.get(i);
                if (i == 300) {
                    assertTrue(p.skipped);
                } else {
                    assertFalse(p.skipped);
                    assertNull(p.failure);
                    assertEquals(i, p.uids.get("k"), "result order must match input order");
                }
            }

            // Failure in any item marks anyFailure=true and increments failures.
            JeiParallelAddRecipesHelper.Batch failing = JeiParallelAddRecipesHelper.precomputeChunks(
                    List.of(0, 1, 2, 3, 4),
                    2,
                    idx -> idx == 3
                            ? JeiParallelAddRecipesHelper.Precomputed.failed(new IllegalStateException("boom"))
                            : JeiParallelAddRecipesHelper.Precomputed.ok(null, new IdentityHashMap<>()),
                    pool
            );
            assertTrue(failing.anyFailure);
            assertEquals(1, failing.failures);
            assertEquals(5, failing.results.size());
            assertNotNull(failing.results.get(3).failure);
        } finally {
            pool.shutdownNow();
        }
    }
}
