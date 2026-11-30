package com.atmmemopt.mixin.recipe;

import com.atmmemopt.AtmMemOpt;
import com.atmmemopt.opt.startup.RecipeMemoizationHelper;
import com.atmmemopt.opt.startup.RecipeMemoizationPolicy;
import com.atmmemopt.opt.startup.RecipeParallelDecodeHelper;
import com.google.common.collect.ImmutableMap;
import com.google.common.collect.ImmutableMultimap;
import com.google.common.collect.Multimap;
import com.google.gson.JsonElement;
import com.google.gson.JsonParseException;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.resources.RegistryOps;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.util.profiling.ProfilerFiller;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.item.crafting.RecipeType;
import net.neoforged.neoforge.common.conditions.WithConditions;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Callable;

/**
 * Modules 32 + 35: a single HEAD injector into vanilla {@code RecipeManager.apply} with two
 * bodies sharing the same sequential assembly loop.
 *
 * M32 parallelizes ONLY the per-resource DFU decode; M35 memoizes those decode results in-JVM.
 * Lookup happens on the calling thread before decode, so both the parallel path and the
 * sequential fallback path are covered. Before parallel dispatch, the shared ConditionContext's
 * tag cache is warmed on the calling thread: its unsynchronized lazy init races with worker-side
 * condition evaluation, so completing it up front (and publishing it via executor submission)
 * lets every worker see the full tag map. If warm-up fails, the whole apply decodes sequentially.
 * Empty worker results (the vanilla condition-skip marker) are re-verified once on the calling
 * thread to recover recipes silently lost to any other worker-side misjudgment.
 * Results are always consumed in original entry order,
 * with vanilla builder/order/error semantics; when both modules are disabled the injector
 * returns immediately and the exact vanilla method runs.
 *
 * Target is the typed {@code apply(Map, ResourceManager, ProfilerFiller)} overload, not the
 * synthetic erased bridge (the bridge forwards to the typed method).
 */
@Mixin(RecipeManager.class)
public abstract class RecipeManagerMixin {
    /** Same logger name as the vanilla RecipeManager LOGGER (LogUtils.getLogger()). */
    private static final Logger LOGGER = LoggerFactory.getLogger(RecipeManager.class);

