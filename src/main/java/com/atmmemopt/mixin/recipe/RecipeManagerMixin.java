package com.atmmemopt.mixin.recipe;

import com.atmmemopt.AtmMemOpt;
import com.atmmemopt.opt.startup.RecipeMemoizationHelper;
import com.atmmemopt.opt.startup.RecipeMemoizationPolicy;
import com.atmmemopt.opt.startup.RecipeParallelDecodeHelper;
import com.atmmemopt.opt.startup.RecipePredecodeSession;
import com.google.common.collect.Multimap;
import com.google.gson.JsonElement;
import com.google.gson.JsonParseException;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.DynamicOps;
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
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Callable;

/**
 * Modules 32 + 35: non-cancelling pre-decode + codec-parse substitution in vanilla
 * {@code RecipeManager.apply}.
 *
 * <p>Priority 2000 ensures our {@code @At("HEAD")} runs AFTER every other mod's HEAD hook
 * (BotanyPots 1000, SuperMartijn642CoreLib 1000, KubeJS Tweaks 1098, AlmostUnified 1099,
 * Deimos 1100, KubeJS 1100), so we decode the exact post-KubeJS / post-AlmostUnified recipe
 * map after KubeJS has bound its tags.
 *
 * <p>Critically, we NEVER call {@code ci.cancel()}. Vanilla {@code RecipeManager.apply} runs
 * to completion, so every mid-method and tail mixin in the modpack (Cucumber, owo-lib
 * remainders, EnderIO AlloySmelter inheritance, Universal Sawmill recipe generation, KubeJS
 * TAIL, AlmostUnified TAIL, Bookshelf RETURN, ModernFix error shortening) executes normally.
 * Inside the vanilla loop, only {@code Recipe.CONDITIONAL_CODEC.parse(...)} is wrapped to
 * serve the pre-decoded {@link DataResult} (or rethrow the exact decode exception inside
 * vanilla's try/catch).
 */
@Mixin(value = RecipeManager.class, priority = 2000)
public abstract class RecipeManagerMixin {
    @Unique
    private static final String APPLY_METHOD =
            "apply(Ljava/util/Map;Lnet/minecraft/server/packs/resources/ResourceManager;"
                    + "Lnet/minecraft/util/profiling/ProfilerFiller;)V";

    @Unique
    private static final ThreadLocal<RecipePredecodeSession<Optional<WithConditions<Recipe<?>>>>>
            ATMMEMOPT$ACTIVE_PREDECODE = new ThreadLocal<>();

    /** Vanilla field: the same lookup provider used by makeConditionalOps() (tags included). */
    @Shadow
    private HolderLookup.Provider registries;

    @Shadow
    private Multimap<RecipeType<?>, RecipeHolder<?>> byType;

    @Shadow
    private Map<ResourceLocation, RecipeHolder<?>> byName;

    @Inject(method = APPLY_METHOD, at = @At("HEAD"), require = 0)
    private void atmmemopt$predecodeApply(
            Map<ResourceLocation, JsonElement> object,
            ResourceManager resourceManager,
            ProfilerFiller profiler,
            CallbackInfo ci
    ) {
        // Clear any stale session left by an uncaught Error in an earlier apply.
        ATMMEMOPT$ACTIVE_PREDECODE.remove();

        boolean memo = RecipeMemoizationHelper.isEnabled();
        boolean parallelConfig = RecipeParallelDecodeHelper.isParallelEnabled();
        boolean largeEnough = RecipeParallelDecodeHelper.shouldUseParallel(object.size());
        // Preserve M32's guarantee: small recipe sets always use the exact vanilla path,
        // even when M35 is enabled.
        if (!largeEnough || (!memo && !parallelConfig)) {
            return;
        }
        boolean parallelEnabled = parallelConfig && largeEnough;
        RecipePredecodeSession<Optional<WithConditions<Recipe<?>>>> session =
                atmmemopt$buildPredecodeSession(object, resourceManager, memo, parallelEnabled);
        ATMMEMOPT$ACTIVE_PREDECODE.set(session);
    }

