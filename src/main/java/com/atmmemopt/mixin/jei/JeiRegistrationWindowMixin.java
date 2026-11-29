package com.atmmemopt.mixin.jei;

import com.atmmemopt.opt.jei.JeiUidMemoizationHelper;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Module 33 (Client, JEI): bounds the UID memoization cache to JEI's registration window.
 *
 * JEI performs subtype registration, ingredient registration, recipe registration and
 * runtime setup inside JeiStarter.start(). The HEAD opens a fresh cache, RETURN drops it.
 * stop() also drops it on restart. If start() ever throws, the next begin still clears
 * everything, so stale entries can never be observed across reloads.
 */
@Mixin(targets = "mezz.jei.library.startup.JeiStarter", remap = false)
public class JeiRegistrationWindowMixin {
    @Inject(method = "start()V", at = @At("HEAD"), require = 0)
    private void atmmemopt$beginUidCacheWindow(CallbackInfo ci) {
        JeiUidMemoizationHelper.beginRegistration();
    }

    @Inject(method = "start()V", at = @At("RETURN"), require = 0)
    private void atmmemopt$endUidCacheWindow(CallbackInfo ci) {
        JeiUidMemoizationHelper.endRegistration();
    }

    @Inject(method = "stop()V", at = @At("HEAD"), require = 0)
    private void atmmemopt$endUidCacheWindowOnStop(CallbackInfo ci) {
        JeiUidMemoizationHelper.endRegistration();
    }
}
