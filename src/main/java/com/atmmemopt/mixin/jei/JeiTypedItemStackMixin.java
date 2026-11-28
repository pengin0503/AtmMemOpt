package com.atmmemopt.mixin.jei;

import com.atmmemopt.opt.jei.JeiTypedItemStackOptHelper;
import net.minecraft.world.level.ItemLike;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Module 28 (Client, JEI): Deduplicates NormalizedTypedItem instances returned from
 * TypedItemStack#create(ItemLike).
 */
@Mixin(targets = "mezz.jei.common.ingredients.itemStacks.TypedItemStack", remap = false)
public class JeiTypedItemStackMixin {
    @Inject(
            method = "create(Lnet/minecraft/world/level/ItemLike;)Lmezz/jei/api/ingredients/ITypedIngredient;",
            at = @At("RETURN"),
            cancellable = true,
            // Third-party internal: degrade to no dedup on JEI signature changes.
            require = 0
    )
    private static void atmmemopt$internPlainItem(ItemLike itemLike, CallbackInfoReturnable<Object> cir) {
        if (itemLike != null) {
            cir.setReturnValue(JeiTypedItemStackOptHelper.internPlain(
                    itemLike.asItem().builtInRegistryHolder(),
                    cir.getReturnValue()
            ));
        }
    }
}
