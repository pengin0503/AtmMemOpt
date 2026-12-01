package com.atmmemopt.mixin.datamap;

import com.atmmemopt.AtmMemOpt;
import com.atmmemopt.mixin.recipe.ContextAwareReloadListenerInvoker;
import com.atmmemopt.opt.startup.DataMapPreparseGuardContext;
import com.atmmemopt.opt.startup.DataMapPreparseHelper;
import com.atmmemopt.opt.startup.DataMapPreparseSession;
import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.mojang.serialization.Codec;
import com.mojang.serialization.JsonOps;
import net.minecraft.core.Registry;
import net.minecraft.resources.FileToIdConverter;
import net.minecraft.resources.RegistryOps;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.util.profiling.ProfilerFiller;
import net.neoforged.neoforge.common.conditions.ConditionalOps;
import net.neoforged.neoforge.common.conditions.ICondition;
import net.neoforged.neoforge.registries.DataMapLoader;
import net.neoforged.neoforge.registries.RegistryManager;
import net.neoforged.neoforge.registries.datamaps.DataMapFile;
import net.neoforged.neoforge.registries.datamaps.DataMapType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.io.Reader;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Module 46 (default ON): non-cancelling pre-parse of {@link DataMapLoader}'s prepare phase.
 *
 * <p>The vanilla sequential {@code load(ResourceManager, ProfilerFiller)} body still runs and
 * remains the only code that builds/retains the per-registry {@code LoadResult} maps. This
 * mixin only:
 * <ol>
 *   <li>on the loading thread, builds a {@code ConditionalOps} with a fail-closed guard
 *       context (the shared {@code ConditionContext} is never warmed or mutated during a
 *       prepare, because TagManager's result is still the previous reload's at that point);</li>
 *   <li>locates the same resource stacks and pre-parses the exact
 *       {@code JsonParser.parseReader -> codec.decode(...).getOrThrow()} body on the shared
 *       bounded daemon pool;</li>
 *   <li>at the private {@code readData} entry point, serves the ordered parsed list only
 *       when the resource stack is identity- and order-identical and <em>every</em> file
 *       parsed successfully. Otherwise the vanilla method body runs, so malformed JSON
 *       logging/skips are byte-for-byte vanilla.</li>
 * </ol>
 *
 * <p>No worker touches {@code results}, registries, tags, conditions, static caches, the
 * profiler or any other shared mutable state. Any pre-parse exception is captured per file;
 * a unit containing an exception is dropped and re-run sequentially by vanilla.
 */
@Mixin(value = DataMapLoader.class, remap = false)
public abstract class DataMapLoaderMixin {
    @Unique
    private static final String LOAD_METHOD =
            "load(Lnet/minecraft/server/packs/resources/ResourceManager;"
                    + "Lnet/minecraft/util/profiling/ProfilerFiller;)Ljava/util/Map;";

    @Unique
    private static final String READ_DATA_METHOD =
            "readData(Lnet/minecraft/resources/RegistryOps;"
                    + "Lnet/neoforged/neoforge/registries/datamaps/DataMapType;"
                    + "Lnet/minecraft/resources/ResourceKey;"
                    + "Ljava/util/List;)Ljava/util/List;";

    /**
     * Per-load cache, scoped to the thread running the vanilla sequential load. This mirrors
     * M32's ACTIVE_PREDECODE ThreadLocal and is cleared at HEAD+RETURN of {@code load}.
     */
    @Unique
    private static final ThreadLocal<DataMapPreparseSession> ATMMEMOPT$ACTIVE_PREPARSE =
            new ThreadLocal<>();

    /**
     * Per-thread "a caller interrupt was cleared and must be restored" flag. Kept in a
     * {@link ThreadLocal} like {@link #ATMMEMOPT$ACTIVE_PREPARSE}: the same loader's {@code load}
     * may be entered from more than one thread, so an instance field could be clobbered by another
     * thread or restored on the wrong thread.
     */
    @Unique
    private static final ThreadLocal<Boolean> ATMMEMOPT$RESTORE_INTERRUPT =
            ThreadLocal.withInitial(() -> false);

    /**
     * Re-entrancy guard while {@link #atmmemopt$replayReadData} delegates individual fallback
     * files in a partially-replayed unit to vanilla {@code readData}.
     */
    @Unique
    private static final ThreadLocal<Boolean> ATMMEMOPT$IN_PARTIAL_FALLBACK =
            ThreadLocal.withInitial(() -> false);

