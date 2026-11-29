package com.atmmemopt.mixin.nbt;

import com.atmmemopt.opt.nbt.NbtInternOptHelper;
import net.minecraft.nbt.StringTag;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Module 40b (RAM): Interns immutable {@code StringTag} instances with short values (<= 64 chars)
 * returned by {@code StringTag.valueOf(String)} in a bounded weak cache.
 */
@Mixin(StringTag.class)
public class StringTagInternMixin {
    @Inject(method = "valueOf", at = @At("RETURN"), cancellable = true)
    private static void atmmemopt$internStringTag(String data, CallbackInfoReturnable<StringTag> cir) {
        StringTag original = cir.getReturnValue();
        StringTag interned = NbtInternOptHelper.internStringTag(original);
        if (interned != original) {
            cir.setReturnValue(interned);
        }
    }
}
