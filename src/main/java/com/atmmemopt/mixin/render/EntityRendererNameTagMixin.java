package com.atmmemopt.mixin.render;

import com.atmmemopt.opt.render.EntityCullingHelper;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Module 9d (Render CPU / GPU): Skips distant non-player nameplate rendering (Font.drawInBatch
 * + transparent quad fillrate) beyond the configured nameplate radius (32 blocks by default,
 * tightened by entityCullingDistance when smaller; vanilla renders up to 64 blocks).
 * Gated independently of general entity culling by enableNameplateCulling.
 */
@Mixin(EntityRenderer.class)
public class EntityRendererNameTagMixin<T extends Entity> {

    @Shadow
    @Final
    protected EntityRenderDispatcher entityRenderDispatcher;

    @Inject(method = "renderNameTag", at = @At("HEAD"), cancellable = true)
    private void atmmemopt$cullDistantNameTag(
            T entity,
            Component displayName,
            PoseStack poseStack,
            MultiBufferSource buffer,
            int packedLight,
            float partialTick,
            CallbackInfo ci
    ) {
        if (!(entity instanceof Player)
                && this.entityRenderDispatcher.distanceToSqr(entity) > EntityCullingHelper.getNameTagMaxDistSq()) {
            EntityCullingHelper.recordNameTagCulled();
            ci.cancel();
        }
    }
}
