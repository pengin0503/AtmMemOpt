package com.atmmemopt.mixin.jei;

import com.atmmemopt.opt.jei.JeiParallelAddRecipesHelper;
import mezz.jei.api.ingredients.IIngredientHelper;
import mezz.jei.api.ingredients.ITypedIngredient;
import mezz.jei.api.ingredients.subtypes.UidContext;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * Module 34 (Client, JEI): reuses the UIDs computed by the parallel workers when the
 * caller thread merges each recipe into RecipeMap's shared indexes.
 *
 * Scoped strictly to addRecipeIngredient so all other UID lookups (catalysts, focus,
 * runtime queries) keep stock behaviour. The real JEI 19.70 bytecode emits the typed
 * overload; the Object-overload redirect is a defensive require=0 second variant.
 */
@SuppressWarnings({"rawtypes", "unchecked"})
@Mixin(targets = "mezz.jei.library.recipes.collect.RecipeMap", remap = false)
public class JeiRecipeMapUidOverrideMixin {
    @Redirect(
            method = "addRecipeIngredient",
            at = @At(value = "INVOKE", target = "Lmezz/jei/api/ingredients/IIngredientHelper;getUid(Lmezz/jei/api/ingredients/ITypedIngredient;Lmezz/jei/api/ingredients/subtypes/UidContext;)Ljava/lang/Object;"),
            require = 0, remap = false
    )
    private static Object atmmemopt$precomputedTypedUid(IIngredientHelper helper, ITypedIngredient ingredient,
                                                       UidContext context) {
        return JeiParallelAddRecipesHelper.getUid(helper, ingredient, context);
    }

    @Redirect(
            method = "addRecipeIngredient",
            at = @At(value = "INVOKE", target = "Lmezz/jei/api/ingredients/IIngredientHelper;getUid(Ljava/lang/Object;Lmezz/jei/api/ingredients/subtypes/UidContext;)Ljava/lang/Object;"),
            require = 0, remap = false
    )
    private static Object atmmemopt$precomputedObjectUid(IIngredientHelper helper, Object ingredient,
                                                        UidContext context) {
        return JeiParallelAddRecipesHelper.getUid(helper, ingredient, context);
    }
}
