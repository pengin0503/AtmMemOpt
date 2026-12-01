package com.atmmemopt.mixin.jei;

import com.atmmemopt.opt.jei.JeiParallelAddRecipesHelper;
import com.atmmemopt.opt.jei.JeiTypedItemStackOptHelper;
import com.atmmemopt.opt.jei.JeiUidMemoizationHelper;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Modules 33/34 (Client, JEI): bounds the UID memoization cache and the shared addRecipes
 * thread pool to JEI's registration window.
 *
 * JEI performs subtype registration, ingredient registration, recipe registration and
 * runtime setup inside JeiStarter.start(). The HEAD opens a fresh window; RETURN and stop()
 * drop it on the normal path. For exceptional exits, {@link JeiStartObserverWindowMixin}
 * wraps the caller's startRunnable.run() in try/finally and closes the window there.
 */
@Mixin(targets = "mezz.jei.library.startup.JeiStarter", remap = false)
public class JeiRegistrationWindowMixin {
    @Inject(method = "start()V", at = @At("HEAD"), require = 0)
    private void atmmemopt$beginUidCacheWindow(CallbackInfo ci) {
        // Guard against a pool left over from an aborted previous window.
        JeiParallelAddRecipesHelper.endRegistration();
        JeiUidMemoizationHelper.beginRegistration();
        JeiTypedItemStackOptHelper.beginRegistration();
    }

    @Inject(method = "start()V", at = @At("RETURN"), require = 0)
    private void atmmemopt$endUidCacheWindow(CallbackInfo ci) {
        atmmemopt$closeRegistrationWindow();
    }

    @Inject(method = "stop()V", at = @At("HEAD"), require = 0)
    private void atmmemopt$endUidCacheWindowOnStop(CallbackInfo ci) {
        atmmemopt$closeRegistrationWindow();
    }

    private void atmmemopt$closeRegistrationWindow() {
        JeiParallelAddRecipesHelper.endRegistration();
        JeiUidMemoizationHelper.endRegistration();
        JeiTypedItemStackOptHelper.endRegistration();
        // M28: JEI's registration phase is the transient-allocation peak for
        // NormalizedTypedItem(Stack) instances. Once registration is over, drop cleared
        // weak refs and evict cold (one-shot / untouched-in-epoch) entries while retaining
        // hot entries that were looked up during registration.
        JeiTypedItemStackOptHelper.trimClearedEntries();
        JeiTypedItemStackOptHelper.shrinkColdEntries();
    }
}
