package com.atmmemopt.mixin.tick;

import com.atmmemopt.opt.tick.BiomeLookupOptHelper;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Module 45 ([CPU]): Exact 16-entry direct-mapped ThreadLocal cache on
 * {@code BiomeManager#getBiome(BlockPos)} to avoid repeated 8-corner 3D Voronoi
 * distance calculations for identical coordinates.
 */
@Mixin(BiomeManager.class)
public class BiomeManagerCacheMixin {
    @Shadow
    @Final
    private long biomeZoomSeed;

    @Inject(method = "getBiome", at = @At("HEAD"), cancellable = true, require = 0)
    private void atmmemopt$getBiomeCached(BlockPos pos, CallbackInfoReturnable<Holder<Biome>> cir) {
        if (pos == null) {
            return;
        }
        Holder<Biome> cached = BiomeLookupOptHelper.tryGet(
                System.identityHashCode(this),
                this.biomeZoomSeed,
                pos.getX(),
                pos.getY(),
                pos.getZ()
        );
        if (cached != null) {
            cir.setReturnValue(cached);
        }
    }

    @Inject(method = "getBiome", at = @At("RETURN"), require = 0)
    private void atmmemopt$storeBiomeCached(BlockPos pos, CallbackInfoReturnable<Holder<Biome>> cir) {
        if (pos == null) {
            return;
        }
        Holder<Biome> result = cir.getReturnValue();
        if (result != null) {
            BiomeLookupOptHelper.store(
                    System.identityHashCode(this),
                    this.biomeZoomSeed,
                    pos.getX(),
                    pos.getY(),
                    pos.getZ(),
                    result
            );
        }
    }
}
