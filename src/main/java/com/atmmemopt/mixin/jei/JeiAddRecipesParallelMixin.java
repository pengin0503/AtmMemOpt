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
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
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
    private static final Logger LOGGER = LogManager.getLogger("AtmMemOpt-M34");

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
            // PR #26 log-filter guard: formatting must never escape into the merge loop.
            try {
                LOGGER.warn("[AtmMemOpt] M34: parallel precompute failed for category '{}' ({} worker failure(s) in {} recipe(s)); falling back to sequential redo for all recipes in this category.",
                        typeUid.toString(), batch.failures, recipes.size());
            } catch (Throwable ignored) {
                // Diagnostics are best effort; sequential fallback is already active.
            }
        }

        List added = new ArrayList<>(recipes.size());
        int redone = 0;
        for (int i = 0; i < recipes.size(); i++) {
            Object recipe = recipes.get(i);
            JeiParallelAddRecipesHelper.Precomputed precomputed = forcedSequential
                    ? null
                    : batch.results.get(i);
            try {
                RecipeIngredientSupplier supplier;
                if (JeiParallelAddRecipesHelper.needsSequentialRedo(forcedSequential, precomputed)) {
                    // Worker threw (or category fell back to sequential, or precomputed result is
                    // incomplete): redo this recipe on the caller thread with no overrides.
                    // Exceptions here propagate like stock JEI's addRecipe.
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
                    // M-05: the recipe is skipped exactly as before, but no longer silently.
                    JeiParallelAddRecipesHelper.recordDroppedMerge();
                    // PR #26 log-filter guard: formatting must never escape into the merge loop
                    // and change JEI's resulting state.
                    try {
                        LOGGER.warn("[AtmMemOpt] M34: dropped recipe of type '{}' identity '{}' during merge ({}); skipping.",
                                typeUid.toString(), recipeIdentity(recipe), broken.getClass().getName());
                    } catch (Throwable ignored) {
                        // Diagnostics are best effort; the skip itself is already recorded.
                    }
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

    /** Stable identity string that never calls the recipe's potentially hostile toString(). */
    private static String recipeIdentity(Object recipe) {
        if (recipe == null) {
            return "null";
        }
        return recipe.getClass().getName() + "@" + Integer.toHexString(System.identityHashCode(recipe));
    }
}
