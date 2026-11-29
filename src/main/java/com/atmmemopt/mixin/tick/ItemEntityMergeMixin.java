package com.atmmemopt.mixin.tick;

import com.atmmemopt.opt.tick.EntityMergeOptHelper;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.phys.AABB;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Module 21: Expands ItemEntity#mergeWithNeighbours search AABB from 0.5 blocks to configurable itemMergeRadius.
 */
@Mixin(ItemEntity.class)
public class ItemEntityMergeMixin {
    @WrapOperation(
            method = "mergeWithNeighbours",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/world/phys/AABB;inflate(DDD)Lnet/minecraft/world/phys/AABB;"
            )
    )
    private AABB atmmemopt$expandItemMergeBox(
            AABB box,
            double x,
            double y,
            double z,
            Operation<AABB> original
    ) {
        double r = EntityMergeOptHelper.getItemMergeRadius();
        if (r > x) {
            EntityMergeOptHelper.recordItemScanExpanded();
            return original.call(box, r, y, r);
        }
        return original.call(box, x, y, z);
    }

    /**
     * M-10: veto candidates added by the widened AABB when a solid block separates the
     * two items. The AABB wrapper above only chooses the search radius; this is the
     * first point where an individual candidate can be rejected. Vanilla-radius pairs
     * are never vetoed (see EntityMergeOptHelper#isMergeBlocked).
     */
    @Inject(method = "tryToMerge", at = @At("HEAD"), cancellable = true, require = 0)
    private void atmmemopt$vetoMergeThroughBlock(ItemEntity other, CallbackInfo ci) {
        if (EntityMergeOptHelper.isMergeBlocked((ItemEntity) (Object) this, other, 0.5D, false)) {
            ci.cancel();
        }
    }
}
