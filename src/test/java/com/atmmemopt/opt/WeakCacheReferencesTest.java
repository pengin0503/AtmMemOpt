package com.atmmemopt.opt;

import com.atmmemopt.opt.render.LightTextureOptHelper;
import com.atmmemopt.opt.render.SkyFogSamplerOptHelper;
import com.atmmemopt.opt.tick.BiomeLookupOptHelper;
import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Gemini triage hardening: cleared weak level/manager references must be simple misses. */
class WeakCacheReferencesTest {

    private static Field field(Class<?> type, String name) throws Exception {
        Field f = type.getDeclaredField(name);
        f.setAccessible(true);
        return f;
    }

    @Test
    void clearedSkyFogLevelReferencesAreMisses() throws Exception {
        Object level = new Object();
        Vec3 pos = new Vec3(1.0, 2.0, 3.0);
        Vec3 sky = new Vec3(1, 0, 0);
        Vec3 fog = new Vec3(0, 1, 0);
        SkyFogSamplerOptHelper.reset();
        SkyFogSamplerOptHelper.storeSky(level, pos, sky);
        SkyFogSamplerOptHelper.storeFog(level, pos, 0.5f, fog);
        assertNotNull(SkyFogSamplerOptHelper.tryGetSky(level, pos));
        assertNotNull(SkyFogSamplerOptHelper.tryGetFog(level, pos, 0.5f));

        Field skyEntryField = field(SkyFogSamplerOptHelper.class, "skyEntry");
        Object skyEntry = skyEntryField.get(null);
        field(skyEntry.getClass(), "level").set(skyEntry, new WeakReference<>(null));
        Field fogEntryField = field(SkyFogSamplerOptHelper.class, "fogEntry");
        Object fogEntry = fogEntryField.get(null);
        field(fogEntry.getClass(), "level").set(fogEntry, new WeakReference<>(null));

        assertNull(SkyFogSamplerOptHelper.tryGetSky(level, pos));
        assertNull(SkyFogSamplerOptHelper.tryGetFog(level, pos, 0.5f));
        SkyFogSamplerOptHelper.reset();
    }

    @Test
    void clearedLightTextureLevelReferenceForcesUpdate() throws Exception {
        Object level = new Object();
        LightTextureOptHelper.reset();
        assertFalse(LightTextureOptHelper.shouldSkipUpdate(level, 0.8f, 0, 0f, 0f, 0f, 0.5f, 0f, 0.01f, false));
        assertTrue(LightTextureOptHelper.shouldSkipUpdate(level, 0.8f, 0, 0f, 0f, 0f, 0.5f, 0f, 0.01f, false));

        Field lastLevel = field(LightTextureOptHelper.class, "lastLevel");
        lastLevel.set(null, new WeakReference<>(null));
        assertFalse(LightTextureOptHelper.shouldSkipUpdate(level, 0.8f, 0, 0f, 0f, 0f, 0.5f, 0f, 0.01f, false),
                "a collected level must not keep returning cached skips");
        LightTextureOptHelper.reset();
    }

    @Test
    void clearedBiomeManagerReferencesAreMisses() throws Exception {
        Object manager = new Object();
        Holder<Biome> holder = Holder.direct(null);
        BiomeLookupOptHelper.invalidateAll();
        BiomeLookupOptHelper.store(manager, 42L, 10, 64, -20, holder);
        assertTrue(holder == BiomeLookupOptHelper.tryGet(manager, 42L, 10, 64, -20));

        Field threadCache = field(BiomeLookupOptHelper.class, "THREAD_CACHE");
        Object table = ((ThreadLocal<?>) threadCache.get(null)).get();
        WeakReference<?>[] managers = (WeakReference<?>[]) field(table.getClass(), "managers").get(table);
        Arrays.stream(managers).forEach(ref -> {
            if (ref != null) {
                ref.clear();
            }
        });
        assertNull(BiomeLookupOptHelper.tryGet(manager, 42L, 10, 64, -20));
        BiomeLookupOptHelper.invalidateAll();
    }
}