    /** Vanilla field: the same lookup provider used by makeConditionalOps() (tags included). */
    @Shadow
    private HolderLookup.Provider registries;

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
        boolean memo = RecipeMemoizationHelper.isEnabled();
        boolean largeEnough = RecipeParallelDecodeHelper.shouldUseParallel(object.size());
        // Preserve M32's guarantee: small recipe sets always use the exact vanilla path,
        // even when M35 is enabled.
        if (!largeEnough || (!memo && !RecipeParallelDecodeHelper.isParallelEnabled())) {
            return;
        }
        boolean parallel = RecipeParallelDecodeHelper.isParallelEnabled() && largeEnough;
        ci.cancel();
        atmmemopt$applyBody(object, resourceManager, memo, parallel);
    }

    private void atmmemopt$applyBody(
            Map<ResourceLocation, JsonElement> object,
            ResourceManager resourceManager,
            boolean memoEnabled,
            boolean parallelEnabled
    ) {
        RecipeManagerAccessor accessor = (RecipeManagerAccessor) (Object) this;
        accessor.atmmemopt$setHasErrors(false);

        ImmutableMultimap.Builder<RecipeType<?>, RecipeHolder<?>> builder = ImmutableMultimap.builder();
        ImmutableMap.Builder<ResourceLocation, RecipeHolder<?>> builder1 = ImmutableMap.builder();
        RegistryOps<JsonElement> registryops = ((ContextAwareReloadListenerInvoker) (Object) this).atmmemopt$makeConditionalOps();

        // Global key computation happens on the main thread before any decode. A null key
        // (unknown tags/scripts/etc.) means "decode everything fresh, cache nothing".
        String globalKey = memoEnabled ? RecipeMemoizationHelper.globalKey(this.registries, resourceManager) : null;
        boolean useMemo = RecipeMemoizationPolicy.canMemoize(
                object.size(), RecipeMemoizationHelper.getMaxEntries(), globalKey != null);

        List<String> fingerprintLines = new ArrayList<>(object.size());
        List<ResourceLocation> ids = new ArrayList<>(object.size());
        List<RecipeParallelDecodeHelper.Input<Optional<WithConditions<Recipe<?>>>>> inputs =
                new ArrayList<>(object.size());
        List<String> memoKeys = new ArrayList<>(object.size());
        List<RecipeParallelDecodeHelper.Attempt<Optional<WithConditions<Recipe<?>>>>> cached =
                new ArrayList<>(Collections.nCopies(object.size(), null));

        int index = 0;
        for (Map.Entry<ResourceLocation, JsonElement> entry : object.entrySet()) {
            ResourceLocation resourcelocation = entry.getKey();
            if (resourcelocation.getPath().startsWith("_")) {
                // NeoForge/Forge metadata filter: identical to vanilla apply().
                continue;
            }
            JsonElement json = entry.getValue();
            String id = resourcelocation.toString();
            ids.add(resourcelocation);
            String jsonText = json == null ? "<null>" : json.toString();
            fingerprintLines.add(id + "\u0000" + jsonText);

            String memoKey = null;
            if (useMemo && !RecipeMemoizationPolicy.hasConditionalContent(jsonText)) {
                memoKey = RecipeMemoizationPolicy.recipeKey(
                        globalKey, index, id, RecipeMemoizationPolicy.sha256Hex(
                                Collections.singletonList(jsonText)));
                Optional<RecipeMemoizationHelper.Cached> hit = RecipeMemoizationHelper.lookup(memoKey);
                if (hit.isPresent()) {
                    cached.set(index, RecipeParallelDecodeHelper.Attempt.cached(hit.get().decoded));
                    index++;
                    continue; // Exact decoded value reused; no DFU work.
                }
            }
            Callable<Optional<WithConditions<Recipe<?>>>> decoder =
                    () -> Recipe.CONDITIONAL_CODEC.parse(registryops, json).getOrThrow(JsonParseException::new);
            inputs.add(new RecipeParallelDecodeHelper.Input<>(id, atmmemopt$serializerType(json), decoder));
            memoKeys.add(memoKey);
            index++;
        }

        boolean useParallel = parallelEnabled && !inputs.isEmpty();
        if (useParallel) {
            try {
                // One call fully initializes the shared tag map; executor submission below
                // publishes the completed map to every worker before conditions are evaluated.
                ((ContextAwareReloadListenerInvoker) (Object) this).atmmemopt$getConditionContext()
                        .getAllTags(Registries.ITEM);
            } catch (RuntimeException warmupError) {
                AtmMemOpt.LOGGER.warn(
                        "[AtmMemOpt] M32: ConditionContext tag warm-up failed; decoding this apply sequentially.",
                        warmupError);
                useParallel = false;
            }
        }

        // Optional.empty() is the vanilla "conditions not met" skip marker. A worker that
        // misjudges lazily-initialized thread-sensitive state returns this silently instead of
        // throwing, so re-verify every worker-produced empty on the calling thread. The final
        // attempt values (possibly recovered) are what the memo store and assembly loop read.
        List<RecipeParallelDecodeHelper.Attempt<Optional<WithConditions<Recipe<?>>>>> attempts =
                RecipeParallelDecodeHelper.decodeAll(inputs, useParallel, value -> value.isEmpty());

        List<String> loadedIds = new ArrayList<>(ids.size());
        boolean parallelUsed = false;
        int fallbackRetries = 0;
        int miss = 0;
        for (int i = 0; i < ids.size(); i++) {
            ResourceLocation resourcelocation = ids.get(i);
            RecipeParallelDecodeHelper.Attempt<Optional<WithConditions<Recipe<?>>>> attempt = cached.get(i);
            if (attempt == null) {
                attempt = attempts.get(miss++);
                String memoKey = memoKeys.get(miss - 1);
                if (memoKey != null && attempt.error == null) {
                    // Fail closed: never cache a decode failure. Empty Optional is the SKIP marker.
                    RecipeMemoizationHelper.store(memoKey, attempt.value);
                }
            }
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
        // Identical for memo ON/OFF: lets /atmmemopt status compare recipe collections.
        RecipeMemoizationHelper.recordFingerprint(fingerprintLines);
        // One INFO line per replaced-body apply so latest.log alone can verify the fix.
        AtmMemOpt.LOGGER.info(
                "[AtmMemOpt] M32/M35 apply: inputs={} loaded={} workerEmpties={} recovered={} "
                        + "confirmedSkips={} fallbackRetries={} blocklistedTypes={}",
                ids.size(), loadedIds.size(),
                RecipeParallelDecodeHelper.getLastWorkerEmpties(),
                RecipeParallelDecodeHelper.getLastRecovered(),
                RecipeParallelDecodeHelper.getLastConfirmedSkips(),
                fallbackRetries, RecipeParallelDecodeHelper.getLearnedBlocklistSize());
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
