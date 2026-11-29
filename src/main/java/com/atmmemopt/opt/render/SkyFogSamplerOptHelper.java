package com.atmmemopt.opt.render;

import com.atmmemopt.config.AtmMemOptConfig;
import net.minecraft.world.phys.Vec3;

import java.util.concurrent.atomic.LongAdder;
import java.util.function.Supplier;

/**
 * Module 42 (Client CPU / GPU): Caches the 6x6x6 (=216) biome-blended {@code CubicSampler}
 * results in {@code ClientLevel#getSkyColor} and {@code FogRenderer#setupColor}.
 *
 * Vanilla executes 432 {@code BiomeManager#getNoiseBiomeAtQuart} Voronoi lookups EVERY frame
 * (51,840/sec at 120 FPS). Because sky color's CubicSampler depends ONLY on camera position
 * (and fog's CubicSampler depends on camera position + time-of-day brightness), caching the
 * blended base {@link Vec3} on a 0.25-block grid eliminates >95% of those lookups while
 * keeping sunrise/sunset/rain/thunder/lightning smooth at full framerate.
 */
public final class SkyFogSamplerOptHelper {
    private static volatile boolean enabled = true;

    private static final LongAdder SKY_HITS = new LongAdder();
    private static final LongAdder FOG_HITS = new LongAdder();
    private static final LongAdder MISSES = new LongAdder();

    // One immutable 1-entry snapshot per cache, published through ONE volatile reference.
    // Readers therefore see either the complete old entry or the complete new one, never a
    // mix of coordinates from one store with a Vec3 from another. No locks on the hot path.
    private static volatile SkyEntry skyEntry;
    private static volatile FogEntry fogEntry;

    private static final class SkyEntry {
        final int levelId;
        final int qx;
        final int qy;
        final int qz;
        final Vec3 result;

        SkyEntry(int levelId, int qx, int qy, int qz, Vec3 result) {
            this.levelId = levelId;
            this.qx = qx;
            this.qy = qy;
            this.qz = qz;
            this.result = result;
        }
    }

    private static final class FogEntry {
        final int levelId;
        final int qx;
        final int qy;
        final int qz;
        final int timeBucket;
        final Vec3 result;

        FogEntry(int levelId, int qx, int qy, int qz, int timeBucket, Vec3 result) {
            this.levelId = levelId;
            this.qx = qx;
            this.qy = qy;
            this.qz = qz;
            this.timeBucket = timeBucket;
            this.result = result;
        }
    }

    private SkyFogSamplerOptHelper() {
    }

    public static void refreshConfig() {
        if (AtmMemOptConfig.isSpecLoaded()) {
            try {
                enabled = AtmMemOptConfig.ENABLE_SKY_FOG_SAMPLER_CACHE.get();
                return;
            } catch (IllegalStateException ignored) {
            }
        }
        enabled = AtmMemOptConfig.getEarlyBoolean("enableSkyFogSamplerCache", true);
    }

    public static void reset() {
        skyEntry = null;
        fogEntry = null;
    }

    public static Vec3 tryGetSky(int levelIdentity, Vec3 scaledPos) {
        if (!enabled || scaledPos == null) {
            return null;
        }
        int qx = (int) Math.floor(scaledPos.x * 16.0D);
        int qy = (int) Math.floor(scaledPos.y * 16.0D);
        int qz = (int) Math.floor(scaledPos.z * 16.0D);
        SkyEntry entry = skyEntry;
        if (entry != null
                && levelIdentity == entry.levelId
                && qx == entry.qx && qy == entry.qy && qz == entry.qz) {
            SKY_HITS.increment();
            return entry.result;
        }
        return null;
    }

    public static Vec3 storeSky(int levelIdentity, Vec3 scaledPos, Vec3 result) {
        if (enabled && scaledPos != null && result != null) {
            skyEntry = new SkyEntry(levelIdentity,
                    (int) Math.floor(scaledPos.x * 16.0D),
                    (int) Math.floor(scaledPos.y * 16.0D),
                    (int) Math.floor(scaledPos.z * 16.0D),
                    result);
            MISSES.increment();
        }
        return result;
    }

    public static Vec3 tryGetFog(int levelIdentity, Vec3 scaledPos, float timeOfDay) {
        if (!enabled || scaledPos == null) {
            return null;
        }
        int qx = (int) Math.floor(scaledPos.x * 16.0D);
        int qy = (int) Math.floor(scaledPos.y * 16.0D);
        int qz = (int) Math.floor(scaledPos.z * 16.0D);
        int timeBucket = Math.round(timeOfDay * 1024.0F);
        FogEntry entry = fogEntry;
        if (entry != null
                && levelIdentity == entry.levelId
                && qx == entry.qx && qy == entry.qy && qz == entry.qz
                && timeBucket == entry.timeBucket) {
            FOG_HITS.increment();
            return entry.result;
        }
        return null;
    }

    public static Vec3 storeFog(int levelIdentity, Vec3 scaledPos, float timeOfDay, Vec3 result) {
        if (enabled && scaledPos != null && result != null) {
            fogEntry = new FogEntry(levelIdentity,
                    (int) Math.floor(scaledPos.x * 16.0D),
                    (int) Math.floor(scaledPos.y * 16.0D),
                    (int) Math.floor(scaledPos.z * 16.0D),
                    Math.round(timeOfDay * 1024.0F),
                    result);
            MISSES.increment();
        }
        return result;
    }

    public static Vec3 getOrComputeSky(int levelIdentity, Vec3 scaledPos, Supplier<Vec3> compute) {
        Vec3 cached = tryGetSky(levelIdentity, scaledPos);
        return cached != null ? cached : storeSky(levelIdentity, scaledPos, compute.get());
    }

    public static Vec3 getOrComputeFog(int levelIdentity, Vec3 scaledPos, float timeOfDay, Supplier<Vec3> compute) {
        Vec3 cached = tryGetFog(levelIdentity, scaledPos, timeOfDay);
        return cached != null ? cached : storeFog(levelIdentity, scaledPos, timeOfDay, compute.get());
    }

    public static long getSkyHits() {
        return SKY_HITS.sum();
    }

    public static long getFogHits() {
        return FOG_HITS.sum();
    }

    public static long getMisses() {
        return MISSES.sum();
    }
}
