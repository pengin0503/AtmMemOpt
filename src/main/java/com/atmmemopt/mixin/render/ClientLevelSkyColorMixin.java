package com.atmmemopt.mixin.render;

import com.atmmemopt.opt.render.SkyFogSamplerOptHelper;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.util.CubicSampler;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Module 42 (Client CPU / GPU): Caches the 6x6x6 (=216) biome-blended {@code CubicSampler}
 * sky base color in {@code ClientLevel#getSkyColor} on a 0.25-block grid. Time-of-day,
 * rain, thunder, and lightning multipliers still run every frame at full framerate.
 */
@Mixin(ClientLevel.class)
public class ClientLevelSkyColorMixin {
    @WrapOperation(
            method = "getSkyColor",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/util/CubicSampler;gaussianSampleVec3(Lnet/minecraft/world/phys/Vec3;Lnet/minecraft/util/CubicSampler$Vec3Fetcher;)Lnet/minecraft/world/phys/Vec3;"
            ),
            require = 0
    )
    private Vec3 atmmemopt$cacheSkyCubicSample(
            Vec3 pos,
            CubicSampler.Vec3Fetcher fetcher,
            Operation<Vec3> original
    ) {
        int levelId = System.identityHashCode(this);
        Vec3 cached = SkyFogSamplerOptHelper.tryGetSky(levelId, pos);
        if (cached != null) {
            return cached;
        }
        return SkyFogSamplerOptHelper.storeSky(levelId, pos, original.call(pos, fetcher));
    }
}
