package com.atmmemopt.opt;

import com.atmmemopt.opt.nbt.NbtInternOptHelper;
import com.atmmemopt.opt.render.LightTextureOptHelper;
import com.atmmemopt.opt.startup.KubeJsAssetValidationHelper;
import com.atmmemopt.opt.startup.ParallelJsonReloadHelper;
import com.atmmemopt.opt.startup.StartupLogSpamFilter;
import com.atmmemopt.opt.storage.RegionCompressionOptHelper;
import com.atmmemopt.opt.text.LiteralContentsOptHelper;
import com.atmmemopt.opt.tick.EntityPushThrottleHelper;
import net.minecraft.nbt.StringTag;
import net.minecraft.network.chat.contents.PlainTextContents;
import org.apache.logging.log4j.Level;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;

import static org.junit.jupiter.api.Assertions.*;

class Wave5OptimizationsTest {

    @AfterEach
    void cleanup() {
        NbtInternOptHelper.clearCache();
        LiteralContentsOptHelper.clearCache();
        LightTextureOptHelper.reset();
    }

    @Test
    void m36KubeJsAssetValidationCounter() {
        long before = KubeJsAssetValidationHelper.getScansSkipped();
        KubeJsAssetValidationHelper.recordScanSkipped();
        assertEquals(before + 1, KubeJsAssetValidationHelper.getScansSkipped());
    }

    @Test
    void m37ParallelJsonReloadPreservesOrderAndErrors() {
        List<Callable<String>> tasks = new ArrayList<>();
        for (int i = 0; i < 64; i++) {
            final int idx = i;
            tasks.add(() -> {
                if (idx == 17) {
                    throw new IllegalArgumentException("bad json " + idx);
                }
                return "val-" + idx;
            });
        }
        List<ParallelJsonReloadHelper.ParseOutcome<String>> outcomes =
                ParallelJsonReloadHelper.parseAllParallel(tasks);
        assertEquals(64, outcomes.size());
        for (int i = 0; i < 64; i++) {
            if (i == 17) {
                assertNotNull(outcomes.get(i).error);
                assertInstanceOf(IllegalArgumentException.class, outcomes.get(i).error);
                assertNull(outcomes.get(i).value);
            } else {
                assertNull(outcomes.get(i).error);
                assertEquals("val-" + i, outcomes.get(i).value);
            }
        }
    }

    @Test
    void m38aRegionCompressionNormalizeMode() {
        assertEquals("lz4", RegionCompressionOptHelper.normalizeMode("LZ4"));
        assertEquals("lz4", RegionCompressionOptHelper.normalizeMode(""));
        assertEquals("lz4", RegionCompressionOptHelper.normalizeMode(null));
        assertEquals("deflate", RegionCompressionOptHelper.normalizeMode("deflate"));
        assertEquals("none", RegionCompressionOptHelper.normalizeMode("none"));
        assertEquals("deflate", RegionCompressionOptHelper.normalizeMode("unknown"));
    }

    @Test
    void m38bStartupLogSpamFilterMatchesOnlyHarmlessSpamAndNeverErrors() {
        assertTrue(StartupLogSpamFilter.shouldSuppress("potionsmaster", Level.INFO, "listResources called: packType=SERVER_DATA"));
        assertFalse(StartupLogSpamFilter.shouldSuppress("potionsmaster", Level.ERROR, "listResources called: packType=SERVER_DATA"));
        assertFalse(StartupLogSpamFilter.shouldSuppress("potionsmaster", Level.INFO, "Recipe registration complete"));

        assertTrue(StartupLogSpamFilter.shouldSuppress("mezz.jei.library.load.registration.AdvancedRegistration", Level.INFO, "Registered something"));
        assertFalse(StartupLogSpamFilter.shouldSuppress("mezz.jei.library.load.registration.AdvancedRegistration", Level.WARN, "Real warning"));

        assertTrue(StartupLogSpamFilter.shouldSuppress("net.minecraft.client.sounds.SoundEngine", Level.WARN, "Missing sound for event: foo:bar"));
        assertFalse(StartupLogSpamFilter.shouldSuppress("net.minecraft.client.sounds.SoundEngine", Level.ERROR, "Missing sound for event: foo:bar"));

        assertTrue(StartupLogSpamFilter.shouldSuppress("net.minecraft.client.ClientRecipeBook", Level.WARN, "Unknown recipe category: foo:bar"));
        assertFalse(StartupLogSpamFilter.shouldSuppress("other.logger", Level.INFO, "listResources called: packType=SERVER_DATA"));
    }

