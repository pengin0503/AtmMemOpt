package com.atmmemopt.opt.render;

import com.atmmemopt.config.AtmMemOptConfig;
import net.minecraft.world.phys.Vec3;

import java.lang.ref.WeakReference;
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
    // The level is weakly held (Gemini triage): a discarded ClientLevel no longer keeps
    // itself alive here; a cleared reference is simply a cache miss.
    private static volatile SkyEntry skyEntry;
    private static volatile FogEntry fogEntry;

    private static final class SkyEntry {
        final WeakReference<Object> level;
        final int qx;
        final int qy;
        final int qz;
        final Vec3 result;

        SkyEntry(WeakReference<Object> levelRef, int qx, int qy, int qz, Vec3 result) {
            this.level = levelRef;
            this.qx = qx;
            this.qy = qy;
            this.qz = qz;
            this.result = result;
        }
    }

    private static final class FogEntry {
        final WeakReference<Object> level;
        final int qx;
        final int qy;
        final int qz;
        final int timeBucket;
        final Vec3 result;

        FogEntry(WeakReference<Object> levelRef, int qx, int qy, int qz, int timeBucket, Vec3 result) {
            this.level = levelRef;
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

    public static Vec3 tryGetSky(Object level, Vec3 scaledPos) {
        if (!enabled || scaledPos == null || level == null) {
            return null;
        }
        int qx = (int) Math.floor(scaledPos.x * 16.0D);
        int qy = (int) Math.floor(scaledPos.y * 16.0D);
        int qz = (int) Math.floor(scaledPos.z * 16.0D);
        SkyEntry entry = skyEntry;
        if (entry != null
                && level == entry.level.get()
                && qx == entry.qx && qy == entry.qy && qz == entry.qz) {
            SKY_HITS.increment();
            return entry.result;
        }
        return null;
    }

    public static Vec3 storeSky(Object level, Vec3 scaledPos, Vec3 result) {
        if (enabled && level != null && scaledPos != null && result != null) {
            SkyEntry prev = skyEntry;
            WeakReference<Object> levelRef = (prev != null && prev.level.get() == level)
                    ? prev.level
                    : new WeakReference<>(level);
            skyEntry = new SkyEntry(levelRef,
                    (int) Math.floor(scaledPos.x * 16.0D),
                    (int) Math.floor(scaledPos.y * 16.0D),
                    (int) Math.floor(scaledPos.z * 16.0D),
                    result);
            MISSES.increment();
        }
        return result;
    }

    public static Vec3 tryGetFog(Object level, Vec3 scaledPos, float timeOfDay) {
        if (!enabled || scaledPos == null || level == null) {
            return null;
        }
        int qx = (int) Math.floor(scaledPos.x * 16.0D);
        int qy = (int) Math.floor(scaledPos.y * 16.0D);
        int qz = (int) Math.floor(scaledPos.z * 16.0D);
        int timeBucket = Math.round(timeOfDay * 1024.0F);
        FogEntry entry = fogEntry;
        if (entry != null
                && level == entry.level.get()
                && qx == entry.qx && qy == entry.qy && qz == entry.qz
                && timeBucket == entry.timeBucket) {
            FOG_HITS.increment();
            return entry.result;
        }
        return null;
    }

    public static Vec3 storeFog(Object level, Vec3 scaledPos, float timeOfDay, Vec3 result) {
        if (enabled && level != null && scaledPos != null && result != null) {
            FogEntry prev = fogEntry;
            WeakReference<Object> levelRef = (prev != null && prev.level.get() == level)
                    ? prev.level
                    : new WeakReference<>(level);
            fogEntry = new FogEntry(levelRef,
                    (int) Math.floor(scaledPos.x * 16.0D),
                    (int) Math.floor(scaledPos.y * 16.0D),
                    (int) Math.floor(scaledPos.z * 16.0D),
                    Math.round(timeOfDay * 1024.0F),
                    result);
            MISSES.increment();
        }
        return result;
    }

    public static Vec3 getOrComputeSky(Object level, Vec3 scaledPos, Supplier<Vec3> compute) {
        Vec3 cached = tryGetSky(level, scaledPos);
        return cached != null ? cached : storeSky(level, scaledPos, compute.get());
    }

    public static Vec3 getOrComputeFog(Object level, Vec3 scaledPos, float timeOfDay, Supplier<Vec3> compute) {
        Vec3 cached = tryGetFog(level, scaledPos, timeOfDay);
        return cached != null ? cached : storeFog(level, scaledPos, timeOfDay, compute.get());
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
