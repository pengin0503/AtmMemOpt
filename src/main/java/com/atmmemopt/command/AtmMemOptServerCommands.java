package com.atmmemopt.command;

import com.atmmemopt.AtmMemOpt;
import com.atmmemopt.config.AtmMemOptConfig;
import com.atmmemopt.mixin.AtmMemOptMixinPlugin;
import com.atmmemopt.opt.chunk.PalettedContainerOptHelper;
import com.atmmemopt.opt.climate.ClimateParameterOptHelper;
import com.atmmemopt.opt.components.PatchedMapOptStats;
import com.atmmemopt.opt.enchant.ItemEnchantmentsOptHelper;
import com.atmmemopt.opt.irons.SpellContainerOptHelper;
import com.atmmemopt.opt.model.ModelBakeryAuditHelper;
import com.atmmemopt.opt.nbt.NbtInternOptHelper;
import com.atmmemopt.opt.owo.OwoDerivedOptHelper;
import com.atmmemopt.opt.patch.DataComponentPatchOptHelper;
import com.atmmemopt.opt.resloc.ResourceLocationOptHelper;
import com.atmmemopt.opt.shapes.VoxelShapeOptHelper;
import com.atmmemopt.opt.startup.AdvancementPredecodeSession;
import com.atmmemopt.opt.startup.DataMapPreparseHelper;
import com.atmmemopt.opt.startup.JeiFilterOptHelper;
import com.atmmemopt.opt.startup.KubeJsAssetValidationHelper;
import com.atmmemopt.opt.startup.KubeJsSkipLogFilter;
import com.atmmemopt.opt.startup.KubeJsSkipLogHelper;
import com.atmmemopt.opt.startup.ParallelJsonReloadHelper;
import com.atmmemopt.opt.startup.RecipeMemoizationHelper;
import com.atmmemopt.opt.startup.RecipeParallelDecodeHelper;
import com.atmmemopt.opt.startup.ReloadProfiler;
import com.atmmemopt.opt.startup.StartupLogSpamFilter;
import com.atmmemopt.opt.startup.StartupSampler;
import com.atmmemopt.opt.startup.TagLoaderPreparseFingerprint;
import com.atmmemopt.opt.startup.TagLoaderPreparseHelper;
import com.atmmemopt.opt.storage.RegionCompressionOptHelper;
import com.atmmemopt.opt.tags.TagEntryOptHelper;
import com.atmmemopt.opt.tick.EntityMergeOptHelper;
import com.atmmemopt.opt.tick.EntityPushThrottleHelper;
import com.atmmemopt.opt.tick.HopperOptHelper;
import com.atmmemopt.opt.tick.MobAiThrottleHelper;
import com.atmmemopt.opt.text.LiteralContentsOptHelper;
import com.atmmemopt.opt.text.StyleOptHelper;
import com.mojang.brigadier.CommandDispatcher;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.ModList;
import net.neoforged.fml.loading.FMLEnvironment;

import java.lang.management.BufferPoolMXBean;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryMXBean;
import java.lang.management.MemoryPoolMXBean;
import java.lang.management.MemoryUsage;

/**
 * Registers server/common /atmmemopt-server commands (and /atmmemopt on dedicated servers)
 * without referencing any client-only classes so Dedicated Server environments never hit
 * NoClassDefFoundError.
 */
