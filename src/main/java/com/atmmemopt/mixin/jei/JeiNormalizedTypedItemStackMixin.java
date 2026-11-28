package com.atmmemopt.mixin.jei;

import com.atmmemopt.opt.jei.JeiTypedItemStackOptHelper;
import net.minecraft.core.Holder;
import net.minecraft.core.component.DataComponentPatch;
import net.minecraft.world.item.Item;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Module 28 (Client, JEI): Deduplicates NormalizedTypedItem / NormalizedTypedItemStack
 * instances returned from NormalizedTypedItemStack#create(Holder, DataComponentPatch).
 */
@Mixin(targets = "mezz.jei.common.ingredients.itemStacks.NormalizedTypedItemStack", remap = false)
public class JeiNormalizedTypedItemStackMixin {
    @Inject(
            method = "create(Lnet/minecraft/core/Holder;Lnet/minecraft/core/component/DataComponentPatch;)Lmezz/jei/common/ingredients/itemStacks/TypedItemStack;",
            at = @At("RETURN"),
            cancellable = true,
            // Third-party internal: degrade to no dedup on JEI signature changes.
            require = 0
    )
    private static void atmmemopt$internNormalized(
            Holder<Item> itemHolder,
            DataComponentPatch dataComponentPatch,
            CallbackInfoReturnable<Object> cir
    ) {
        cir.setReturnValue(JeiTypedItemStackOptHelper.intern(itemHolder, dataComponentPatch, cir.getReturnValue()));
    }
}
