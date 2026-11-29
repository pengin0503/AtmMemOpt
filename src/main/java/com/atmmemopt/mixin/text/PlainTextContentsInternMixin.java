package com.atmmemopt.mixin.text;

import com.atmmemopt.opt.text.LiteralContentsOptHelper;
import net.minecraft.network.chat.contents.PlainTextContents;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Module 40c (RAM): Interns short immutable {@code PlainTextContents.LiteralContents} instances
 * (<= 64 chars) returned by {@code PlainTextContents.create(String)} in a bounded weak cache.
 */
@Mixin(PlainTextContents.class)
public interface PlainTextContentsInternMixin {
    @Inject(method = "create", at = @At("RETURN"), cancellable = true, require = 0)
    private static void atmmemopt$internLiteral(String text, CallbackInfoReturnable<PlainTextContents> cir) {
        PlainTextContents original = cir.getReturnValue();
        PlainTextContents interned = LiteralContentsOptHelper.intern(original);
        if (interned != original) {
            cir.setReturnValue(interned);
        }
    }
}