public final class AtmMemOptServerCommands {
    private AtmMemOptServerCommands() {
    }

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        registerRoot(dispatcher, "atmmemopt-server");
        if (FMLEnvironment.dist == Dist.DEDICATED_SERVER) {
            registerRoot(dispatcher, "atmmemopt");
        }
    }

    private static void registerRoot(CommandDispatcher<CommandSourceStack> dispatcher, String literal) {
        dispatcher.register(
                Commands.literal(literal)
                        .requires(src -> src.hasPermission(2))
                        .then(Commands.literal("status")
                                .executes(ctx -> executeServerStatusSummary(ctx.getSource()))
                                .then(Commands.literal("detail")
                                        .executes(ctx -> executeServerStatus(ctx.getSource()))))
                        .then(Commands.literal("purge-caches")
                                .executes(ctx -> executeServerPurgeCaches(ctx.getSource())))
        );
    }

    public static String formatModuleState(String moduleId, boolean configEnabled) {
        boolean applied = AtmMemOptMixinPlugin.isModuleApplied(moduleId);
        String state;
        if (applied == configEnabled) {
            state = applied ? "ON" : "OFF";
        } else {
            state = applied ? "ON (off on restart)" : "OFF (on on restart)";
        }
        // M-06: append-only marker; existing ON/OFF strings stay byte-for-byte unchanged.
        if (AtmMemOptMixinPlugin.isModuleDegraded(moduleId)) {
            state = state + " (DEGRADED)";
        }
        return state;
    }

    public static void appendJvmMemorySummary(CommandSourceStack source, StringBuilder logBuf) {
        MemoryMXBean memBean = ManagementFactory.getMemoryMXBean();
        MemoryUsage heap = memBean.getHeapMemoryUsage();
        MemoryUsage nonHeap = memBean.getNonHeapMemoryUsage();

        sendAndLog(source, logBuf, Component.literal(String.format(
                "Heap: %s / %s (max %s)",
                fmtMB(heap.getUsed()), fmtMB(heap.getCommitted()), fmtMB(heap.getMax())
        )).withStyle(ChatFormatting.WHITE));
        sendAndLog(source, logBuf, Component.literal(String.format(
                "Non-Heap: %s / %s",
                fmtMB(nonHeap.getUsed()), fmtMB(nonHeap.getCommitted())
        )).withStyle(ChatFormatting.WHITE));

        for (MemoryPoolMXBean pool : ManagementFactory.getMemoryPoolMXBeans()) {
            String name = pool.getName();
            if (name.contains("Metaspace") || name.contains("Old") || name.contains("ZHeap") || name.contains("Shenandoah")) {
                MemoryUsage u = pool.getUsage();
                if (u != null) {
                    sendAndLog(source, logBuf, Component.literal(String.format(
                            "  Pool [%s]: %s / %s",
                            name, fmtMB(u.getUsed()), fmtMB(u.getCommitted())
                    )).withStyle(ChatFormatting.GRAY));
                }
            }
        }

        for (BufferPoolMXBean bp : ManagementFactory.getPlatformMXBeans(BufferPoolMXBean.class)) {
            sendAndLog(source, logBuf, Component.literal(String.format(
                    "BufferPool [%s]: count=%d, used=%s, cap=%s",
                    bp.getName(), bp.getCount(), fmtMB(bp.getMemoryUsed()), fmtMB(bp.getTotalCapacity())
            )).withStyle(ChatFormatting.AQUA));
        }
    }

    public static void appendCommonModulesStatus(CommandSourceStack source, StringBuilder logBuf) {
        boolean owoCfg = ModList.get().isLoaded("owo") && AtmMemOptConfig.ENABLE_OWO_DERIVED_MAP_OPT.get();
        sendAndLog(source, logBuf, Component.literal(String.format(
                "M1 (owo DerivedMap): %s | unwrapped=%d, customKept=%d",
                formatModuleState("M1", owoCfg),
                ModList.get().isLoaded("owo") ? OwoBridge.getUnwrappedCount() : 0L,
                ModList.get().isLoaded("owo") ? OwoBridge.getKeptCustomCount() : 0L
        )).withStyle(ChatFormatting.GREEN));

        sendAndLog(source, logBuf, Component.literal(String.format(
                "M2 (PatchedComponentMap): %s | hits=%d (applySkip=%d, restoreFast=%d, fromEmpty=%d, emptyCopy=%d)",
                formatModuleState("M2", AtmMemOptConfig.ENABLE_PATCHED_COMPONENT_MAP_OPT.get()),
                PatchedMapOptStats.getTotalHits(),
                PatchedMapOptStats.getSkippedEmptyApply(),
                PatchedMapOptStats.getNormalizedEmptyRestore(),
                PatchedMapOptStats.getFastFromEmptyPatch(),
                PatchedMapOptStats.getNormalizedEmptyCopy()
        )).withStyle(ChatFormatting.GREEN));

        boolean jeiLoaded = ModList.get().isLoaded("jei");
        boolean m8aCfg = jeiLoaded && AtmMemOptConfig.ENABLE_JEI_PARALLEL_FILTER.get();
        sendAndLog(source, logBuf, Component.literal(String.format(
                "M8a (JEI Filter): %s | last=%dms, lazyTips=%d, deferred=%d, deferredDiscarded=%d",
                formatModuleState("M8a", m8aCfg),
                jeiLoaded ? JeiBridge.getLastBuildMs() : 0L,
                jeiLoaded ? JeiBridge.getLazyTooltipBuilds() : 0L,
                jeiLoaded ? JeiBridge.getDeferredElementCount() : 0L,
                jeiLoaded ? JeiBridge.getDeferredDiscarded() : 0L
        )).withStyle(ChatFormatting.GREEN));

        boolean m8bCfg = ModList.get().isLoaded("jeistuff") && AtmMemOptConfig.ENABLE_JEISTUFF_SKIP_LOOT_SCAN.get();
        sendAndLog(source, logBuf, Component.literal(String.format(
                "M8b (JEIStuff LootScan): %s | skipped=%d",
                formatModuleState("M8b", m8bCfg),
                ReloadProfiler.getJeiStuffLootSkipped()
        )).withStyle(ChatFormatting.GREEN));

        // m-07: M8c is classified DIAG (OptCategory.ofModule); its state and counter are
        // shown once in the [DIAG] summary below instead of a separate LOAD-looking row.

        boolean m3Cfg = ModList.get().isLoaded("irons_spellbooks") && AtmMemOptConfig.ENABLE_IRONS_SPELL_CONTAINER_OPT.get();
        sendAndLog(source, logBuf, Component.literal(String.format(
                "M3 (Iron's SpellContainer): %s | containerHits=%d, slotHits=%d, dataHits=%d, getOrCreateSaved=%d"
                        + ", caches(data=%d/%d, slot=%d/%d, emptyContainer=%d/%d, emptySlotArrays=%d/%d, container=%d/%d, evicted=%d)",
                formatModuleState("M3", m3Cfg),
                ModList.get().isLoaded("irons_spellbooks") ? IronsSpellbooksBridge.getContainerHits() : 0L,
                ModList.get().isLoaded("irons_spellbooks") ? IronsSpellbooksBridge.getSpellSlotHits() : 0L,
                ModList.get().isLoaded("irons_spellbooks") ? IronsSpellbooksBridge.getSpellDataHits() : 0L,
                ModList.get().isLoaded("irons_spellbooks") ? IronsSpellbooksBridge.getGetOrCreateAvoided() : 0L,
                ModList.get().isLoaded("irons_spellbooks") ? IronsSpellbooksBridge.getSpellDataCacheSize() : 0,
                ModList.get().isLoaded("irons_spellbooks") ? IronsSpellbooksBridge.getCachedMaxStrongEntries() : 0,
                ModList.get().isLoaded("irons_spellbooks") ? IronsSpellbooksBridge.getSpellSlotCacheSize() : 0,
                ModList.get().isLoaded("irons_spellbooks") ? IronsSpellbooksBridge.getCachedMaxStrongEntries() : 0,
                ModList.get().isLoaded("irons_spellbooks") ? IronsSpellbooksBridge.getEmptyContainerCacheSize() : 0,
                ModList.get().isLoaded("irons_spellbooks") ? IronsSpellbooksBridge.getCachedMaxStrongEntries() : 0,
                ModList.get().isLoaded("irons_spellbooks") ? IronsSpellbooksBridge.getEmptySlotArraysSize() : 0,
                ModList.get().isLoaded("irons_spellbooks") ? IronsSpellbooksBridge.getCachedMaxEmptySlotLength() : 0,
                ModList.get().isLoaded("irons_spellbooks") ? IronsSpellbooksBridge.getContainerCacheSize() : 0,
                ModList.get().isLoaded("irons_spellbooks") ? IronsSpellbooksBridge.getCachedMaxContainerEntries() : 0,
                ModList.get().isLoaded("irons_spellbooks") ? IronsSpellbooksBridge.getEvictions() : 0L
        )).withStyle(ChatFormatting.GREEN));

        sendAndLog(source, logBuf, Component.literal(String.format(
                "M6 (ItemEnchantments): %s | totalHits=%d (emptyUnified=%d, internHits=%d, cache=%d/%d, evicted=%d)",
                formatModuleState("M6", AtmMemOptConfig.ENABLE_ITEM_ENCHANTMENTS_OPT.get()),
                ItemEnchantmentsOptHelper.getTotalHits(),
                ItemEnchantmentsOptHelper.getEmptyUnified(),
                ItemEnchantmentsOptHelper.getInternHits(),
                ItemEnchantmentsOptHelper.getCacheSize(),
                ItemEnchantmentsOptHelper.getCachedMaxEntries(),
                ItemEnchantmentsOptHelper.getEvictions()
        )).withStyle(ChatFormatting.GREEN));

        sendAndLog(source, logBuf, Component.literal(String.format(
                "M7 (VoxelShape): %s | doubleListHits=%d, discreteHits=%d, shapeHits=%d, cacheSize=%d/%d"
                        + ", doubleListSize=%d/%d, discreteSize=%d/%d, cubeSize=%d, cubeInternHits=%d, cubeSkipped=%d"
                        + ", capRej=%d, stale=%d, drained=%d, dlCapRej=%d, longCoordSkip=%d, discreteCapRej=%d, discreteProbeHits=%d, evicted=%d",
                formatModuleState("M7", AtmMemOptConfig.ENABLE_VOXEL_SHAPE_OPT.get()),
                VoxelShapeOptHelper.getDoubleListHits(),
                VoxelShapeOptHelper.getDiscreteHits(),
                VoxelShapeOptHelper.getShapeHits(),
                VoxelShapeOptHelper.getShapeCacheSize(),
                VoxelShapeOptHelper.getCachedMaxShapeEntries(),
                VoxelShapeOptHelper.getDoubleListCacheSize(),
                VoxelShapeOptHelper.getCachedMaxDoubleListEntries(),
                VoxelShapeOptHelper.getDiscreteCacheSize(),
                VoxelShapeOptHelper.getCachedMaxDiscreteEntries(),
                VoxelShapeOptHelper.getCubeCacheSize(),
                VoxelShapeOptHelper.getCubeInternHits(),
                VoxelShapeOptHelper.getCubeSkipped(),
                VoxelShapeOptHelper.getShapeCapRejections(),
                VoxelShapeOptHelper.getShapeStaleRefs(),
                VoxelShapeOptHelper.getShapeDrained(),
                VoxelShapeOptHelper.getDoubleListCapRejections(),
                VoxelShapeOptHelper.getLongCoordListSkips(),
                VoxelShapeOptHelper.getDiscreteCapRejections(),
                VoxelShapeOptHelper.getDiscreteProbeHits(),
                VoxelShapeOptHelper.getEvictions()
        )).withStyle(ChatFormatting.GREEN));

        sendAndLog(source, logBuf, Component.literal(String.format(
                "M10 (DataComponentPatch): %s | internHits=%d, mapShares=%d, emptyUnified=%d, cacheSize=%d/%d"
                        + ", skippedHeavy=%d, keyPayloadBytes=%d, evicted=%d",
                formatModuleState("M10", AtmMemOptConfig.ENABLE_DATA_COMPONENT_PATCH_OPT.get()),
                DataComponentPatchOptHelper.getInternHits(),
                DataComponentPatchOptHelper.getMapShares(),
                DataComponentPatchOptHelper.getEmptyUnified(),
                DataComponentPatchOptHelper.getCacheSize(),
                DataComponentPatchOptHelper.getCachedMaxEntries(),
                DataComponentPatchOptHelper.getSkippedHeavyKeys(),
                DataComponentPatchOptHelper.getEstimatedKeyBytes(),
                DataComponentPatchOptHelper.getEvictions()
        )).withStyle(ChatFormatting.GREEN));

        sendAndLog(source, logBuf, Component.literal(String.format(
                "M11 (PalettedContainer): %s | detectorsAvoided=%d",
                formatModuleState("M11", AtmMemOptConfig.ENABLE_PALETTED_CONTAINER_OPT.get()),
                PalettedContainerOptHelper.getDetectorsAvoided()
        )).withStyle(ChatFormatting.GREEN));

        sendAndLog(source, logBuf, Component.literal(String.format(
                "M12 (ResourceLocation): %s | nsHits=%d, instHits=%d, cacheSize=%d/%d, capRej=%d, namespaceSize=%d/%d, instEvicted=%d, nsEvicted=%d, trims=%d, trimPurged=%d, lastTrim=%d->%d, shrinks=%d, shrunk=%d, lastShrink=%d->%d, estShrinkFreed=%s",
                formatModuleState("M12", AtmMemOptConfig.ENABLE_RESOURCE_LOCATION_OPT.get()),
                ResourceLocationOptHelper.getNamespaceHits(),
                ResourceLocationOptHelper.getInstanceHits(),
                ResourceLocationOptHelper.getCacheSize(),
                ResourceLocationOptHelper.getCachedMaxEntries(),
                ResourceLocationOptHelper.getInstanceCapRejections(),
                ResourceLocationOptHelper.getNamespaceCacheSize(),
                ResourceLocationOptHelper.getCachedMaxNamespaceEntries(),
                ResourceLocationOptHelper.getInstanceEvictions(),
                ResourceLocationOptHelper.getNamespaceEvictions(),
                ResourceLocationOptHelper.getTrimRuns(),
                ResourceLocationOptHelper.getTrimPurged(),
                ResourceLocationOptHelper.getLastTrimBefore(),
                ResourceLocationOptHelper.getLastTrimAfter(),
                ResourceLocationOptHelper.getShrinkRuns(),
                ResourceLocationOptHelper.getShrinkEvicted(),
                ResourceLocationOptHelper.getLastShrinkBefore(),
                ResourceLocationOptHelper.getLastShrinkAfter(),
                fmtMB(ResourceLocationOptHelper.getEstimatedShrinkBytesFreed())
        )).withStyle(ChatFormatting.GREEN));

        sendAndLog(source, logBuf, Component.literal(String.format(
                "M13/18 (Climate.Parameter): %s | paramHits=%d, arrayHits=%d, param=%d/%d, array=%d/%d, evicted=%d",
                formatModuleState("M13", AtmMemOptConfig.ENABLE_CLIMATE_PARAMETER_OPT.get()),
                ClimateParameterOptHelper.getInternHits(),
                ClimateParameterOptHelper.getArrayHits(),
                ClimateParameterOptHelper.getCacheSize(),
                ClimateParameterOptHelper.getCachedMaxEntries(),
                ClimateParameterOptHelper.getArrayCacheSize(),
                ClimateParameterOptHelper.getCachedArrayMaxEntries(),
                ClimateParameterOptHelper.getEvictions()
        )).withStyle(ChatFormatting.GREEN));

        sendAndLog(source, logBuf, Component.literal(String.format(
                "M16 (TagEntry): %s | internHits=%d, cacheSize=%d/%d, evicted=%d",
                formatModuleState("M16", AtmMemOptConfig.ENABLE_TAG_ENTRY_OPT.get()),
                TagEntryOptHelper.getInternHits(),
                TagEntryOptHelper.getCacheSize(),
                TagEntryOptHelper.getCachedMaxEntries(),
                TagEntryOptHelper.getEvictions()
        )).withStyle(ChatFormatting.GREEN));

        sendAndLog(source, logBuf, Component.literal(String.format(
                "M20/21/30 (TPS Opt): mobAi=%s (dist=%d/%d, skipped=%d), merge=%s (item=%.1f/xp=%.1f, scans=%d/%d), hopper=%s (entityScansSkipped=%d)",
                formatModuleState("M20", AtmMemOptConfig.ENABLE_MOB_AI_THROTTLING.get()),
                MobAiThrottleHelper.getCachedNearDist(),
                MobAiThrottleHelper.getCachedFarDist(),
                MobAiThrottleHelper.getThrottledTicks(),
                formatModuleState("M21", AtmMemOptConfig.ENABLE_ENTITY_MERGE_OPT.get()),
                EntityMergeOptHelper.getCachedItemRadius(),
                EntityMergeOptHelper.getCachedXpRadius(),
                EntityMergeOptHelper.getItemScansExpanded(),
                EntityMergeOptHelper.getXpScansExpanded(),
                formatModuleState("M30", AtmMemOptConfig.ENABLE_HOPPER_OPT.get()),
                HopperOptHelper.getEntityScansSkipped()
        )).withStyle(ChatFormatting.GREEN));

        boolean m32Cfg = AtmMemOptConfig.ENABLE_PARALLEL_RECIPE_DECODE.get();
        sendAndLog(source, logBuf, Component.literal(String.format(
                "%s (%s)",
                RecipeParallelDecodeHelper.status(),
                formatModuleState("M32", m32Cfg)
        )).withStyle(ChatFormatting.GREEN));

        boolean m35Cfg = AtmMemOptConfig.ENABLE_RECIPE_MEMOIZATION.get();
        sendAndLog(source, logBuf, Component.literal(String.format(
                "%s (%s) | recipeFp=%s (compare ON vs OFF: must match)",
                RecipeMemoizationHelper.status(),
                formatModuleState("M35", m35Cfg),
                RecipeMemoizationHelper.getFingerprint()
        )).withStyle(ChatFormatting.GREEN));

        boolean m29Cfg = ModList.get().isLoaded("kubejs") && AtmMemOptConfig.ENABLE_KUBEJS_SKIP_LOG_OPT.get();
        sendAndLog(source, logBuf, Component.literal(String.format(
                "M29 (KubeJS SkipLog): %s | suppressedInfoSkip=%d, suppressedConditions=%d (filter=%s)",
                formatModuleState("M29", m29Cfg),
                KubeJsSkipLogHelper.getSuppressedCount(),
                KubeJsSkipLogHelper.getSuppressedConditionsCount(),
                KubeJsSkipLogFilter.isInstalled() ? "ON" : "OFF"
        )).withStyle(ChatFormatting.GREEN));

        sendAndLog(source, logBuf, Component.literal(String.format(
                "M31 sampler: %s (report: logs/atmmemopt-startup-samples.txt)",
                StartupSampler.status()
        )).withStyle(ChatFormatting.GREEN));

        sendAndLog(source, logBuf, Component.literal(String.format(
                "M22 (Plain Style): %s | hits=%d, emptyUnified=%d, cache=%d/%d, evicted=%d",
                formatModuleState("M22", AtmMemOptConfig.ENABLE_PLAIN_STYLE_INTERNING.get()),
                StyleOptHelper.getHits(),
                StyleOptHelper.getEmptyUnified(),
                StyleOptHelper.getCacheSize(),
                StyleOptHelper.getCachedMaxEntries(),
                StyleOptHelper.getEvictions()
        )).withStyle(ChatFormatting.GREEN));

        StringBuilder growthTop = new StringBuilder();
        var growth = ReloadProfiler.getLastTopGrowth();
        if (growth.isEmpty()) {
            growthTop.append("none");
        } else {
            for (int i = 0; i < growth.size(); i++) {
                if (i > 0) {
                    growthTop.append("; ");
                }
                var g = growth.get(i);
                growthTop.append(g.name()).append('=').append(fmtMB(g.deltaBytes()));
            }
        }
        boolean m25Cfg = AtmMemOptConfig.ENABLE_RELOAD_PROFILER.get()
                && AtmMemOptConfig.ENABLE_RELOAD_ARTIFACT_AUDIT.get();
        sendAndLog(source, logBuf, Component.literal(String.format(
                "M25 (Reload Artifact Audit): %s (diagnostics only) | audit=%s, sessions=%d, samples=%d, totalGrowth=%s, maxGrowth=%s | top: %s",
                formatModuleState("M25", m25Cfg),
                ReloadProfiler.isAuditActive() ? "ON" : "OFF",
                ReloadProfiler.getAuditSessions(),
                ReloadProfiler.getAuditSamples(),
                fmtMB(ReloadProfiler.getTotalGrowthBytes()),
                fmtMB(ReloadProfiler.getMaxGrowthBytes()),
                growthTop
        )).withStyle(ChatFormatting.GREEN));

        long m26Maps = ModelBakeryAuditHelper.getStagingMapsRetained();
        long m26Entries = ModelBakeryAuditHelper.getTotalEntries();
        sendAndLog(source, logBuf, Component.literal(String.format(
                "M26 (ModelBakery Audit): %s (AUDIT ONLY - no cleanup) | audits=%d, unavailable=%d, stagingMapsRetained=%s, totalEntries=%s, bakes=%d/%d, lastBake=%dms, lastAudit=%dms",
                formatModuleState("M26", AtmMemOptConfig.ENABLE_MODEL_BAKERY_CLEANUP.get()),
                ModelBakeryAuditHelper.getAudits(),
                ModelBakeryAuditHelper.getAuditsUnavailable(),
                m26Maps < 0 ? "N/A" : Long.toString(m26Maps),
                m26Entries < 0 ? "N/A" : Long.toString(m26Entries),
                ModelBakeryAuditHelper.getBakesConstructed(),
                ModelBakeryAuditHelper.getBakesCompleted(),
                ModelBakeryAuditHelper.getLastBakeMs(),
                ModelBakeryAuditHelper.getLastAuditMs()
        )).withStyle(ChatFormatting.GREEN));

        boolean m36Cfg = ModList.get().isLoaded("kubejs") && AtmMemOptConfig.ENABLE_KUBEJS_SKIP_ASSET_VALIDATION.get();
        boolean m43Cfg = ModList.get().isLoaded("aether") && AtmMemOptConfig.ENABLE_AETHER_RECIPE_RELOAD_SKIP.get();
        sendAndLog(source, logBuf, Component.literal(String.format(
                "M36/37/43 (Startup/Reload): kubejsAssetSkip=%s (scansSkipped=%d), parallelJson=%s (dirs=%d, files=%d, fallbacks=%d), aetherRecipeSkip=%s (skipped=%d)",
                formatModuleState("M36", m36Cfg),
                KubeJsAssetValidationHelper.getScansSkipped(),
                formatModuleState("M37", AtmMemOptConfig.ENABLE_PARALLEL_JSON_RELOAD.get()),
                ParallelJsonReloadHelper.getDirectoriesParallelized(),
                ParallelJsonReloadHelper.getFilesParsedParallel(),
                ParallelJsonReloadHelper.getFallbacks(),
                formatModuleState("M43", m43Cfg),
                com.atmmemopt.opt.startup.AetherOptHelper.getPreparesSkipped()
        )).withStyle(ChatFormatting.GREEN));

        sendAndLog(source, logBuf, Component.literal(String.format(
                "M46 (DataMap prepare-only preparse, default ON): %s | sessions=%d, preparsed=%d, replayed=%d, fallback=%d, partialUnits=%d, partialReplayed=%d, partialFallback=%d, conditionFallbacks=%d, abortedSessions=%d, workerTasks=%d",
                formatModuleState("M46", AtmMemOptConfig.ENABLE_DATA_MAP_PREPARSE.get()),
                DataMapPreparseHelper.getSessions(),
                DataMapPreparseHelper.getPreparsedFiles(),
                DataMapPreparseHelper.getReplayedFiles(),
                DataMapPreparseHelper.getFallbackFiles(),
                DataMapPreparseHelper.getPartialReplayUnits(),
                DataMapPreparseHelper.getPartialReplayedFiles(),
                DataMapPreparseHelper.getPartialFallbackFiles(),
                DataMapPreparseHelper.getConditionFallbacks(),
                DataMapPreparseHelper.getAbortedSessions(),
                DataMapPreparseHelper.getWorkerTasks()
        )).withStyle(ChatFormatting.GREEN));

        sendAndLog(source, logBuf, Component.literal(String.format(
                "M47 (Advancement apply-window predecode, default ON): %s | sessions=%d, predecoded=%d, replayed=%d, fallback=%d, conditionFallbacks=%d, abortedSessions=%d",
                formatModuleState("M47", AtmMemOptConfig.ENABLE_ADVANCEMENT_PREDECODE.get()),
                AdvancementPredecodeSession.getTotalSessions(),
                AdvancementPredecodeSession.getTotalPredecoded(),
                AdvancementPredecodeSession.getTotalReplayed(),
                AdvancementPredecodeSession.getTotalFallbacks(),
                AdvancementPredecodeSession.getTotalConditionFallbacks(),
                AdvancementPredecodeSession.getTotalAbortedSessions()
        )).withStyle(ChatFormatting.GREEN));

        sendAndLog(source, logBuf, Component.literal(String.format(
                "M48 (TagLoader.load file preparse, default ON): %s | sessions=%d, preparsed=%d, replayed=%d, redone=%d, failed=%d, conditionFallbacks=%d, listingMismatches=%d, abortedSessions=%d, workerTasks=%d | tagFp: %s",
                formatModuleState("M48", AtmMemOptConfig.ENABLE_TAG_LOADER_LOAD_PREPARSE.get()),
                TagLoaderPreparseHelper.getSessions(),
                TagLoaderPreparseHelper.getPreparsedFiles(),
                TagLoaderPreparseHelper.getReplayedFiles(),
                TagLoaderPreparseHelper.getRedoneFiles(),
                TagLoaderPreparseHelper.getFailedFiles(),
                TagLoaderPreparseHelper.getConditionFallbacks(),
                TagLoaderPreparseHelper.getListingMismatches(),
                TagLoaderPreparseHelper.getAbortedSessions(),
                TagLoaderPreparseHelper.getWorkerTasks(),
                TagLoaderPreparseFingerprint.status()
        )).withStyle(ChatFormatting.GREEN));

        sendAndLog(source, logBuf, Component.literal(String.format(
                "M38 (Storage/Disk IO): regionMode=%s (applied=%s), logSpamFilter=%s (suppressed=%d)",
                RegionCompressionOptHelper.getActiveMode(),
                RegionCompressionOptHelper.isApplied() ? "ON" : "OFF",
                StartupLogSpamFilter.isInstalled() ? "ON" : "OFF",
                StartupLogSpamFilter.getSuppressedCount()
        )).withStyle(ChatFormatting.GREEN));

        sendAndLog(source, logBuf, Component.literal(String.format(
                "M40 (NBT/Text Intern): nbt=%s (keyHits=%d [%d/%d], strTagHits=%d [%d/%d], evicted=%d), literal=%s (hits=%d [%d/%d], evicted=%d)",
                formatModuleState("M40", AtmMemOptConfig.ENABLE_NBT_INTERN_OPT.get()),
                NbtInternOptHelper.getKeyHits(),
                NbtInternOptHelper.getKeyCacheSize(),
                NbtInternOptHelper.getMaxKeyEntries(),
                NbtInternOptHelper.getStringTagHits(),
                NbtInternOptHelper.getStringTagCacheSize(),
                NbtInternOptHelper.getMaxStringTagEntries(),
                NbtInternOptHelper.getEvictions(),
                formatModuleState("M40c", AtmMemOptConfig.ENABLE_LITERAL_CONTENTS_INTERN_OPT.get()),
                LiteralContentsOptHelper.getHits(),
                LiteralContentsOptHelper.getCacheSize(),
                LiteralContentsOptHelper.getMaxEntries(),
                LiteralContentsOptHelper.getEvictions()
        )).withStyle(ChatFormatting.GREEN));

        sendAndLog(source, logBuf, Component.literal(String.format(
                "M41 (EntityPush Throttle): %s | dist=%d, skipped=%d",
                formatModuleState("M41", AtmMemOptConfig.ENABLE_ENTITY_PUSH_THROTTLING.get()),
                EntityPushThrottleHelper.getCachedDist(),
                EntityPushThrottleHelper.getSkippedTicks()
        )).withStyle(ChatFormatting.GREEN));
    }

    public static void appendCpuLoadIoDiagSummary(CommandSourceStack source, StringBuilder logBuf) {
        long biomeHits = com.atmmemopt.opt.tick.BiomeLookupOptHelper.getHits();
        long cpuSaved = MobAiThrottleHelper.getThrottledTicks()
                + EntityPushThrottleHelper.getSkippedTicks()
                + HopperOptHelper.getEntityScansSkipped()
                + EntityMergeOptHelper.getItemScansExpanded()
                + EntityMergeOptHelper.getXpScansExpanded()
                + biomeHits;
        sendAndLog(source, logBuf, Component.literal(String.format(
                "[CPU]  %s (%d active) | opsSaved=%d (mobAi=%d, push=%d, hopper=%d, merge=%d, biomeCache=%d)",
                AtmMemOptConfig.ENABLE_CPU_OPTIMIZATIONS.get() ? "ON" : "OFF",
                AtmMemOptMixinPlugin.getAppliedCount(com.atmmemopt.OptCategory.CPU),
                cpuSaved,
                MobAiThrottleHelper.getThrottledTicks(),
                EntityPushThrottleHelper.getSkippedTicks(),
                HopperOptHelper.getEntityScansSkipped(),
                EntityMergeOptHelper.getItemScansExpanded() + EntityMergeOptHelper.getXpScansExpanded(),
                biomeHits
        )).withStyle(ChatFormatting.GREEN));

        sendAndLog(source, logBuf, Component.literal(String.format(
                "[LOAD] %s (%d active) | jsonFilesParallel=%d, aetherSkipped=%d, kubejsScansSkipped=%d, jeistuffSkipped=%d, dataMapReplayed=%d, tagLoaderReplayed=%d",
                AtmMemOptConfig.ENABLE_LOAD_OPTIMIZATIONS.get() ? "ON" : "OFF",
                AtmMemOptMixinPlugin.getAppliedCount(com.atmmemopt.OptCategory.LOAD),
                ParallelJsonReloadHelper.getFilesParsedParallel(),
                com.atmmemopt.opt.startup.AetherOptHelper.getPreparesSkipped(),
                KubeJsAssetValidationHelper.getScansSkipped(),
                ReloadProfiler.getJeiStuffLootSkipped(),
                DataMapPreparseHelper.getReplayedFiles(),
                TagLoaderPreparseHelper.getReplayedFiles()
        )).withStyle(ChatFormatting.GREEN));

        long logsSuppressed = KubeJsSkipLogHelper.getSuppressedCount()
                + KubeJsSkipLogHelper.getSuppressedConditionsCount()
                + StartupLogSpamFilter.getSuppressedCount();
        sendAndLog(source, logBuf, Component.literal(String.format(
                "[IO]   %s (%d active) | regionCompression=%s, logsSuppressed=%d",
                AtmMemOptConfig.ENABLE_IO_OPTIMIZATIONS.get() ? "ON" : "OFF",
                AtmMemOptMixinPlugin.getAppliedCount(com.atmmemopt.OptCategory.IO),
                RegionCompressionOptHelper.getActiveMode(),
                logsSuppressed
        )).withStyle(ChatFormatting.GREEN));

        sendAndLog(source, logBuf, Component.literal(String.format(
                "[DIAG] %s (%d active) | m8c=%s, reloadProfiles=%d, sampler=%s",
                AtmMemOptConfig.ENABLE_DIAGNOSTICS.get() ? "ON" : "OFF",
                AtmMemOptMixinPlugin.getAppliedCount(com.atmmemopt.OptCategory.DIAG),
                formatModuleState("M8c", AtmMemOptConfig.ENABLE_RELOAD_PROFILER.get()),
                ReloadProfiler.getReloadProfilesLogged(),
                StartupSampler.status()
        )).withStyle(ChatFormatting.AQUA));
    }

    private static int executeServerStatusSummary(CommandSourceStack source) {
        StringBuilder logBuf = new StringBuilder();
        sendAndLog(source, logBuf, Component.literal("=== AtmMemOpt Server Status (Category Summary) ===").withStyle(ChatFormatting.GOLD));
        appendJvmMemorySummary(source, logBuf);

        long ramHits = ItemEnchantmentsOptHelper.getTotalHits()
                + VoxelShapeOptHelper.getDoubleListHits() + VoxelShapeOptHelper.getDiscreteHits() + VoxelShapeOptHelper.getShapeHits()
                + DataComponentPatchOptHelper.getInternHits() + DataComponentPatchOptHelper.getMapShares()
                + ResourceLocationOptHelper.getNamespaceHits() + ResourceLocationOptHelper.getInstanceHits()
                + ClimateParameterOptHelper.getInternHits() + ClimateParameterOptHelper.getArrayHits()
                + TagEntryOptHelper.getInternHits()
                + StyleOptHelper.getHits()
                + NbtInternOptHelper.getKeyHits() + NbtInternOptHelper.getStringTagHits()
                + LiteralContentsOptHelper.getHits();
        sendAndLog(source, logBuf, Component.literal(String.format(
                "[RAM]  %s (%d active) | dedupHits=%d, detectorsAvoided=%d",
                AtmMemOptConfig.ENABLE_RAM_OPTIMIZATIONS.get() ? "ON" : "OFF",
                AtmMemOptMixinPlugin.getAppliedCount(com.atmmemopt.OptCategory.RAM),
                ramHits,
                PalettedContainerOptHelper.getDetectorsAvoided()
        )).withStyle(ChatFormatting.GREEN));

        appendCpuLoadIoDiagSummary(source, logBuf);
        sendAndLog(source, logBuf, Component.literal(
                "Tip: run /atmmemopt-server status detail for full per-feature breakdown."
        ).withStyle(ChatFormatting.GRAY));
        AtmMemOpt.LOGGER.info("\n{}", logBuf);
        return 1;
    }

    private static int executeServerStatus(CommandSourceStack source) {
        StringBuilder logBuf = new StringBuilder();
        sendAndLog(source, logBuf, Component.literal("=== AtmMemOpt Server Detailed Status ===").withStyle(ChatFormatting.GOLD));
        appendJvmMemorySummary(source, logBuf);
        appendCommonModulesStatus(source, logBuf);
        AtmMemOpt.LOGGER.info("\n{}", logBuf);
        return 1;
    }

    private static int executeServerPurgeCaches(CommandSourceStack source) {
        int m3Cleared = ModList.get().isLoaded("irons_spellbooks") ? IronsSpellbooksBridge.clearWeakCache() : 0;
        int m6Cleared = ItemEnchantmentsOptHelper.clearCache();
        int m7Cleared = VoxelShapeOptHelper.clearWeakCaches();
        int m10Cleared = DataComponentPatchOptHelper.clearCache();
        int m12Cleared = ResourceLocationOptHelper.clearWeakCache();
        int m13Cleared = ClimateParameterOptHelper.clearCache();
        int m16Cleared = TagEntryOptHelper.clearCache();
        int m22Cleared = StyleOptHelper.clearCache();
        // M32: reset displayed per-apply diagnostics only; the learned blocklist is safety
        // state and intentionally survives purge (clearing it could re-enable an unsafe serializer).
        RecipeParallelDecodeHelper.resetDiag();
        int m35Cleared = RecipeMemoizationHelper.clearCache();
        RecipeMemoizationHelper.resetDiag();
        int m40Cleared = NbtInternOptHelper.clearCache() + LiteralContentsOptHelper.clearCache();

        Component msg = Component.literal(String.format(
                "[AtmMemOpt] Purged server caches: M3=%d, M6=%d, M7=%d, M10=%d, M12=%d, M13=%d, M16=%d, M22=%d, M35=%d, M40=%d",
                m3Cleared, m6Cleared, m7Cleared, m10Cleared, m12Cleared, m13Cleared, m16Cleared,
                m22Cleared, m35Cleared, m40Cleared
        )).withStyle(ChatFormatting.GREEN);
        source.sendSuccess(() -> msg, false);
        AtmMemOpt.LOGGER.info("{}", msg.getString());
        return 1;
    }

    public static void sendAndLog(CommandSourceStack source, StringBuilder logBuf, Component msg) {
        source.sendSuccess(() -> msg, false);
        logBuf.append(msg.getString()).append('\n');
    }

    public static String fmtMB(long bytes) {
        if (bytes < 0) {
            return "N/A";
        }
        return String.format("%.1f MB", bytes / (1024.0 * 1024.0));
    }

    private static final class OwoBridge {
        private static long getUnwrappedCount() {
            return OwoDerivedOptHelper.getUnwrappedCount();
        }

        private static long getKeptCustomCount() {
            return OwoDerivedOptHelper.getKeptCustomCount();
        }
    }

    /** JEI helper has JEI-typed method signatures; keep it behind a non-JEI bridge. */
    private static final class JeiBridge {
        private static long getLastBuildMs() {
            return JeiFilterOptHelper.getLastBuildMs();
        }

        private static long getLazyTooltipBuilds() {
            return JeiFilterOptHelper.getLazyTooltipBuilds();
        }

        private static long getDeferredElementCount() {
            return JeiFilterOptHelper.getDeferredElementCount();
        }

        private static long getDeferredDiscarded() {
            return JeiFilterOptHelper.getDeferredDiscarded();
        }
    }

    /** Package-private so the client command class can reuse it instead of touching the helper directly. */
    static final class IronsSpellbooksBridge {
        private static long getContainerHits() {
            return SpellContainerOptHelper.getContainerHits();
        }

        private static long getSpellSlotHits() {
            return SpellContainerOptHelper.getSpellSlotHits();
        }

        private static long getSpellDataHits() {
            return SpellContainerOptHelper.getSpellDataHits();
        }

        private static long getGetOrCreateAvoided() {
            return SpellContainerOptHelper.getGetOrCreateAvoided();
        }

        static int clearWeakCache() {
            return SpellContainerOptHelper.clearWeakCache();
        }

        static int getSpellDataCacheSize() {
            return SpellContainerOptHelper.getSpellDataCacheSize();
        }

        static int getSpellSlotCacheSize() {
            return SpellContainerOptHelper.getSpellSlotCacheSize();
        }

        static int getEmptyContainerCacheSize() {
            return SpellContainerOptHelper.getEmptyContainerCacheSize();
        }

        static int getEmptySlotArraysSize() {
            return SpellContainerOptHelper.getEmptySlotArraysSize();
        }

        static int getContainerCacheSize() {
            return SpellContainerOptHelper.getContainerCacheSize();
        }

        static int getCachedMaxStrongEntries() {
            return SpellContainerOptHelper.getCachedMaxStrongEntries();
        }

        static int getCachedMaxContainerEntries() {
            return SpellContainerOptHelper.getCachedMaxContainerEntries();
        }

        static int getCachedMaxEmptySlotLength() {
            return SpellContainerOptHelper.getCachedMaxEmptySlotLength();
        }

        static long getEvictions() {
            return SpellContainerOptHelper.getEvictions();
        }
    }
}
