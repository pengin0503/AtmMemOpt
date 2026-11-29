package com.atmmemopt.mixin.startup;

import com.atmmemopt.opt.startup.KubeJsAssetValidationHelper;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.nio.file.Path;

/**
 * Module 36 (Startup / Disk I/O, KubeJS): Skips {@code KubeFileResourcePack.scanForInvalidFiles},
 * a dev-time filename validator that synchronously walks all 2,094+ files under
 * {@code kubejs/assets/} and {@code kubejs/data/} (~5.2s on every ATM10 launch) with zero
 * gameplay or resource-loading side effects.
 */
@Mixin(targets = "dev.latvian.mods.kubejs.script.data.KubeFileResourcePack", remap = false)
public class KubeJsAssetValidationMixin {
    @Inject(method = "scanForInvalidFiles", at = @At("HEAD"), cancellable = true, require = 0)
    private static void atmmemopt$skipInvalidFileScan(String pathName, Path path, CallbackInfo ci) {
        KubeJsAssetValidationHelper.recordScanSkipped();
        ci.cancel();
    }
}
