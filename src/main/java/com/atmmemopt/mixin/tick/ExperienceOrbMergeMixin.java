package com.atmmemopt.mixin.tick;

import com.atmmemopt.opt.tick.EntityMergeOptHelper;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.level.entity.EntityTypeTest;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.List;
import java.util.function.Predicate;

/**
 * Module 21: Expands ExperienceOrb merge search AABBs from 0.5 blocks to configurable xpMergeRadius.
 * Covers both the per-tick scanForEntities path and the ExperienceOrb.award() spawn path
 * (tryMergeToExisting); the vanilla %40 id bucketing is left untouched.
 */
@Mixin(ExperienceOrb.class)
public class ExperienceOrbMergeMixin {
    @WrapOperation(
            method = "scanForEntities",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/world/phys/AABB;inflate(D)Lnet/minecraft/world/phys/AABB;"
            )
    )
    private AABB atmmemopt$expandXpMergeBox(
            AABB box,
            double value,
            Operation<AABB> original
    ) {
        double r = EntityMergeOptHelper.getXpMergeRadius();
        if (r > value) {
            EntityMergeOptHelper.recordXpScanExpanded();
            return original.call(box, r);
        }
        return original.call(box, value);
    }

    /**
     * ExperienceOrb.award() -> tryMergeToExisting uses AABB.ofSize(pos, 1.0, 1.0, 1.0),
     * i.e. the vanilla 0.5-block radius. Expand it with the same configured radius and
     * counter as scanForEntities, preserving the (orbId - bucket) % 40 merge filter.
     */
    @WrapOperation(
            method = "tryMergeToExisting",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/world/phys/AABB;ofSize(Lnet/minecraft/world/phys/Vec3;DDD)Lnet/minecraft/world/phys/AABB;"
            )
    )
    private static AABB atmmemopt$expandXpSpawnMergeBox(
            Vec3 pos,
            double xSize,
            double ySize,
            double zSize,
            Operation<AABB> original
    ) {
        double r = EntityMergeOptHelper.getXpMergeRadius();
        if (r > 0.5D && r * 2.0D > xSize) {
            EntityMergeOptHelper.recordXpScanExpanded();
            return original.call(pos, r * 2.0D, r * 2.0D, r * 2.0D);
        }
        return original.call(pos, xSize, ySize, zSize);
    }

    /** M-10: veto scanForEntities candidates that the widened box found behind a wall. */
    @Inject(method = "merge", at = @At("HEAD"), cancellable = true, require = 0)
    private void atmmemopt$vetoOrbMergeThroughBlock(ExperienceOrb other, CallbackInfo ci) {
        if (EntityMergeOptHelper.isMergeBlocked((ExperienceOrb) (Object) this, other, 0.5D, true)) {
            ci.cancel();
        }
    }

    /**
     * M-10: award() -> tryMergeToExisting() merges list.get(0) directly instead of calling
     * a merge method, so the candidate predicate is the only clean veto point there.
     * The AABB is centred on the award position, so its centre is the segment origin.
     */
    @WrapOperation(
            method = "tryMergeToExisting",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/server/level/ServerLevel;getEntities(Lnet/minecraft/world/level/entity/EntityTypeTest;Lnet/minecraft/world/phys/AABB;Ljava/util/function/Predicate;)Ljava/util/List;"
            ),
            require = 0
    )
    private static List<ExperienceOrb> atmmemopt$filterSpawnMergeCandidates(
            ServerLevel level,
            EntityTypeTest<Entity, ExperienceOrb> type,
            AABB box,
            Predicate<ExperienceOrb> predicate,
            Operation<List<ExperienceOrb>> original
    ) {
        Vec3 awardPos = box.getCenter();
        Predicate<ExperienceOrb> combined = orb -> predicate.test(orb)
                && !EntityMergeOptHelper.isSpawnMergeBlocked(level, awardPos, orb);
        return original.call(level, type, box, combined);
    }
}
