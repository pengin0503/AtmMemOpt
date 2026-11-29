package com.atmmemopt.mixin.render;

import com.atmmemopt.opt.render.SkyFogSamplerOptHelper;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.client.Camera;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.FogRenderer;
import net.minecraft.util.CubicSampler;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Module 42 (Client CPU / GPU): Caches the 6x6x6 (=216) biome-blended {@code CubicSampler}
 * fog base color in {@code FogRenderer#setupColor} keyed by level identity, 0.25-block camera
 * grid, and quantized time-of-day.
 */
@Mixin(FogRenderer.class)
public class FogRendererOptMixin {
    @WrapOperation(
            method = "setupColor(Lnet/minecraft/client/Camera;FLnet/minecraft/client/multiplayer/ClientLevel;IF)V",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/util/CubicSampler;gaussianSampleVec3(Lnet/minecraft/world/phys/Vec3;Lnet/minecraft/util/CubicSampler$Vec3Fetcher;)Lnet/minecraft/world/phys/Vec3;"
            ),
            require = 0
    )
    private static Vec3 atmmemopt$cacheFogCubicSample(
            Vec3 pos,
            CubicSampler.Vec3Fetcher fetcher,
            Operation<Vec3> original,
            Camera activeRenderInfo,
            float partialTicks,
            ClientLevel level,
            int renderDistanceChunks,
            float bossColorModifier
    ) {
        if (level == null) {
            return original.call(pos, fetcher);
        }
        int levelId = System.identityHashCode(level);
        float timeOfDay = level.getTimeOfDay(partialTicks);
        Vec3 cached = SkyFogSamplerOptHelper.tryGetFog(levelId, pos, timeOfDay);
        if (cached != null) {
            return cached;
        }
        return SkyFogSamplerOptHelper.storeFog(levelId, pos, timeOfDay, original.call(pos, fetcher));
    }
}
