package com.atmmemopt.mixin.startup;

import com.atmmemopt.opt.startup.KubeJsSkipLogHelper;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Module 29: Suppresses KubeJS RecipesKubeEvent#infoSkip(String) per-recipe log spam
 * (11,000+ synchronous Log4j2 writes on the main thread during ATM10 datapack load, ~3-4s).
 */
@Mixin(targets = "dev.latvian.mods.kubejs.recipe.RecipesKubeEvent", remap = false)
public class KubeJsRecipeLogMixin {
    @Inject(method = "infoSkip", at = @At("HEAD"), cancellable = true, require = 0)
    private void atmmemopt$suppressInfoSkipSpam(String message, CallbackInfo ci) {
        KubeJsSkipLogHelper.recordSuppressed();
        ci.cancel();
    }
}
