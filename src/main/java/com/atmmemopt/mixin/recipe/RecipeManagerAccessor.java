package com.atmmemopt.mixin.recipe;

import com.google.common.collect.Multimap;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.item.crafting.RecipeType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.Map;

/** Module 32: accessors for the exact vanilla RecipeManager result fields. */
@Mixin(RecipeManager.class)
public interface RecipeManagerAccessor {
    @Accessor("byType")
    void atmmemopt$setByType(Multimap<RecipeType<?>, RecipeHolder<?>> value);

    @Accessor("byName")
    void atmmemopt$setByName(Map<ResourceLocation, RecipeHolder<?>> value);

    @Accessor("hasErrors")
    void atmmemopt$setHasErrors(boolean value);
}
