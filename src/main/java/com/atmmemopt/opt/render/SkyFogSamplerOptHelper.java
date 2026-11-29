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

    public static Vec3 getOrComputeSky(int levelIdentity, Vec3 scaledPos, Supplier<Vec3> compute) {
        if (!enabled || scaledPos == null) {
            return compute.get();
        }
        // scaledPos is already pos * 0.25; multiplying by 16 quantizes to 0.25 blocks.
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
        Vec3 result = compute.get();
        skyLevelId = levelIdentity;
        skyQx = qx;
        skyQy = qy;
        skyQz = qz;
        skyCached = result;
        MISSES.increment();
        return result;
    }

    public static Vec3 getOrComputeFog(int levelIdentity, Vec3 scaledPos, float timeOfDay, Supplier<Vec3> compute) {
        if (!enabled || scaledPos == null) {
            return compute.get();
        }
        int qx = (int) Math.floor(scaledPos.x * 16.0D);
        int qy = (int) Math.floor(scaledPos.y * 16.0D);
        int qz = (int) Math.floor(scaledPos.z * 16.0D);
        // 1024 buckets over a full day (~23 ticks per bucket, smooth transitions).
        int timeBucket = Math.round(timeOfDay * 1024.0F);
        Vec3 cached = fogCached;
        if (cached != null
                && levelIdentity == fogLevelId
                && qx == fogQx && qy == fogQy && qz == fogQz
                && timeBucket == fogTimeBucket) {
            FOG_HITS.increment();
            return cached;
        }
        Vec3 result = compute.get();
        fogLevelId = levelIdentity;
        fogQx = qx;
        fogQy = qy;
        fogQz = qz;
        fogTimeBucket = timeBucket;
        fogCached = result;
        MISSES.increment();
        return result;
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
