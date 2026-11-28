package com.atmmemopt.mixin.jei;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.lang.ref.WeakReference;
import java.util.List;

/**
 * Module 8a (Client, JEI): Memoizes FuelRecipeMaker#getFuelRecipes(IIngredientManager)
 * per IIngredientManager instance. VanillaPlugin calls getFuelRecipes() twice during a
 * single JEI startup (once in registerCategories, once in registerRecipes), scanning
 * all 90,000+ ItemStacks and firing FurnaceFuelBurnTimeEvent twice.
 *
 * Keyed strictly by WeakReference<Object> identity (==) on the IIngredientManager so a
 * fresh JEI reload always recomputes cleanly and never retains the previous manager.
 */
@Mixin(targets = "mezz.jei.library.plugins.vanilla.cooking.fuel.FuelRecipeMaker", remap = false)
public class JeiFuelRecipeCacheMixin {
    @Unique
    private static volatile WeakReference<Object> atmmemopt$lastManager = new WeakReference<>(null);
    @Unique
    private static volatile WeakReference<List<?>> atmmemopt$lastResult = new WeakReference<>(null);

    @Inject(method = "getFuelRecipes", at = @At("HEAD"), cancellable = true)
    private static void atmmemopt$reuseFuelRecipes(
            Object ingredientManager,
            CallbackInfoReturnable<List<?>> cir
    ) {
        if (ingredientManager != null && atmmemopt$lastManager.get() == ingredientManager) {
            List<?> cached = atmmemopt$lastResult.get();
            if (cached != null) {
                cir.setReturnValue(cached);
            }
        }
    }

    @Inject(method = "getFuelRecipes", at = @At("RETURN"))
    private static void atmmemopt$cacheFuelRecipes(
            Object ingredientManager,
            CallbackInfoReturnable<List<?>> cir
    ) {
        List<?> result = cir.getReturnValue();
        if (ingredientManager != null && result != null) {
            atmmemopt$lastManager = new WeakReference<>(ingredientManager);
            atmmemopt$lastResult = new WeakReference<>(result);
        }
    }
}