    @Shadow(remap = false)
    private static <T, R> List<DataMapFile<T, R>> readData(
            RegistryOps<JsonElement> ops,
            DataMapType<R, T> attachmentType,
            ResourceKey<Registry<R>> registryKey,
            List<Resource> resources
    ) {
        throw new AssertionError();
    }

    @Inject(method = LOAD_METHOD, at = @At("HEAD"), require = 0, remap = false)
    private void atmmemopt$preparseBeforeLoad(
            ResourceManager manager, ProfilerFiller profiler,
            CallbackInfoReturnable<Map> ci) {
        ATMMEMOPT$ACTIVE_PREPARSE.remove();
        ATMMEMOPT$RESTORE_INTERRUPT.remove();
        ATMMEMOPT$IN_PARTIAL_FALLBACK.remove();
        if (!DataMapPreparseHelper.isEnabled()) {
            return;
        }
        try {
            DataMapPreparseSession session = atmmemopt$buildSession(manager);
            if (session != null) {
                ATMMEMOPT$ACTIVE_PREPARSE.set(session);
            }
        } catch (RuntimeException failure) {
            DataMapPreparseHelper.debug(
                    "[AtmMemOpt] M46: pre-parse setup failed; using the exact vanilla sequential load.", failure);
            DataMapPreparseHelper.recordSessionAborted();
        }
    }

    @WrapMethod(method = LOAD_METHOD, require = 0, remap = false)
    private Map atmmemopt$ensureLoadCleanup(
            ResourceManager manager, ProfilerFiller profiler,
            Operation<Map> original) {
        try {
            return original.call(manager, profiler);
        } finally {
            atmmemopt$cleanupAfterLoad();
        }
    }

