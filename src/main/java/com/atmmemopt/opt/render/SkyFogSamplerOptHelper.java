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

    // Render-thread-only 1-entry caches.
    private static int skyLevelId;
    private static int skyQx, skyQy, skyQz;
    private static Vec3 skyCached;

    private static int fogLevelId;
    private static int fogQx, fogQy, fogQz;
    private static int fogTimeBucket;
    private static Vec3 fogCached;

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
        skyCached = null;
        fogCached = null;
        skyLevelId = 0;
        fogLevelId = 0;
    }

    public static Vec3 tryGetSky(int levelIdentity, Vec3 scaledPos) {
        if (!enabled || scaledPos == null) {
            return null;
        }
        int qx = (int) Math.floor(scaledPos.x * 16.0D);
        int qy = (int) Math.floor(scaledPos.y * 16.0D);
        int qz = (int) Math.floor(scaledPos.z * 16.0D);
        Vec3 cached = skyCached;
        if (cached != null
                && levelIdentity == skyLevelId
                && qx == skyQx && qy == skyQy && qz == skyQz) {
            SKY_HITS.increment();
            return cached;
        }
        return null;
    }

    public static Vec3 storeSky(int levelIdentity, Vec3 scaledPos, Vec3 result) {
        if (enabled && scaledPos != null && result != null) {
            skyLevelId = levelIdentity;
            skyQx = (int) Math.floor(scaledPos.x * 16.0D);
            skyQy = (int) Math.floor(scaledPos.y * 16.0D);
            skyQz = (int) Math.floor(scaledPos.z * 16.0D);
            skyCached = result;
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
        Vec3 cached = fogCached;
        if (cached != null
                && levelIdentity == fogLevelId
                && qx == fogQx && qy == fogQy && qz == fogQz
                && timeBucket == fogTimeBucket) {
            FOG_HITS.increment();
            return cached;
        }
        return null;
    }

    public static Vec3 storeFog(int levelIdentity, Vec3 scaledPos, float timeOfDay, Vec3 result) {
        if (enabled && scaledPos != null && result != null) {
            fogLevelId = levelIdentity;
            fogQx = (int) Math.floor(scaledPos.x * 16.0D);
            fogQy = (int) Math.floor(scaledPos.y * 16.0D);
            fogQz = (int) Math.floor(scaledPos.z * 16.0D);
            fogTimeBucket = Math.round(timeOfDay * 1024.0F);
            fogCached = result;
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
