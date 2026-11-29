package com.atmmemopt.mixin.render;

import com.atmmemopt.opt.render.EntityCullingHelper;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Module 9d: Distance-culls distant entities (with tighter limits for ItemEntity / ExperienceOrb
 * and Iris shadow passes) and skips distant vanilla blob shadows in renderShadow().
 */
@Mixin(EntityRenderDispatcher.class)
public class EntityRenderDispatcherMixin {
    @Inject(method = "shouldRender", at = @At("HEAD"), cancellable = true)
    private void atmmemopt$cullDistantEntity(
            Entity entity,
            Frustum frustum,
            double camX,
            double camY,
            double camZ,
            CallbackInfoReturnable<Boolean> cir
    ) {
        if (EntityCullingHelper.shouldCull(entity, camX, camY, camZ)) {
            cir.setReturnValue(false);
        }
    }

    @Inject(method = "renderShadow", at = @At("HEAD"), cancellable = true)
    private static void atmmemopt$cullDistantBlobShadow(
            PoseStack poseStack,
            MultiBufferSource buffer,
            Entity entity,
            float weight,
            float partialTicks,
            LevelReader level,
            float size,
            CallbackInfo ci
    ) {
        if (EntityCullingHelper.shouldSkipAllBlobShadows()) {
            ci.cancel();
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        // Headless/unit environments and teardown can leave these absent.
        if (mc == null || mc.gameRenderer == null) {
            return;
        }
        Camera cam = mc.gameRenderer.getMainCamera();
        if (cam != null) {
            Vec3 pos = cam.getPosition();
            if (EntityCullingHelper.shouldCullBlobShadow(entity, pos.x, pos.y, pos.z)) {
                ci.cancel();
            }
        }
    }
}
