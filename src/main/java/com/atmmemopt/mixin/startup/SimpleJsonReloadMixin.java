package com.atmmemopt.mixin.startup;

import com.atmmemopt.opt.startup.ParallelJsonReloadHelper;
import com.google.gson.Gson;
import com.google.gson.JsonElement;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.server.packs.resources.SimpleJsonResourceReloadListener;
import org.slf4j.Logger;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Map;

/**
 * Module 37 (World Load / Reload): Parallelizes JSON file reading and Gson parsing in
 * {@code SimpleJsonResourceReloadListener.scanDirectory} for large resource directories
 * (e.g., recipes, advancements, loot modifiers, Aether recipes) while preserving exact
 * vanilla iteration order and error semantics.
 */
@Mixin(SimpleJsonResourceReloadListener.class)
public abstract class SimpleJsonReloadMixin {
    @Shadow
    @Final
    private static Logger LOGGER;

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
