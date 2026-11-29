package com.atmmemopt.mixin.jei;

import com.atmmemopt.opt.jei.JeiFuelRecipeCacheHelper;
import mezz.jei.api.runtime.IIngredientManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.List;

/**
 * Module 8a (Client, JEI): Memoizes FuelRecipeMaker#getFuelRecipes(IIngredientManager)
 * per IIngredientManager instance.
 */
@Mixin(targets = "mezz.jei.library.plugins.vanilla.cooking.fuel.FuelRecipeMaker", remap = false)
public class JeiFuelRecipeCacheMixin {
    @Inject(method = "getFuelRecipes", at = @At("HEAD"), cancellable = true, require = 0)
    private static void atmmemopt$reuseFuelRecipes(
            IIngredientManager ingredientManager,
            CallbackInfoReturnable<List<?>> cir
    ) {
        List<?> cached = JeiFuelRecipeCacheHelper.getCached(ingredientManager);
        if (cached != null) {
            cir.setReturnValue(cached);
        }
    }

    @Inject(method = "getFuelRecipes", at = @At("RETURN"), require = 0)
    private static void atmmemopt$cacheFuelRecipes(
            IIngredientManager ingredientManager,
            CallbackInfoReturnable<List<?>> cir
    ) {
        JeiFuelRecipeCacheHelper.put(ingredientManager, cir.getReturnValue());
    }
}
