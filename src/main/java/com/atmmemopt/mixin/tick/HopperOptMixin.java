package com.atmmemopt.mixin.tick;

import com.atmmemopt.opt.tick.HopperOptHelper;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.core.BlockPos;
import net.minecraft.world.Container;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.HopperBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Module 30 (Server TPS): Skips HopperBlockEntity#getEntityContainer (AABB allocation +
 * chunk entity scan) when the target position is occupied by a full solid collision block
 * where no container entity (minecart/boat) can exist.
 */
@Mixin(HopperBlockEntity.class)
public class HopperOptMixin {
    @WrapOperation(
            method = "getContainerAt(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;DDD)Lnet/minecraft/world/Container;",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/world/level/block/entity/HopperBlockEntity;getEntityContainer(Lnet/minecraft/world/level/Level;DDD)Lnet/minecraft/world/Container;"
            )
    )
    private static Container atmmemopt$skipEntityContainerInFullBlock(
            Level level,
            double x,
            double y,
            double z,
            Operation<Container> original,
            Level outerLevel,
            BlockPos pos,
            BlockState state
    ) {
        if (state != null && state.isCollisionShapeFullBlock(level, pos)) {
            HopperOptHelper.recordEntityScanSkipped();
            return null;
        }
        return original.call(level, x, y, z);
    }
}
