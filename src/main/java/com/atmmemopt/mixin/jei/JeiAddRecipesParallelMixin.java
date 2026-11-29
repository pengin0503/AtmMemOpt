package com.atmmemopt.mixin.jei;

import com.atmmemopt.opt.jei.JeiParallelAddRecipesHelper;
import mezz.jei.api.recipe.RecipeIngredientRole;
import mezz.jei.api.recipe.RecipeType;
import mezz.jei.api.recipe.category.IRecipeCategory;
import mezz.jei.api.runtime.IIngredientManager;
import mezz.jei.library.ingredients.RecipeIngredientSupplier;
import mezz.jei.library.recipes.collect.RecipeMap;
import mezz.jei.library.recipes.collect.RecipeTypeData;
import mezz.jei.library.recipes.collect.RecipeTypeDataMap;
import net.minecraft.resources.ResourceLocation;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/**
 * Module 34 (Client, JEI): parallelize only the per-recipe pre-computation in
 * RecipeManagerInternal.addRecipes. Everything that touches JEI's shared maps (the
 * recipe maps, focus links and recipe-type data) is merged here, sequentially and in
 * the original recipe order, exactly as stock JEI does.
 */
@SuppressWarnings({"rawtypes", "unchecked"})
@Mixin(targets = "mezz.jei.library.recipes.RecipeManagerInternal", remap = false)
public class JeiAddRecipesParallelMixin {
    @Shadow(remap = false)
    private RecipeTypeDataMap recipeTypeDataMap;

    @Shadow(remap = false)
    private IIngredientManager ingredientManager;

    @Shadow(remap = false)
    private EnumMap<RecipeIngredientRole, RecipeMap> recipeMaps;

    @Shadow(remap = false)
    private List<RecipeType<?>> recipeTypes;

    @Shadow(remap = false)
    private List<IRecipeCategory<?>> recipeCategoriesVisibleCache;

    @Inject(
            method = "addRecipes(Lmezz/jei/api/recipe/RecipeType;Ljava/util/List;)V",
            at = @At("HEAD"), cancellable = true, require = 0
    )
    private void atmmemopt$parallelAddRecipes(RecipeType recipeType, List recipes, CallbackInfo ci) {
        ResourceLocation typeUid = recipeType.getUid();
        if (typeUid == null || !JeiParallelAddRecipesHelper.shouldParallelize(typeUid)) {
            return; // exact stock JEI path for non-allowlisted / blocked categories
        }
        ci.cancel();

        RecipeTypeData recipeTypeData = recipeTypeDataMap.get(recipeType);
        IRecipeCategory recipeCategory = recipeTypeData.getRecipeCategory();
        Set hiddenRecipes = recipeTypeData.getHiddenRecipes();
        EnumSet<RecipeIngredientRole> roles = EnumSet.noneOf(RecipeIngredientRole.class);
        roles.addAll(recipeMaps.keySet());

        JeiParallelAddRecipesHelper.Batch batch = JeiParallelAddRecipesHelper.precompute(
                typeUid, recipeCategory, hiddenRecipes, ingredientManager, roles, recipes);
        boolean forcedSequential = batch.anyFailure;
        if (forcedSequential) {
            JeiParallelAddRecipesHelper.noteCategoryFailure(typeUid.toString());
        }

        List added = new ArrayList<>(recipes.size());
        int redone = 0;
        for (int i = 0; i < recipes.size(); i++) {
            Object recipe = recipes.get(i);
            JeiParallelAddRecipesHelper.Precomputed precomputed = forcedSequential
                    ? JeiParallelAddRecipesHelper.Precomputed.failed(null)
                    : batch.results.get(i);
            try {
                RecipeIngredientSupplier supplier;
                if (precomputed.failure != null) {
                    // Worker threw: redo this recipe on the caller thread with no overrides.
                    // A failure blocks the whole category, so every remaining recipe takes
                    // this path too. Exceptions here propagate like stock JEI's addRecipe.
                    redone++;
                    supplier = JeiParallelAddRecipesHelper.sequentialSupplier(
                            recipe, recipeCategory, hiddenRecipes, ingredientManager, roles);
                } else if (precomputed.skipped) {
                    continue;
                } else {
                    supplier = precomputed.supplier;
                    JeiParallelAddRecipesHelper.installUids(precomputed);
                }
                if (supplier == null) {
                    continue;
                }

                boolean addedToMaps = false;
                try {
                    for (RecipeMap recipeMap : recipeMaps.values()) {
                        recipeMap.addRecipe(recipeCategory.getRecipeType(), recipe, supplier);
                    }
                    addedToMaps = true;
                } catch (RuntimeException | LinkageError broken) {
                    // Stock JEI logs and skips this recipe when a recipe map rejects it.
                }
                if (addedToMaps) {
                    recipeTypeData.addFocusLinks(recipe, supplier.getFocusLinks());
                    added.add(recipe);
                }
            } finally {
                JeiParallelAddRecipesHelper.clearUidOverrides();
            }
        }

        if (!added.isEmpty()) {
            recipeTypeData.addRecipes(added);
            recipeCategoriesVisibleCache = null;
        }

        // Self-check: these counts come from the merged JEI state, never from workers.
        int categoryCount = recipeTypeData.getRecipes().size();
        List<RecipeType<?>> types = recipeTypes;
        int[] counts = new int[types.size()];
        int total = 0;
        for (int i = 0; i < types.size(); i++) {
            RecipeTypeData data = recipeTypeDataMap.get(types.get(i));
            if (data != null) {
                counts[i] = data.getRecipes().size();
                total += counts[i];
            }
        }
        JeiParallelAddRecipesHelper.recordResult(typeUid.toString(), categoryCount, total, counts, added.size(), redone);
        JeiParallelAddRecipesHelper.recordBatchStats(batch);
    }
}