    @Test
    void m39aLightTextureCacheSkipsIdenticalAndRefreshesOnChangeOrFlash() {
        LightTextureOptHelper.reset();
        // First call must execute
        assertFalse(LightTextureOptHelper.shouldSkipUpdate(1, 0.8f, 0, 0f, 0f, 0f, 0.5f, 0f, 0.01f, false));
        // Identical subsequent calls skip up to MAX_CONSECUTIVE_SKIPS (8)
        for (int i = 0; i < 8; i++) {
            assertTrue(LightTextureOptHelper.shouldSkipUpdate(1, 0.8f, 0, 0f, 0f, 0f, 0.5f, 0f, 0.01f, false));
        }
        // 9th identical call forces a periodic refresh
        assertFalse(LightTextureOptHelper.shouldSkipUpdate(1, 0.8f, 0, 0f, 0f, 0f, 0.5f, 0f, 0.01f, false));
        // Lightning flash forces immediate update
        assertFalse(LightTextureOptHelper.shouldSkipUpdate(1, 0.8f, 2, 0f, 0f, 0f, 0.5f, 0f, 0.01f, false));
        // Gamma change forces immediate update
        assertFalse(LightTextureOptHelper.shouldSkipUpdate(1, 0.8f, 0, 0f, 0f, 0f, 1.0f, 0f, 0.01f, false));
        // Level identity change forces immediate update
        assertFalse(LightTextureOptHelper.shouldSkipUpdate(2, 0.8f, 0, 0f, 0f, 0f, 1.0f, 0f, 0.01f, false));
    }

    @Test
    void m40NbtKeyAndStringTagInterning() {
        String k1 = new String("neoforge:attachments");
        String k2 = new String("neoforge:attachments");
        assertNotSame(k1, k2);
        String i1 = NbtInternOptHelper.internKey(k1);
        String i2 = NbtInternOptHelper.internKey(k2);
        assertSame(i1, i2);

        // Long keys (> 64 chars) are not interned
        String longKey = "a".repeat(65);
        assertSame(longKey, NbtInternOptHelper.internKey(longKey));

        StringTag t1 = StringTag.valueOf(new String("minecraft:stone"));
        StringTag t2 = StringTag.valueOf(new String("minecraft:stone"));
        StringTag it1 = NbtInternOptHelper.internStringTag(t1);
        StringTag it2 = NbtInternOptHelper.internStringTag(t2);
        assertSame(it1, it2);
        assertTrue(NbtInternOptHelper.clearCache() >= 2);
    }

    @Test
    void m40cLiteralContentsInterning() {
        PlainTextContents c1 = PlainTextContents.create(new String("Energy: 1000 FE"));
        PlainTextContents c2 = PlainTextContents.create(new String("Energy: 1000 FE"));
        PlainTextContents i1 = LiteralContentsOptHelper.intern(c1);
        PlainTextContents i2 = LiteralContentsOptHelper.intern(c2);
        assertSame(i1, i2);
        assertSame(PlainTextContents.EMPTY, LiteralContentsOptHelper.intern(PlainTextContents.EMPTY));
        assertTrue(LiteralContentsOptHelper.clearCache() >= 1);
    }

    @Test
    void m41EntityPushThrottleNullSafe() {
        assertFalse(EntityPushThrottleHelper.shouldThrottle(null));
        assertEquals(32, EntityPushThrottleHelper.getCachedDist());
    }

    @Test
    void m42SkyFogSamplerCacheHitsAndInvalidates() {
        com.atmmemopt.opt.render.SkyFogSamplerOptHelper.reset();
        java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
        net.minecraft.world.phys.Vec3 pos = new net.minecraft.world.phys.Vec3(10.0, 16.0, -5.0);
        net.minecraft.world.phys.Vec3 r1 = com.atmmemopt.opt.render.SkyFogSamplerOptHelper.getOrComputeSky(
                1, pos, () -> new net.minecraft.world.phys.Vec3(calls.incrementAndGet(), 0, 0));
        net.minecraft.world.phys.Vec3 r2 = com.atmmemopt.opt.render.SkyFogSamplerOptHelper.getOrComputeSky(
                1, pos, () -> new net.minecraft.world.phys.Vec3(calls.incrementAndGet(), 0, 0));
        assertSame(r1, r2);
        assertEquals(1, calls.get());
        // Moving to another cell invalidates cache
        net.minecraft.world.phys.Vec3 r3 = com.atmmemopt.opt.render.SkyFogSamplerOptHelper.getOrComputeSky(
                1, pos.add(1.0, 0, 0), () -> new net.minecraft.world.phys.Vec3(calls.incrementAndGet(), 0, 0));
        assertNotSame(r1, r3);
        assertEquals(2, calls.get());

        // Fog cache hits on same time bucket and invalidates on time change
        net.minecraft.world.phys.Vec3 f1 = com.atmmemopt.opt.render.SkyFogSamplerOptHelper.getOrComputeFog(
                1, pos, 0.25f, () -> new net.minecraft.world.phys.Vec3(0, calls.incrementAndGet(), 0));
        net.minecraft.world.phys.Vec3 f2 = com.atmmemopt.opt.render.SkyFogSamplerOptHelper.getOrComputeFog(
                1, pos, 0.25f, () -> new net.minecraft.world.phys.Vec3(0, calls.incrementAndGet(), 0));
        assertSame(f1, f2);
        assertEquals(3, calls.get());
        net.minecraft.world.phys.Vec3 f3 = com.atmmemopt.opt.render.SkyFogSamplerOptHelper.getOrComputeFog(
                1, pos, 0.50f, () -> new net.minecraft.world.phys.Vec3(0, calls.incrementAndGet(), 0));
        assertNotSame(f1, f3);
        assertEquals(4, calls.get());
        com.atmmemopt.opt.render.SkyFogSamplerOptHelper.reset();
    }

