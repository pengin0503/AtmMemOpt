package com.atmmemopt.mixin.startup;

import com.atmmemopt.opt.startup.AetherOptHelper;
import com.atmmemopt.opt.startup.ParallelJsonReloadHelper;
import com.google.gson.Gson;
import com.google.gson.JsonElement;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.server.packs.resources.SimpleJsonResourceReloadListener;
import net.minecraft.util.profiling.ProfilerFiller;
import org.slf4j.Logger;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Collections;
import java.util.Map;

/**
 * Module 37 + Module 43 (World Load / Reload):
 * - M37: Parallelizes JSON file reading and Gson parsing in
 *   {@code SimpleJsonResourceReloadListener.scanDirectory} for large resource directories.
 * - M43: Skips the unused full-recipe JSON parse in Aether's {@code RecipeReloadListener#prepare}
 *   (saves ~6.2s and hundreds of MB of garbage per datapack reload while preserving {@code apply()}).
 */
@Mixin(SimpleJsonResourceReloadListener.class)
public abstract class SimpleJsonReloadMixin {
    @Shadow
    @Final
    private static Logger LOGGER;

    @Inject(
            method = "prepare(Lnet/minecraft/server/packs/resources/ResourceManager;Lnet/minecraft/util/profiling/ProfilerFiller;)Ljava/util/Map;",
            at = @At("HEAD"),
            cancellable = true,
            require = 0
    )
    private void atmmemopt$skipUnusedAetherRecipePrepare(
            ResourceManager resourceManager,
            ProfilerFiller profiler,
            CallbackInfoReturnable<Map<ResourceLocation, JsonElement>> cir
    ) {
        if (AetherOptHelper.shouldSkipPrepare(this)) {
            cir.setReturnValue(Collections.emptyMap());
        }
    }

    @Inject(
            method = "scanDirectory(Lnet/minecraft/server/packs/resources/ResourceManager;Ljava/lang/String;Lcom/google/gson/Gson;Ljava/util/Map;)V",
            at = @At("HEAD"),
            cancellable = true,
            require = 0
    )
    private static void atmmemopt$parallelScanDirectory(
            ResourceManager resourceManager,
            String directory,
            Gson gson,
            Map<ResourceLocation, JsonElement> output,
            CallbackInfo ci
    ) {
        if (ParallelJsonReloadHelper.scanDirectoryParallel(resourceManager, directory, gson, output, LOGGER)) {
            ci.cancel();
        }
    }
}
