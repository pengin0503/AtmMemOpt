package com.atmmemopt.mixin.model;

import com.atmmemopt.opt.model.ModelVertexOptHelper;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import org.joml.Vector3f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Module 27: Deduplicates Vector3f instances constructed by ModelPart.Vertex(float, float, float, float, float).
 */
@Mixin(targets = "net.minecraft.client.model.geom.ModelPart$Vertex")
public class ModelPartVertexMixin {
    @WrapOperation(
            method = "<init>(FFFFF)V",
            at = @At(
                    value = "NEW",
                    target = "(FFF)Lorg/joml/Vector3f;"
            )
    )
    private static Vector3f atmmemopt$internVertexPos(float x, float y, float z, Operation<Vector3f> original) {
        return ModelVertexOptHelper.internVector3f(x, y, z);
    }
}
