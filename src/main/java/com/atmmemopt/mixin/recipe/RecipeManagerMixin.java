package com.atmmemopt.mixin.recipe;

import com.atmmemopt.opt.startup.RecipeParallelDecodeHelper;
import com.google.common.collect.ImmutableMap;
import com.google.common.collect.ImmutableMultimap;
import com.google.common.collect.Multimap;
import com.google.gson.JsonElement;
import com.google.gson.JsonParseException;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.resources.RegistryOps;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.util.profiling.ProfilerFiller;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.item.crafting.RecipeType;
import net.neoforged.neoforge.common.conditions.ConditionalOps;
import net.neoforged.neoforge.common.conditions.WithConditions;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Callable;

/**
 * Module 32: parallelize ONLY the per-resource DFU codec decode of vanilla
 * {@code RecipeManager.apply}; the assembly into byType/byName stays sequential and keeps
 * the vanilla builder/order/error semantics.
 *
 * Target is the typed {@code apply(Map, ResourceManager, ProfilerFiller)} overload, not the
 * synthetic erased bridge (the bridge forwards to the typed method).
 */
@Mixin(RecipeManager.class)
public abstract class RecipeManagerMixin {
    /** Same logger name as the vanilla RecipeManager LOGGER (LogUtils.getLogger()). */
    private static final Logger LOGGER = LoggerFactory.getLogger(RecipeManager.class);

    /** NeoForge-injected inherited helper that supplies the conditional-aware RegistryOps. */
    @Shadow
    protected final ConditionalOps<JsonElement> makeConditionalOps() {
        return null;
    }

    @Inject(
            method = "apply(Ljava/util/Map;Lnet/minecraft/server/packs/resources/ResourceManager;Lnet/minecraft/util/profiling/ProfilerFiller;)V",
            at = @At("HEAD"),
            cancellable = true,
            require = 0
    )
    private void atmmemopt$applyWithParallelDecode(
            Map<ResourceLocation, JsonElement> object,
            ResourceManager resourceManager,
            ProfilerFiller profiler,
            CallbackInfo ci
    ) {
        if (!RecipeParallelDecodeHelper.shouldUseParallel(object.size())) {
            return; // Exact vanilla path for small recipe sets.
        }
        ci.cancel();
        atmmemopt$applyBody(object);
    }

    private void atmmemopt$applyBody(Map<ResourceLocation, JsonElement> object) {
        RecipeManagerAccessor accessor = (RecipeManagerAccessor) (Object) this;
        accessor.atmmemopt$setHasErrors(false);

        ImmutableMultimap.Builder<RecipeType<?>, RecipeHolder<?>> builder = ImmutableMultimap.builder();
        ImmutableMap.Builder<ResourceLocation, RecipeHolder<?>> builder1 = ImmutableMap.builder();
        RegistryOps<JsonElement> registryops = this.makeConditionalOps();

        List<ResourceLocation> ids = new ArrayList<>(object.size());
        List<RecipeParallelDecodeHelper.Input<Optional<WithConditions<Recipe<?>>>>> inputs =
                new ArrayList<>(object.size());
        for (Map.Entry<ResourceLocation, JsonElement> entry : object.entrySet()) {
            ResourceLocation resourcelocation = entry.getKey();
            if (resourcelocation.getPath().startsWith("_")) {
                // NeoForge/Forge metadata filter: identical to vanilla apply().
                continue;
            }
            JsonElement json = entry.getValue();
            ids.add(resourcelocation);
            Callable<Optional<WithConditions<Recipe<?>>>> decoder =
                    () -> Recipe.CONDITIONAL_CODEC.parse(registryops, json).getOrThrow(JsonParseException::new);
            inputs.add(new RecipeParallelDecodeHelper.Input<>(
                    resourcelocation.toString(), atmmemopt$serializerType(json), decoder));
        }

        List<RecipeParallelDecodeHelper.Attempt<Optional<WithConditions<Recipe<?>>>>> attempts =
                RecipeParallelDecodeHelper.decodeAll(inputs, true);

        List<String> loadedIds = new ArrayList<>(attempts.size());
        boolean parallelUsed = false;
        int fallbackRetries = 0;
        for (int i = 0; i < attempts.size(); i++) {
            ResourceLocation resourcelocation = ids.get(i);
            RecipeParallelDecodeHelper.Attempt<Optional<WithConditions<Recipe<?>>>> attempt = attempts.get(i);
            if (attempt.parallelAttempted) {
                parallelUsed = true;
            }
            if (attempt.fallbackRetry) {
                fallbackRetries++;
            }
            try {
                Throwable decodeError = attempt.error;
                if (decodeError != null) {
                    // Vanilla throws these from the codec parse inside the same try block.
                    if (decodeError instanceof RuntimeException runtime) {
                        throw runtime;
                    }
                    if (decodeError instanceof Error error) {
                        throw error;
                    }
                    throw new RuntimeException(decodeError);
                }
                attempt.value.ifPresentOrElse(r -> {
                    Recipe<?> recipe = r.carrier();
                    RecipeHolder<?> recipeholder = new RecipeHolder<>(resourcelocation, recipe);
                    builder.put(recipe.getType(), recipeholder);
                    builder1.put(resourcelocation, recipeholder);
                    loadedIds.add(resourcelocation.toString());
                }, () -> LOGGER.debug("Skipping loading recipe {} as its conditions were not met", resourcelocation));
            } catch (IllegalArgumentException | JsonParseException jsonparseexception) {
                LOGGER.error("Parsing error loading recipe {}", resourcelocation, jsonparseexception);
            }
        }

        Multimap<RecipeType<?>, RecipeHolder<?>> byType = builder.build();
        Map<ResourceLocation, RecipeHolder<?>> byName = builder1.build();
        accessor.atmmemopt$setByType(byType);
        accessor.atmmemopt$setByName(byName);
        LOGGER.info("Loaded {} recipes", byType.size());
        RecipeParallelDecodeHelper.recordApply(loadedIds, parallelUsed, fallbackRetries);
    }

    /** Cheap, non-decoding read of the recipe serializer id used by the blocklist. */
    private static String atmmemopt$serializerType(JsonElement json) {
        try {
            if (json != null && json.isJsonObject()) {
                JsonElement type = json.getAsJsonObject().get("type");
                if (type != null && type.isJsonPrimitive()) {
                    return type.getAsString();
                }
            }
        } catch (RuntimeException ignored) {
            // Malformed JSON: let the real codec produce the vanilla error message.
        }
        return null;
    }
}