    @Test
    void m43AetherRecipeSkipRejectsNonAetherAndNull() {
        assertFalse(com.atmmemopt.opt.startup.AetherOptHelper.shouldSkipPrepare(null));
        assertFalse(com.atmmemopt.opt.startup.AetherOptHelper.shouldSkipPrepare("not-aether"));
    }

    @Test
    void m44OracleIndexCounters() {
        long defBefore = com.atmmemopt.opt.startup.OracleIndexOptHelper.getDeferredCount();
        long trigBefore = com.atmmemopt.opt.startup.OracleIndexOptHelper.getTriggeredOnDemand();
        com.atmmemopt.opt.startup.OracleIndexOptHelper.recordDeferred();
        com.atmmemopt.opt.startup.OracleIndexOptHelper.recordTriggeredOnDemand();
        assertEquals(defBefore + 1, com.atmmemopt.opt.startup.OracleIndexOptHelper.getDeferredCount());
        assertEquals(trigBefore + 1, com.atmmemopt.opt.startup.OracleIndexOptHelper.getTriggeredOnDemand());
    }

    @Test
    void optCategoryMappingCoversAllSixCategories() {
        assertEquals(6, com.atmmemopt.OptCategory.values().length);
        assertEquals(com.atmmemopt.OptCategory.RAM, com.atmmemopt.OptCategory.ofModule("M40"));
        assertEquals(com.atmmemopt.OptCategory.GPU, com.atmmemopt.OptCategory.ofModule("M42"));
        assertEquals(com.atmmemopt.OptCategory.CPU, com.atmmemopt.OptCategory.ofModule("M41"));
        assertEquals(com.atmmemopt.OptCategory.LOAD, com.atmmemopt.OptCategory.ofModule("M43"));
        assertEquals(com.atmmemopt.OptCategory.LOAD, com.atmmemopt.OptCategory.ofModule("M44"));
        assertEquals(com.atmmemopt.OptCategory.IO, com.atmmemopt.OptCategory.ofModule("M38a"));
        assertEquals(com.atmmemopt.OptCategory.DIAG, com.atmmemopt.OptCategory.ofModule("M5"));
    }

    @Test
    void memoryPressureGuardRespectsThresholdAndCooldown() {
        java.util.concurrent.atomic.AtomicInteger purges = new java.util.concurrent.atomic.AtomicInteger();
        com.atmmemopt.opt.memory.MemoryPressureGuard.resetForTest(purges::incrementAndGet, 88);
        long t0 = 1_000_000_000L;
        assertTrue(com.atmmemopt.opt.memory.MemoryPressureGuard.triggerPurgeIfCooledDown(t0));
        assertEquals(1, purges.get());
        // Within 60s cooldown -> suppressed
        assertFalse(com.atmmemopt.opt.memory.MemoryPressureGuard.triggerPurgeIfCooledDown(t0 + 10_000_000_000L));
        assertEquals(1, purges.get());
        // After 60s cooldown -> allowed again
        assertTrue(com.atmmemopt.opt.memory.MemoryPressureGuard.triggerPurgeIfCooledDown(t0 + 61_000_000_000L));
        assertEquals(2, purges.get());
        // Disabled (threshold 0) -> suppressed
        com.atmmemopt.opt.memory.MemoryPressureGuard.resetForTest(purges::incrementAndGet, 0);
        assertFalse(com.atmmemopt.opt.memory.MemoryPressureGuard.triggerPurgeIfCooledDown(t0 + 200_000_000_000L));
        assertEquals(2, purges.get());
        assertTrue(com.atmmemopt.opt.concurrent.AtmMemOptWorkers.workerCount() >= 2);
    }

    @Test
    void m45BiomeLookupCacheExactAndInvalidates() {
        com.atmmemopt.opt.tick.BiomeLookupOptHelper.invalidateAll();
        net.minecraft.core.Holder<net.minecraft.world.level.biome.Biome> dummy = net.minecraft.core.Holder.direct(null);
        assertNull(com.atmmemopt.opt.tick.BiomeLookupOptHelper.tryGet(1, 42L, 10, 64, -20));
        com.atmmemopt.opt.tick.BiomeLookupOptHelper.store(1, 42L, 10, 64, -20, dummy);
        assertSame(dummy, com.atmmemopt.opt.tick.BiomeLookupOptHelper.tryGet(1, 42L, 10, 64, -20));
        // Different seed or coordinate must miss
        assertNull(com.atmmemopt.opt.tick.BiomeLookupOptHelper.tryGet(1, 99L, 10, 64, -20));
        assertNull(com.atmmemopt.opt.tick.BiomeLookupOptHelper.tryGet(1, 42L, 11, 64, -20));
        // Global O(1) invalidation clears cache
        com.atmmemopt.opt.tick.BiomeLookupOptHelper.invalidateAll();
        assertNull(com.atmmemopt.opt.tick.BiomeLookupOptHelper.tryGet(1, 42L, 10, 64, -20));
    }
}