    @Unique
    private static void atmmemopt$cleanupAfterLoad() {
        DataMapPreparseSession session = ATMMEMOPT$ACTIVE_PREPARSE.get();
        if (session != null) {
            AtmMemOpt.LOGGER.info(
                    "[AtmMemOpt] M46 DataMap prepare-only pre-parse: cachedUnits={} hookCalls={} "
                            + "replayedFiles={} partialUnits={} partialReplayed={} partialFallback={} "
                            + "misses={} (fallback/skip counts in /atmmemopt status detail)",
                    session.unitCount(), session.hookCalls(), session.replayedFiles(),
                    session.partialUnits(), session.partialReplayedFiles(), session.partialFallbackFiles(),
                    session.misses());
        }
        ATMMEMOPT$ACTIVE_PREPARSE.remove();
        ATMMEMOPT$IN_PARTIAL_FALLBACK.remove();
        boolean restoreInterrupt = ATMMEMOPT$RESTORE_INTERRUPT.get();
        ATMMEMOPT$RESTORE_INTERRUPT.remove();
        if (restoreInterrupt) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * Substitutes pre-parsed results at the pure {@code readData} entry point. On a full hit,
     * returns a fresh mutable list of all pre-parsed entries. On a partial hit (Wave 30),
     * replays clean slots and delegates each fallback slot to vanilla {@code readData} in
     * exact original order, preserving vanilla's per-file condition evaluation and error
     * logging/skip semantics. On a miss, the original body runs unchanged.
     */
    @Inject(method = READ_DATA_METHOD, at = @At("HEAD"), cancellable = true, require = 0, remap = false)
    private static void atmmemopt$replayReadData(
            RegistryOps<JsonElement> ops,
            DataMapType<?, ?> attachmentType,
            ResourceKey<?> registryKey,
            List<Resource> resources,
            CallbackInfoReturnable<List> cir
    ) {
        if (ATMMEMOPT$IN_PARTIAL_FALLBACK.get()) {
            return;
        }
        DataMapPreparseSession session = ATMMEMOPT$ACTIVE_PREPARSE.get();
        if (session == null || resources == null) {
            return;
        }
        session.recordHookCall();
        // Resource wrappers are recreated by every listResourceStacks() call; the shared
        // PackResources instance plus stack order is the stable input identity.
        List<Object> identityKeys = atmmemopt$identityKeys(resources);
        DataMapPreparseSession.ReplayPlan plan = identityKeys != null
                ? session.findReplayPlan(registryKey, attachmentType, identityKeys)
                : null;
        if (plan != null) {
            if (!plan.isPartial()) {
                session.recordReplay(plan.replayedCount());
                DataMapPreparseHelper.recordReplayedFiles(plan.replayedCount());
                cir.setReturnValue(plan.toMutableList());
                return;
            }
            List<Object> result = new ArrayList<>(resources.size());
            for (int i = 0; i < resources.size(); i++) {
                Object slot = plan.slot(i);
                if (slot != null) {
                    result.add(slot);
                } else {
                    ATMMEMOPT$IN_PARTIAL_FALLBACK.set(true);
                    try {
                        @SuppressWarnings({"rawtypes", "unchecked"})
                        List<?> single = readData(
                                ops,
                                (DataMapType) attachmentType,
                                (ResourceKey) registryKey,
                                List.of(resources.get(i)));
                        if (single != null) {
                            result.addAll(single);
                        }
                    } finally {
                        ATMMEMOPT$IN_PARTIAL_FALLBACK.remove();
                    }
                }
            }
            session.recordPartialReplay(plan.replayedCount(), plan.fallbackCount());
            DataMapPreparseHelper.recordPartialReplay(plan.replayedCount(), plan.fallbackCount());
            cir.setReturnValue(result);
            return;
        }
        session.recordMiss();
        if (session.misses() == 1) {
            AtmMemOpt.LOGGER.info(
                    "[AtmMemOpt] M46 first replay miss: registry={} attachment={} resources={} "
                            + "cachedIdentitySize={}",
                    registryKey, attachmentType, resources.size(),
                    session.unitIdentitySize(registryKey, attachmentType));
        }
        DataMapPreparseHelper.recordFallbackFiles(resources.size());
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    @Unique
    private DataMapPreparseSession atmmemopt$buildSession(ResourceManager manager) {
        ContextAwareReloadListenerInvoker invoker = (ContextAwareReloadListenerInvoker) (Object) this;
        ConditionalOps<JsonElement> ops;
        List<ResourceKey<? extends Registry<?>>> registries;
        try {
            // Deliberately do NOT use the shared ConditionContext here. Its loadedTags field
            // is initialized once from TagManager.getResult(), which is still the previous
            // reload's (or empty) during every listener prepare. Warming it would poison the
            // same context that RecipeManager.apply uses after the barrier with stale tags.
            // Workers get a guard context that fails closed on any tag-condition access; such
            // units are re-run by the exact sequential readData with the real context.
            ICondition.IContext guard = DataMapPreparseGuardContext.INSTANCE;
            ops = new ConditionalOps<>(
                    invoker.atmmemopt$getRegistryLookup().createSerializationContext(JsonOps.INSTANCE),
                    guard);
            registries = invoker.atmmemopt$getRegistryLookup().listRegistries().toList();
        } catch (RuntimeException failure) {
            DataMapPreparseHelper.debug(
                    "[AtmMemOpt] M46: pre-parse setup failed; using the exact vanilla sequential load.",
                    failure);
            DataMapPreparseHelper.recordSessionAborted();
            return null;
        }

        List<DataMapPreparseHelper.UnitSpec> specs = new ArrayList<>();
        List<DataMapPreparseHelper.Input<Object>> inputs = new ArrayList<>();
        for (ResourceKey<? extends Registry<?>> registryKey : registries) {
            try {
                FileToIdConverter fileToId = FileToIdConverter.json(
                        DataMapLoader.PATH + "/" + DataMapLoader.getFolderLocation(registryKey.location()));
                for (var entry : fileToId.listMatchingResourceStacks(manager).entrySet()) {
                    net.minecraft.resources.ResourceLocation attachmentId =
                            fileToId.fileToId(entry.getKey());
                    DataMapType<?, ?> attachment = RegistryManager.getDataMap(
                            (ResourceKey) registryKey, attachmentId);
                    if (attachment == null) {
                        // Vanilla logs the warn for this file in its own loop; do not duplicate it.
                        continue;
                    }
                    List<Resource> resources = entry.getValue();
                    if (resources == null || resources.isEmpty()) {
                        continue;
                    }
                    Codec<DataMapFile<?, ?>> codec;
                    try {
                        codec = (Codec) DataMapFile.codec((ResourceKey) registryKey, attachment);
                    } catch (RuntimeException codecFailure) {
                        // Let the stock sequential readData produce the exact error/log.
                        continue;
                    }
                    List<Object> identityKeys = atmmemopt$identityKeys(resources);
                    if (identityKeys == null) {
                        continue;
                    }
                    int start = inputs.size();
                    for (Resource resource : resources) {
                        inputs.add(new DataMapPreparseHelper.Input<>(
                                attachmentId + "@" + registryKey.location(),
                                () -> atmmemopt$parseOne(codec, ops, resource)));
                    }
                    specs.add(new DataMapPreparseHelper.UnitSpec(
                            registryKey, attachment, identityKeys,
                            start, resources.size()));
                }
            } catch (RuntimeException locateFailure) {
                // A locating failure must not change vanilla behavior: vanilla's own loop
                // will hit the same call and surface it. Units collected so far stay valid
                // because replay is guarded by registry/attachment/resource identity.
                DataMapPreparseHelper.debug(
                        "[AtmMemOpt] M46: pre-scan of registry " + registryKey.location()
                                + " failed; only identity-matched units will replay.", locateFailure);
            }
        }

        if (inputs.isEmpty()) {
            DataMapPreparseHelper.recordSessionStarted();
            return null;
        }

        DataMapPreparseHelper.Batch<Object> batch =
                DataMapPreparseHelper.parseAll(inputs, true);
        if (batch.interrupted) {
            // Workers were cancelled; let the original sequential load run. Restore the
            // interrupt flag only after that load has completed.
            ATMMEMOPT$RESTORE_INTERRUPT.set(true);
            DataMapPreparseHelper.recordSessionAborted();
            return null;
        }
        if (batch.outcomes.size() != inputs.size()) {
            DataMapPreparseHelper.recordSessionAborted();
            return null;
        }

        DataMapPreparseSession session = new DataMapPreparseSession();
        for (DataMapPreparseHelper.UnitSpec spec : specs) {
            List<Object> parsed = new ArrayList<>(spec.count());
            int cleanCount = 0;
            for (int i = 0; i < spec.count(); i++) {
                DataMapPreparseHelper.Outcome<Object> outcome = batch.outcomes.get(spec.start() + i);
                if (outcome == null || outcome.error != null || outcome.value == null) {
                    if (outcome != null && outcome.error instanceof Error) {
                        // Fail closed on any worker Error: abort the entire pre-parse session
                        // so vanilla sequential load runs from scratch and either succeeds
                        // (if the Error was worker-only) or propagates the exact Error in
                        // vanilla order.
                        DataMapPreparseHelper.recordSessionAborted();
                        return null;
                    }
                    if (outcome != null
                            && outcome.error instanceof DataMapPreparseHelper.ConditionFallbackException) {
                        DataMapPreparseHelper.recordConditionFallback();
                    }
                    // Per-file fallback slot: vanilla readData will execute this file in order.
                    parsed.add(null);
                    continue;
                }
                parsed.add(outcome.value);
                cleanCount++;
            }
            if (cleanCount > 0) {
                session.register(spec.registryKey(), spec.attachmentType(), spec.identityKeys(), parsed);
            }
            // Units with zero clean files are not registered; the readData HEAD hook counts
            // them as a full fallback once when the stock sequential method body runs.
        }
        DataMapPreparseHelper.recordSessionStarted();
        return session.unitCount() > 0 ? session : null;
    }

    @Unique
    private static Object atmmemopt$parseOne(
            Codec<?> codec, RegistryOps<JsonElement> ops, Resource resource) throws Exception {
        try (Reader reader = resource.openAsReader()) {
            JsonElement json = JsonParser.parseReader(reader);
            if (DataMapPreparseHelper.containsConditionsKey(json)) {
                // Fail closed: condition-bearing files are never decoded on workers; the
                // entire containing unit falls back to vanilla sequential readData.
                throw DataMapPreparseHelper.ConditionFallbackException.INSTANCE;
            }
            return codec.decode(ops, json).getOrThrow().getFirst();
        }
    }

    /** Stable identity tokens for a resource stack (see Resource#source()). */
    @Unique
    private static List<Object> atmmemopt$identityKeys(List<Resource> resources) {
        List<Object> keys = new ArrayList<>(resources.size());
        for (Resource resource : resources) {
            if (resource == null) {
                return null;
            }
            keys.add(resource.source());
        }
        return keys;
    }
}