    @SuppressWarnings("unchecked")
    @WrapOperation(
            method = APPLY_METHOD,
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/mojang/serialization/Codec;parse(Lcom/mojang/serialization/DynamicOps;Ljava/lang/Object;)Lcom/mojang/serialization/DataResult;"
            ),
            require = 0
    )
    private <T> DataResult<T> atmmemopt$usePredecodedRecipe(
            Codec<T> codec,
            DynamicOps<Object> ops,
            Object input,
            Operation<DataResult<T>> original
    ) {
        RecipePredecodeSession<Optional<WithConditions<Recipe<?>>>> session = ATMMEMOPT$ACTIVE_PREDECODE.get();
        if (session == null) {
            return original.call(codec, ops, input);
        }
        RecipeParallelDecodeHelper.Attempt<Optional<WithConditions<Recipe<?>>>> attempt =
                session.pollIfMatches(input);
        if (attempt == null) {
            // Fail closed: if another mod mutated the map or order diverged, decode live.
            return original.call(codec, ops, input);
        }
        Throwable decodeError = attempt.error;
        if (decodeError != null) {
            if (decodeError instanceof RuntimeException runtime) {
                throw runtime;
            }
            if (decodeError instanceof Error error) {
                throw error;
            }
            throw new RuntimeException(decodeError);
        }
        return (DataResult<T>) DataResult.success(attempt.value);
    }

    @WrapMethod(method = APPLY_METHOD, require = 0)
    private void atmmemopt$ensurePredecodeCleanup(
            Map<ResourceLocation, JsonElement> object,
            ResourceManager resourceManager,
            ProfilerFiller profiler,
            Operation<Void> original
    ) {
        boolean completedNormally = false;
        try {
            original.call(object, resourceManager, profiler);
            completedNormally = true;
        } finally {
            atmmemopt$finishPredecodeApply(completedNormally);
        }
    }

    @Unique
    private void atmmemopt$finishPredecodeApply(boolean completedNormally) {
        RecipePredecodeSession<Optional<WithConditions<Recipe<?>>>> session = ATMMEMOPT$ACTIVE_PREDECODE.get();
        ATMMEMOPT$ACTIVE_PREDECODE.remove();
        if (session == null || !completedNormally) {
            return;
        }

        Map<ResourceLocation, RecipeHolder<?>> finalByName = this.byName;
        List<String> loadedIds = new ArrayList<>(finalByName != null ? finalByName.size() : 0);
        if (finalByName != null) {
            for (ResourceLocation id : finalByName.keySet()) {
                loadedIds.add(id.toString());
            }
        }
        int finalLoaded = this.byType != null ? this.byType.size() : loadedIds.size();

        RecipeParallelDecodeHelper.recordApply(loadedIds, session.parallelUsed(), session.fallbackRetries());
        // Identical for memo ON/OFF: lets /atmmemopt status compare recipe collections.
        RecipeMemoizationHelper.recordPrecomputedFingerprint(session.fingerprintHex());
        AtmMemOpt.LOGGER.info(
                "[AtmMemOpt] M32/M35 apply: inputs={} predecoded={} finalLoaded={} workerEmpties={} recovered={} "
                        + "confirmedSkips={} fallbackRetries={} blocklistedTypes={} liveFallbacks={}",
                session.inputCount(), session.predecodedLoaded(), finalLoaded,
                RecipeParallelDecodeHelper.getLastWorkerEmpties(),
                RecipeParallelDecodeHelper.getLastRecovered(),
                RecipeParallelDecodeHelper.getLastConfirmedSkips(),
                session.fallbackRetries(), RecipeParallelDecodeHelper.getLearnedBlocklistSize(),
                session.liveFallbacks());
    }

    @Unique
    @SuppressWarnings("unchecked")
    private RecipePredecodeSession<Optional<WithConditions<Recipe<?>>>> atmmemopt$buildPredecodeSession(
            Map<ResourceLocation, JsonElement> object,
            ResourceManager resourceManager,
            boolean memoEnabled,
            boolean parallelEnabled
    ) {
        RegistryOps<JsonElement> registryops =
                ((ContextAwareReloadListenerInvoker) (Object) this).atmmemopt$makeConditionalOps();

        // Global key computation happens on the calling thread before any decode. A null key
        // (unknown tags/scripts/etc.) means "decode everything fresh, cache nothing".
        String globalKey = memoEnabled ? RecipeMemoizationHelper.globalKey(this.registries, resourceManager) : null;
        boolean useMemo = RecipeMemoizationPolicy.canMemoize(
                object.size(), RecipeMemoizationHelper.getMaxEntries(), globalKey != null);

        int activeCount = 0;
        for (ResourceLocation rl : object.keySet()) {
            if (!rl.getPath().startsWith("_")) {
                activeCount++;
            }
        }
        RecipeMemoizationPolicy.IncrementalFingerprint fingerprint =
                new RecipeMemoizationPolicy.IncrementalFingerprint(activeCount);
        MessageDigest recipeDigest = useMemo ? RecipeMemoizationPolicy.newSha256Digest() : null;
        byte[] digestIntBuf = useMemo ? new byte[4] : null;

        List<Object> expectedInputs = new ArrayList<>(activeCount);
        List<RecipeParallelDecodeHelper.Input<Optional<WithConditions<Recipe<?>>>>> inputs =
                new ArrayList<>(activeCount);
        List<String> memoKeys = new ArrayList<>(activeCount);
        List<RecipeParallelDecodeHelper.Attempt<Optional<WithConditions<Recipe<?>>>>> cached =
                new ArrayList<>(Collections.nCopies(activeCount, null));

        int index = 0;
        for (Map.Entry<ResourceLocation, JsonElement> entry : object.entrySet()) {
            ResourceLocation resourcelocation = entry.getKey();
            if (resourcelocation.getPath().startsWith("_")) {
                // NeoForge/Forge metadata filter: identical to vanilla apply().
                continue;
            }
            JsonElement json = entry.getValue();
            String id = resourcelocation.toString();
            expectedInputs.add(json);
            String jsonText = json == null ? "<null>" : json.toString();
            byte[] jsonUtf8 = jsonText.getBytes(StandardCharsets.UTF_8);
            fingerprint.updateEntry(id, jsonUtf8);

            String memoKey = null;
            if (useMemo && !RecipeMemoizationPolicy.hasConditionalContent(jsonText)) {
                memoKey = RecipeMemoizationPolicy.recipeKey(
                        globalKey, index, id,
                        RecipeMemoizationPolicy.sha256SingleUtf8Hex(recipeDigest, digestIntBuf, jsonUtf8));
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
        String fingerprintHex = fingerprint.finishHex();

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

        List<RecipeParallelDecodeHelper.Attempt<Optional<WithConditions<Recipe<?>>>>> attempts =
                RecipeParallelDecodeHelper.decodeAll(inputs, useParallel, value -> value.isEmpty());

        int count = expectedInputs.size();
        RecipeParallelDecodeHelper.Attempt<Optional<WithConditions<Recipe<?>>>>[] aligned =
                new RecipeParallelDecodeHelper.Attempt[count];
        boolean parallelUsed = false;
        int fallbackRetries = 0;
        int predecodedLoaded = 0;
        int miss = 0;
        for (int i = 0; i < count; i++) {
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
            if (attempt.error == null && attempt.value != null && attempt.value.isPresent()) {
                predecodedLoaded++;
            }
            aligned[i] = attempt;
        }

        return new RecipePredecodeSession<>(
                expectedInputs.toArray(new Object[0]),
                aligned,
                fingerprintHex,
                parallelUsed,
                fallbackRetries,
                predecodedLoaded
        );
    }

    /** Cheap, non-decoding read of the recipe serializer id used by the blocklist. */
    @Unique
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
