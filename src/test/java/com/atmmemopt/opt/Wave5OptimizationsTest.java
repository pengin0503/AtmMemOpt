package com.atmmemopt.opt;

import com.atmmemopt.opt.nbt.NbtInternOptHelper;
import com.atmmemopt.opt.render.LightTextureOptHelper;
import com.atmmemopt.opt.render.SkyFogSamplerOptHelper;
import com.atmmemopt.opt.startup.KubeJsAssetValidationHelper;
import com.atmmemopt.opt.startup.KubeJsSkipLogFilter;
import com.atmmemopt.opt.startup.ParallelJsonReloadHelper;
import com.atmmemopt.opt.startup.StartupLogSpamFilter;
import com.atmmemopt.opt.storage.RegionCompressionOptHelper;
import com.atmmemopt.opt.text.LiteralContentsOptHelper;
import com.atmmemopt.opt.tick.EntityPushThrottleHelper;
import net.minecraft.nbt.StringTag;
import net.minecraft.network.chat.contents.PlainTextContents;
import net.minecraft.world.phys.Vec3;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.core.Filter;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.filter.AbstractFilter;
import org.apache.logging.log4j.core.impl.Log4jLogEvent;
import org.apache.logging.log4j.message.Message;
import org.apache.logging.log4j.message.SimpleMessage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Constructor;
import java.util.ArrayList;
import java.util.List;
import java.util.UnknownFormatConversionException;
import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicBoolean;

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

        // M-09: only the observed spam prefixes are suppressed; other INFO now passes through.
        for (String prefix : StartupLogSpamFilter.JEI_SUPPRESSED_PREFIXES) {
            assertTrue(StartupLogSpamFilter.shouldSuppress(
                    StartupLogSpamFilter.LOGGER_JEI_ADVANCED_REGISTRATION, Level.INFO, prefix + " foo"));
        }
        assertFalse(StartupLogSpamFilter.shouldSuppress(
                StartupLogSpamFilter.LOGGER_JEI_ADVANCED_REGISTRATION, Level.INFO, "Registered something"));
        assertFalse(StartupLogSpamFilter.shouldSuppress(
                StartupLogSpamFilter.LOGGER_JEI_ADVANCED_REGISTRATION, Level.WARN, "Real warning"));

        assertTrue(StartupLogSpamFilter.shouldSuppress("net.minecraft.client.sounds.SoundEngine", Level.WARN, "Missing sound for event: foo:bar"));
        assertFalse(StartupLogSpamFilter.shouldSuppress("net.minecraft.client.sounds.SoundEngine", Level.ERROR, "Missing sound for event: foo:bar"));

        assertTrue(StartupLogSpamFilter.shouldSuppress("net.minecraft.client.ClientRecipeBook", Level.WARN, "Unknown recipe category: foo:bar"));
        assertFalse(StartupLogSpamFilter.shouldSuppress("other.logger", Level.INFO, "listResources called: packType=SERVER_DATA"));
    }

    @Test
    void m38bMalformedFormattedMessageIsNeutralAndNeverThrowsFromFilters() throws Exception {
        // A malformed parameterized message must not escape either Log4j2 filter.
        LogEvent badStartup = logEvent("potionsmaster", Level.INFO, new ThrowingMessage());
        assertEquals(Filter.Result.NEUTRAL, newFilter(StartupLogSpamFilter.class).filter(badStartup));

        LogEvent badKubeJs = logEvent(KubeJsSkipLogFilter.LOGGER_NAME, Level.INFO, new ThrowingMessage());
        assertEquals(Filter.Result.NEUTRAL, newFilter(KubeJsSkipLogFilter.class).filter(badKubeJs));

        // The guard must not change normal behaviour: a real spam message is still denied.
        LogEvent good = logEvent("potionsmaster", Level.INFO,
                new SimpleMessage("listResources called: SERVER_DATA"));
        assertEquals(Filter.Result.DENY, newFilter(StartupLogSpamFilter.class).filter(good));
    }

    @Test
    void m38bOtherJeiInfoPassesAndOnlySpamCounts() throws Exception {
        StartupLogSpamFilter filter = newFilter(StartupLogSpamFilter.class);
        long before = StartupLogSpamFilter.getSuppressedCount();
        assertEquals(Filter.Result.NEUTRAL, filter.filter(logEvent(
                StartupLogSpamFilter.LOGGER_JEI_ADVANCED_REGISTRATION, Level.INFO,
                new SimpleMessage("Registered something"))));
        assertEquals(before, StartupLogSpamFilter.getSuppressedCount(), "non-spam INFO must not be counted");
        assertEquals(Filter.Result.DENY, filter.filter(logEvent(
                StartupLogSpamFilter.LOGGER_JEI_ADVANCED_REGISTRATION, Level.INFO,
                new SimpleMessage(StartupLogSpamFilter.JEI_SUPPRESSED_PREFIXES[0] + " foo"))));
        assertEquals(before + 1, StartupLogSpamFilter.getSuppressedCount(), "spam prefix must still be counted");
    }

    @Test
    void m39aLightTextureCacheSkipsIdenticalAndRefreshesOnChangeOrFlash() {
        LightTextureOptHelper.reset();
        Object level = new Object();
        Object otherLevel = new Object();
        // First call must execute
        assertFalse(LightTextureOptHelper.shouldSkipUpdate(level, 0.8f, 0, 0f, 0f, 0f, 0.5f, 0f, 0.01f, false));
        // Identical subsequent calls skip up to MAX_CONSECUTIVE_SKIPS (8)
        for (int i = 0; i < 8; i++) {
            assertTrue(LightTextureOptHelper.shouldSkipUpdate(level, 0.8f, 0, 0f, 0f, 0f, 0.5f, 0f, 0.01f, false));
        }
        // 9th identical call forces a periodic refresh
        assertFalse(LightTextureOptHelper.shouldSkipUpdate(level, 0.8f, 0, 0f, 0f, 0f, 0.5f, 0f, 0.01f, false));
        // Lightning flash forces immediate update
        assertFalse(LightTextureOptHelper.shouldSkipUpdate(level, 0.8f, 2, 0f, 0f, 0f, 0.5f, 0f, 0.01f, false));
        // Gamma change forces immediate update
        assertFalse(LightTextureOptHelper.shouldSkipUpdate(level, 0.8f, 0, 0f, 0f, 0f, 1.0f, 0f, 0.01f, false));
        // A different level instance forces immediate update (reference comparison)
        assertFalse(LightTextureOptHelper.shouldSkipUpdate(otherLevel, 0.8f, 0, 0f, 0f, 0f, 1.0f, 0f, 0.01f, false));
    }

    @Test
    void m03CachesNeverHitForADifferentLevelOrManagerInstance() {
        Object levelA = new Object();
        Object levelB = new Object();
        Vec3 pos = new Vec3(2.0, 3.0, 4.0);

        SkyFogSamplerOptHelper.reset();
        Vec3 skyA = SkyFogSamplerOptHelper.storeSky(levelA, pos, new Vec3(1, 0, 0));
        assertSame(skyA, SkyFogSamplerOptHelper.tryGetSky(levelA, pos));
        assertNull(SkyFogSamplerOptHelper.tryGetSky(levelB, pos), "another level must never hit the sky cache");
        Vec3 fogA = SkyFogSamplerOptHelper.storeFog(levelA, pos, 0.25f, new Vec3(0, 1, 0));
        assertSame(fogA, SkyFogSamplerOptHelper.tryGetFog(levelA, pos, 0.25f));
        assertNull(SkyFogSamplerOptHelper.tryGetFog(levelB, pos, 0.25f), "another level must never hit the fog cache");
        SkyFogSamplerOptHelper.reset();

        LightTextureOptHelper.reset();
        assertFalse(LightTextureOptHelper.shouldSkipUpdate(levelA, 0.8f, 0, 0f, 0f, 0f, 0.5f, 0f, 0.01f, false));
        assertTrue(LightTextureOptHelper.shouldSkipUpdate(levelA, 0.8f, 0, 0f, 0f, 0f, 0.5f, 0f, 0.01f, false));
        assertFalse(LightTextureOptHelper.shouldSkipUpdate(levelB, 0.8f, 0, 0f, 0f, 0f, 0.5f, 0f, 0.01f, false));
        assertFalse(LightTextureOptHelper.shouldSkipUpdate(levelA, 0.8f, 0, 0f, 0f, 0f, 0.5f, 0f, 0.01f, false),
                "switching back to the previous level must recompute");
        LightTextureOptHelper.reset();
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
        Object level = new Object();
        net.minecraft.world.phys.Vec3 pos = new net.minecraft.world.phys.Vec3(10.0, 16.0, -5.0);
        net.minecraft.world.phys.Vec3 r1 = com.atmmemopt.opt.render.SkyFogSamplerOptHelper.getOrComputeSky(
                level, pos, () -> new net.minecraft.world.phys.Vec3(calls.incrementAndGet(), 0, 0));
        net.minecraft.world.phys.Vec3 r2 = com.atmmemopt.opt.render.SkyFogSamplerOptHelper.getOrComputeSky(
                level, pos, () -> new net.minecraft.world.phys.Vec3(calls.incrementAndGet(), 0, 0));
        assertSame(r1, r2);
        assertEquals(1, calls.get());
        // Moving to another cell invalidates cache
        net.minecraft.world.phys.Vec3 r3 = com.atmmemopt.opt.render.SkyFogSamplerOptHelper.getOrComputeSky(
                level, pos.add(1.0, 0, 0), () -> new net.minecraft.world.phys.Vec3(calls.incrementAndGet(), 0, 0));
        assertNotSame(r1, r3);
        assertEquals(2, calls.get());

        // Fog cache hits on same time bucket and invalidates on time change
        net.minecraft.world.phys.Vec3 f1 = com.atmmemopt.opt.render.SkyFogSamplerOptHelper.getOrComputeFog(
                level, pos, 0.25f, () -> new net.minecraft.world.phys.Vec3(0, calls.incrementAndGet(), 0));
        net.minecraft.world.phys.Vec3 f2 = com.atmmemopt.opt.render.SkyFogSamplerOptHelper.getOrComputeFog(
                level, pos, 0.25f, () -> new net.minecraft.world.phys.Vec3(0, calls.incrementAndGet(), 0));
        assertSame(f1, f2);
        assertEquals(3, calls.get());
        net.minecraft.world.phys.Vec3 f3 = com.atmmemopt.opt.render.SkyFogSamplerOptHelper.getOrComputeFog(
                level, pos, 0.50f, () -> new net.minecraft.world.phys.Vec3(0, calls.incrementAndGet(), 0));
        assertNotSame(f1, f3);
        assertEquals(4, calls.get());
        com.atmmemopt.opt.render.SkyFogSamplerOptHelper.reset();
    }

    @Test
    void m42SkyFogQuantizationGridAndTimeBuckets() {
        SkyFogSamplerOptHelper.reset();
        Object level = new Object();
        Object otherLevel = new Object();
        Vec3 pos = new Vec3(1.01, 2.01, 3.01);
        Vec3 skyResult = new Vec3(9, 0, 0);
        SkyFogSamplerOptHelper.storeSky(level, pos, skyResult);
        // Same 1/16 cell (floor(coord * 16)) hits.
        assertSame(skyResult, SkyFogSamplerOptHelper.tryGetSky(level, pos.add(0.01, 0.01, 0.01)));
        // Crossing any cell boundary, changing level, or a null position misses.
        assertNull(SkyFogSamplerOptHelper.tryGetSky(level, new Vec3(1.07, 2.01, 3.01)));
        assertNull(SkyFogSamplerOptHelper.tryGetSky(otherLevel, pos));
        assertNull(SkyFogSamplerOptHelper.tryGetSky(level, null));

        Vec3 fogResult = new Vec3(0, 8, 0);
        SkyFogSamplerOptHelper.storeFog(level, pos, 0.5f, fogResult);
        // round(timeOfDay * 1024): 0.5001 stays in the 512 bucket; 0.5005 moves to 513.
        assertSame(fogResult, SkyFogSamplerOptHelper.tryGetFog(level, pos, 0.5001f));
        assertNull(SkyFogSamplerOptHelper.tryGetFog(level, pos, 0.5005f));
        assertNull(SkyFogSamplerOptHelper.tryGetFog(otherLevel, pos, 0.5f));

        SkyFogSamplerOptHelper.reset();
        assertNull(SkyFogSamplerOptHelper.tryGetSky(level, pos));
        assertNull(SkyFogSamplerOptHelper.tryGetFog(level, pos, 0.5f));
    }

    @Test
    void m42SkyFogEntriesArePublishedAtomicallyAcrossThreads() throws Exception {
        SkyFogSamplerOptHelper.reset();
        Vec3 posA = new Vec3(0.1, 0.1, 0.1);   // quantized to (1,1,1)
        Vec3 posB = new Vec3(10.0, 10.0, 10.0); // quantized to (160,160,160)
        Vec3 skyA = new Vec3(1, 0, 0);
        Vec3 skyB = new Vec3(2, 0, 0);
        Vec3 fogA = new Vec3(0, 1, 0);
        Vec3 fogB = new Vec3(0, 2, 0);

        Object levelA = new Object();
        Object levelB = new Object();
        AtomicBoolean done = new AtomicBoolean();
        Thread writer = new Thread(() -> {
            for (int i = 0; i < 20_000; i++) {
                if ((i & 1) == 0) {
                    SkyFogSamplerOptHelper.storeSky(levelA, posA, skyA);
                    SkyFogSamplerOptHelper.storeFog(levelA, posA, 0.25f, fogA);
                } else {
                    SkyFogSamplerOptHelper.storeSky(levelB, posB, skyB);
                    SkyFogSamplerOptHelper.storeFog(levelB, posB, 0.75f, fogB);
                }
            }
            done.set(true);
        });
        writer.start();
        try {
            // Invariant: any hit must return the Vec3 belonging to the key queried, never a
            // coordinate/result mix from two different stores. Holds for every interleaving
            // with one immutable holder per cache; no timing assumption is made here.
            while (!done.get()) {
                Vec3 s = SkyFogSamplerOptHelper.tryGetSky(levelA, posA);
                if (s != null) {
                    assertSame(skyA, s);
                }
                s = SkyFogSamplerOptHelper.tryGetSky(levelB, posB);
                if (s != null) {
                    assertSame(skyB, s);
                }
                Vec3 f = SkyFogSamplerOptHelper.tryGetFog(levelA, posA, 0.25f);
                if (f != null) {
                    assertSame(fogA, f);
                }
                f = SkyFogSamplerOptHelper.tryGetFog(levelB, posB, 0.75f);
                if (f != null) {
                    assertSame(fogB, f);
                }
            }
        } finally {
            writer.join();
            SkyFogSamplerOptHelper.reset();
        }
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

    private static LogEvent logEvent(String loggerName, Level level, Message message) {
        return Log4jLogEvent.newBuilder()
                .setLoggerName(loggerName)
                .setLevel(level)
                .setMessage(message)
                .build();
    }

    /** Filters are singletons with private constructors; instantiate directly for the guard test. */
    private static <T extends AbstractFilter> T newFilter(Class<T> type) throws Exception {
        Constructor<T> ctor = type.getDeclaredConstructor();
        ctor.setAccessible(true);
        return ctor.newInstance();
    }

    /** Simulates a malformed parameterized log message whose formatting throws. */
    private static final class ThrowingMessage implements Message {
        private static final long serialVersionUID = 1L;

        @Override
        public String getFormattedMessage() {
            throw new UnknownFormatConversionException("q");
        }

        @Override
        public String getFormat() {
            return "bad %q message";
        }

        @Override
        public Object[] getParameters() {
            return new Object[0];
        }

        @Override
        public Throwable getThrowable() {
            return null;
        }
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
        Object manager = new Object();
        Object otherManager = new Object();
        assertNull(com.atmmemopt.opt.tick.BiomeLookupOptHelper.tryGet(manager, 42L, 10, 64, -20));
        com.atmmemopt.opt.tick.BiomeLookupOptHelper.store(manager, 42L, 10, 64, -20, dummy);
        assertSame(dummy, com.atmmemopt.opt.tick.BiomeLookupOptHelper.tryGet(manager, 42L, 10, 64, -20));
        // A different BiomeManager instance must miss even with the same seed and coordinates.
        assertNull(com.atmmemopt.opt.tick.BiomeLookupOptHelper.tryGet(otherManager, 42L, 10, 64, -20));
        // Different seed or coordinate must miss
        assertNull(com.atmmemopt.opt.tick.BiomeLookupOptHelper.tryGet(manager, 99L, 10, 64, -20));
        assertNull(com.atmmemopt.opt.tick.BiomeLookupOptHelper.tryGet(manager, 42L, 11, 64, -20));
        // Global O(1) invalidation clears cache
        com.atmmemopt.opt.tick.BiomeLookupOptHelper.invalidateAll();
        assertNull(com.atmmemopt.opt.tick.BiomeLookupOptHelper.tryGet(manager, 42L, 10, 64, -20));
    }
}
