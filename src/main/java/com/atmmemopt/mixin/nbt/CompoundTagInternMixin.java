package com.atmmemopt.mixin.nbt;

import com.atmmemopt.opt.nbt.NbtInternOptHelper;
import net.minecraft.nbt.CompoundTag;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/**
 * Module 40a (RAM): Interns short NBT map keys (<= 64 chars) passed to {@code CompoundTag#put}
 * within a bounded cache, eliminating millions of duplicate key {@code String} instances across
 * chunks, BlockEntities, ItemStacks, and recipes.
 */
@Mixin(CompoundTag.class)
public class CompoundTagInternMixin {
    @ModifyVariable(method = "put", at = @At("HEAD"), argsOnly = true, ordinal = 0)
    private String atmmemopt$internKey(String key) {
        return NbtInternOptHelper.internKey(key);
    }
}
