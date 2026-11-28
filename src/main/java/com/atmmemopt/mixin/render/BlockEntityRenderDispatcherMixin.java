package com.atmmemopt.mixin.render;

import com.atmmemopt.opt.render.BerCullingHelper;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.Camera;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Module 9a: Culls distant BlockEntityRenderer calls safely without conflicting with
 * Sodium / Iris / Flywheel / Colorwheel.
 *
 * Passes the dispatcher itself so BerCullingHelper checks distance first and only
 * calls getRenderer() for the small minority of BlockEntities beyond the culling radius.
 */
@Mixin(BlockEntityRenderDispatcher.class)
public abstract class BlockEntityRenderDispatcherMixin {
    @Shadow
    public Camera camera;

    @Inject(method = "render", at = @At("HEAD"), cancellable = true)
    private void atmmemopt$cullDistantBlockEntity(
            BlockEntity blockEntity,
            float partialTick,
            PoseStack poseStack,
            MultiBufferSource bufferSource,
            CallbackInfo ci
    ) {
        if (this.camera == null) {
            return;
        }
        if (BerCullingHelper.shouldCull(blockEntity, (BlockEntityRenderDispatcher) (Object) this, this.camera)) {
            ci.cancel();
        }
    }
}
