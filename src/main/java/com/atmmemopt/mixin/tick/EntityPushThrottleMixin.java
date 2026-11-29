package com.atmmemopt.mixin.tick;

import com.atmmemopt.opt.tick.EntityPushThrottleHelper;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Module 41 (Server TPS): Throttles {@code LivingEntity#pushEntities()} to 1 in 4 ticks for
 * distant non-critical entities (> {@code entityPushThrottleDistance} blocks from any player).
 */
@Mixin(LivingEntity.class)
public class EntityPushThrottleMixin {
    @Inject(method = "pushEntities", at = @At("HEAD"), cancellable = true, require = 0)
    private void atmmemopt$throttleDistantPushEntities(CallbackInfo ci) {
        if (EntityPushThrottleHelper.shouldThrottle((LivingEntity) (Object) this)) {
            ci.cancel();
        }
    }
}
