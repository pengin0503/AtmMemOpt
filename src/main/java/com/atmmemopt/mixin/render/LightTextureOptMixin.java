package com.atmmemopt.mixin.render;

import com.atmmemopt.opt.render.LightTextureOptHelper;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Module 39a (GPU + Client CPU): Skips redundant 16x16 lightmap recalculation and
 * {@code glTexSubImage2D} GPU uploads in {@code LightTexture.updateLightTexture} when
 * lighting inputs have not changed.
 */
@Mixin(LightTexture.class)
public abstract class LightTextureOptMixin {
    @Shadow
    private boolean updateLightTexture;

    @Shadow
    private float blockLightRedFlicker;

    @Shadow
    @Final
    private GameRenderer renderer;

    @Shadow
    @Final
    private Minecraft minecraft;

    @Shadow
    protected abstract float getDarknessGamma(float partialTicks);

    @Shadow
    protected abstract float calculateDarknessScale(LivingEntity entity, float gamma, float partialTicks);

    @Inject(method = "updateLightTexture", at = @At("HEAD"), cancellable = true, require = 0)
    private void atmmemopt$skipRedundantLightmapUpload(float partialTicks, CallbackInfo ci) {
        if (!this.updateLightTexture) {
            return;
        }
        ClientLevel level = this.minecraft != null ? this.minecraft.level : null;
        if (level == null || this.minecraft.player == null || this.minecraft.options == null) {
            return;
        }
        float skyDarken = level.getSkyDarken(1.0F);
        int skyFlashTime = level.getSkyFlashTime();
        float darknessOption = this.minecraft.options.darknessEffectScale().get().floatValue();
        float darknessGamma = this.getDarknessGamma(partialTicks) * darknessOption;
        float darknessScale = this.calculateDarknessScale(this.minecraft.player, darknessGamma, partialTicks) * darknessOption;
        float waterVision = this.minecraft.player.getWaterVision();
        float nightVision;
        if (this.minecraft.player.hasEffect(MobEffects.NIGHT_VISION)) {
            nightVision = GameRenderer.getNightVisionScale(this.minecraft.player, partialTicks);
        } else if (waterVision > 0.0F && this.minecraft.player.hasEffect(MobEffects.CONDUIT_POWER)) {
            nightVision = waterVision;
        } else {
            nightVision = 0.0F;
        }
        float gamma = this.minecraft.options.gamma().get().floatValue();
        float darkenWorldAmount = this.renderer != null ? this.renderer.getDarkenWorldAmount(partialTicks) : 0.0F;
        boolean forceBright = level.effects().forceBrightLightmap();

        if (LightTextureOptHelper.shouldSkipUpdate(
                System.identityHashCode(level),
                skyDarken,
                skyFlashTime,
                darknessScale,
                nightVision,
                waterVision,
                gamma,
                darkenWorldAmount,
                this.blockLightRedFlicker,
                forceBright
        )) {
            this.updateLightTexture = false;
            ci.cancel();
        }
    }
}
