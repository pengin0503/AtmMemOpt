package com.atmmemopt.opt.render;

import com.atmmemopt.config.AtmMemOptConfig;

import java.lang.ref.WeakReference;
import java.util.concurrent.atomic.LongAdder;

/**
 * Module 39a (GPU + Client CPU): Caches {@code LightTexture.updateLightTexture} inputs
 * and skips redundant 16x16 lightmap recalculation + {@code glTexSubImage2D} GPU uploads
 * when lighting parameters have not meaningfully changed.
 *
 * Safety:
 * - Forces a full refresh whenever the dimension/level identity changes, sky flash occurs,
 *   darkness/night-vision/water-vision/gamma/skyDarken/darkenWorldAmount changes, or after
 *   {@code MAX_CONSECUTIVE_SKIPS} consecutive skipped updates so custom dimension lightmap
 *   animations and torch flicker stay smooth.
 */
public final class LightTextureOptHelper {
    private static final int MAX_CONSECUTIVE_SKIPS = 8;

    private static volatile boolean enabled = true;

    private static final LongAdder UPDATES_SKIPPED = new LongAdder();
    private static final LongAdder UPDATES_EXECUTED = new LongAdder();

    // Render-thread-only state (LightTexture.updateLightTexture only runs on Render thread).
    // The level reference itself is compared by identity so a different ClientLevel can never
    // hit this entry, even when System.identityHashCode collides. It is weak (Gemini triage):
    // an abandoned ClientLevel is collectable and a cleared reference is simply a miss.
    private static WeakReference<Object> lastLevel = new WeakReference<>(null);
    private static int lastStateHash = 0;
    private static boolean hasPrevious = false;
    private static int consecutiveSkips = 0;

    private LightTextureOptHelper() {
    }

    public static void refreshConfig() {
        if (AtmMemOptConfig.isSpecLoaded()) {
            try {
                enabled = AtmMemOptConfig.ENABLE_LIGHT_TEXTURE_CACHE.get();
                return;
            } catch (IllegalStateException ignored) {
            }
        }
        enabled = AtmMemOptConfig.getEarlyBoolean("enableLightTextureCache", true);
    }

    public static boolean isEnabled() {
        return enabled;
    }

    public static void reset() {
        hasPrevious = false;
        consecutiveSkips = 0;
        lastLevel = new WeakReference<>(null);
        lastStateHash = 0;
    }

    /**
     * Quantizes lighting parameters and returns {@code true} if the lightmap update can be
     * safely skipped without visual change.
     */
    public static boolean shouldSkipUpdate(
            Object level,
            float skyDarken,
            int skyFlashTime,
            float darknessScale,
            float nightVision,
            float waterVision,
            float gamma,
            float darkenWorldAmount,
            float blockFlicker,
            boolean forceBright
    ) {
        if (!enabled || level == null) {
            UPDATES_EXECUTED.increment();
            return false;
        }
        // Always update during lightning flashes.
        if (skyFlashTime > 0) {
            hasPrevious = false;
            consecutiveSkips = 0;
            UPDATES_EXECUTED.increment();
            return false;
        }

        // Quantize continuous floats finely enough that any visible change triggers an upload.
        int qSky = Math.round(skyDarken * 256.0F);
        int qDark = Math.round(darknessScale * 128.0F);
        int qNv = Math.round(nightVision * 128.0F);
        int qWater = Math.round(waterVision * 128.0F);
        int qGamma = Math.round(gamma * 128.0F);
        int qDarkenWorld = Math.round(darkenWorldAmount * 128.0F);
        int qFlicker = Math.round(blockFlicker * 32.0F);

        // The level is matched by reference below; it must not be folded into this state hash
        // because an identityHashCode collision would then be the only remaining guard.
        int hash = 1;
        hash = 31 * hash + qSky;
        hash = 31 * hash + qDark;
        hash = 31 * hash + qNv;
        hash = 31 * hash + qWater;
        hash = 31 * hash + qGamma;
        hash = 31 * hash + qDarkenWorld;
        hash = 31 * hash + qFlicker;
        hash = 31 * hash + (forceBright ? 1 : 0);

        if (hasPrevious
                && level == lastLevel.get()
                && hash == lastStateHash
                && consecutiveSkips < MAX_CONSECUTIVE_SKIPS) {
            consecutiveSkips++;
            UPDATES_SKIPPED.increment();
            return true;
        }

        if (lastLevel.get() != level) {
            lastLevel = new WeakReference<>(level);
        }
        lastStateHash = hash;
        hasPrevious = true;
        consecutiveSkips = 0;
        UPDATES_EXECUTED.increment();
        return false;
    }

    public static long getUpdatesSkipped() {
        return UPDATES_SKIPPED.sum();
    }

    public static long getUpdatesExecuted() {
        return UPDATES_EXECUTED.sum();
    }
}
