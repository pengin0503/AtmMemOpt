package com.atmmemopt.command;

import com.atmmemopt.AtmMemOpt;
import com.atmmemopt.config.AtmMemOptConfig;
import com.atmmemopt.diag.NativeImageTracker;
import com.atmmemopt.diag.SpriteMemoryDiagnostics;
import com.atmmemopt.opt.climate.ClimateParameterOptHelper;
import com.atmmemopt.opt.enchant.ItemEnchantmentsOptHelper;
import com.atmmemopt.opt.font.FontNativeImageHelper;
import com.atmmemopt.opt.iris.IrisCachePurger;
import com.atmmemopt.opt.model.BakedQuadOptHelper;
import com.atmmemopt.opt.model.ModelVertexOptHelper;
import com.atmmemopt.opt.jei.JeiParallelAddRecipesHelper;
import com.atmmemopt.opt.jei.JeiFuelRecipeCacheHelper;
import com.atmmemopt.opt.jei.JeiTypedItemStackOptHelper;
import com.atmmemopt.opt.jei.JeiUidMemoizationHelper;
import com.atmmemopt.opt.nbt.NbtInternOptHelper;
import com.atmmemopt.opt.patch.DataComponentPatchOptHelper;
import com.atmmemopt.opt.render.BerCullingHelper;
import com.atmmemopt.opt.render.EntityCullingHelper;
import com.atmmemopt.opt.render.LightTextureOptHelper;
import com.atmmemopt.opt.render.ParticleCullingHelper;
import com.atmmemopt.opt.render.SkyFogSamplerOptHelper;
import com.atmmemopt.opt.render.UnfocusedFpsLimitHelper;
import com.atmmemopt.opt.resloc.ResourceLocationOptHelper;
import com.atmmemopt.opt.shapes.VoxelShapeOptHelper;
import com.atmmemopt.opt.startup.JeiFilterOptHelper;
import com.atmmemopt.opt.startup.RecipeMemoizationHelper;
import com.atmmemopt.opt.startup.RecipeParallelDecodeHelper;
import com.atmmemopt.opt.startup.ReloadProfiler;
import com.atmmemopt.opt.tags.TagEntryOptHelper;
import com.atmmemopt.opt.text.LiteralContentsOptHelper;
import com.atmmemopt.opt.text.StyleOptHelper;
import com.atmmemopt.opt.texture.SpriteMipmapReleaseHelper;
import com.mojang.brigadier.CommandDispatcher;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.ModList;
import net.neoforged.fml.loading.FMLEnvironment;

import java.util.List;

/**
 * Registers /atmmemopt diagnostic and cache-purge commands on the client command dispatcher.
 */
public final class AtmMemOptCommands {
    private AtmMemOptCommands() {
    }

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(
                Commands.literal("atmmemopt")
                        .then(Commands.literal("status")
                                .executes(ctx -> executeStatusSummary(ctx.getSource()))
                                .then(Commands.literal("detail")
                                        .executes(ctx -> executeStatus(ctx.getSource()))))
                        .then(Commands.literal("purge-shader-cache")
                                .executes(ctx -> executePurgeShaderCache(ctx.getSource())))
                        .then(Commands.literal("purge-caches")
                                .executes(ctx -> executePurgeAllCaches(ctx.getSource())))
                        .then(Commands.literal("diag")
                                .then(Commands.literal("nativeimage")
                                        .executes(ctx -> executeNativeImageReport(ctx.getSource()))
                                        .then(Commands.literal("on")
                                                .executes(ctx -> executeNativeImageToggle(ctx.getSource(), true)))
                                        .then(Commands.literal("off")
                                                .executes(ctx -> executeNativeImageToggle(ctx.getSource(), false)))
                                        .then(Commands.literal("reset")
                                                .executes(ctx -> executeNativeImageReset(ctx.getSource()))))
                                .then(Commands.literal("ber")
                                        .executes(ctx -> executeBerDiagReport(ctx.getSource()))
                                        .then(Commands.literal("reset")
                                                .executes(ctx -> executeBerDiagReset(ctx.getSource()))))
                                .then(Commands.literal("entity")
                                        .executes(ctx -> executeEntityDiagReport(ctx.getSource()))
                                        .then(Commands.literal("reset")
                                                .executes(ctx -> executeEntityDiagReset(ctx.getSource()))))
                                .then(Commands.literal("sprites")
                                        .executes(ctx -> executeSpritesDiagReport(ctx.getSource())))
                                .then(Commands.literal("jei-uid")
                                        .executes(ctx -> executeJeiUidDiagReport(ctx.getSource()))
                                        .then(Commands.literal("reset")
                                                .executes(ctx -> executeJeiUidDiagReset(ctx.getSource()))))
                                .then(Commands.literal("jei-addrecipes")
                                        .executes(ctx -> executeJeiAddRecipesDiagReport(ctx.getSource()))
                                        .then(Commands.literal("reset")
                                                .executes(ctx -> executeJeiAddRecipesDiagReset(ctx.getSource()))))
                                .then(Commands.literal("all")
                                        .executes(ctx -> executeAllDiagnostics(ctx.getSource()))))
        );
    }

    private static int executeStatusSummary(CommandSourceStack source) {
        StringBuilder logBuf = new StringBuilder();
        sendAndLog(source, logBuf, Component.literal("=== AtmMemOpt Status (6-Category Summary) ===").withStyle(ChatFormatting.GOLD));
        AtmMemOptServerCommands.appendJvmMemorySummary(source, logBuf);

        long ramHits = ItemEnchantmentsOptHelper.getTotalHits()
                + VoxelShapeOptHelper.getDoubleListHits() + VoxelShapeOptHelper.getDiscreteHits() + VoxelShapeOptHelper.getShapeHits()
                + DataComponentPatchOptHelper.getInternHits() + DataComponentPatchOptHelper.getMapShares()
                + ResourceLocationOptHelper.getNamespaceHits() + ResourceLocationOptHelper.getInstanceHits()
                + ClimateParameterOptHelper.getInternHits() + ClimateParameterOptHelper.getArrayHits()
                + TagEntryOptHelper.getInternHits()
                + StyleOptHelper.getHits()
                + BakedQuadOptHelper.getVertexHits() + BakedQuadOptHelper.getQuadHits()
                + JeiTypedItemStackOptHelper.getPlainHits() + JeiTypedItemStackOptHelper.getPatchedHits()
                + NbtInternOptHelper.getKeyHits() + NbtInternOptHelper.getStringTagHits()
                + LiteralContentsOptHelper.getHits();
        sendAndLog(source, logBuf, Component.literal(String.format(
                "[RAM]  %s (%d active) | dedupHits=%d, mipFreed=%s, quadSaved=%s, autoPurges=%d",
                AtmMemOptConfig.ENABLE_RAM_OPTIMIZATIONS.get() ? "ON" : "OFF",
                com.atmmemopt.mixin.AtmMemOptMixinPlugin.getAppliedCount(com.atmmemopt.OptCategory.RAM),
                ramHits,
                fmtMB(SpriteMipmapReleaseHelper.getEstimatedBytesFreed()),
                fmtMB(BakedQuadOptHelper.getEstimatedBytesSaved()),
                com.atmmemopt.opt.memory.MemoryPressureGuard.getAutoPurges()
        )).withStyle(ChatFormatting.GREEN));

        long gpuSaved = BerCullingHelper.getCulledCount()
                + EntityCullingHelper.getCulledCount() + EntityCullingHelper.getBlobShadowsCulledCount()
                + ParticleCullingHelper.getTotalCulled() + ParticleCullingHelper.getShadowPassRenderSkipped()
                + LightTextureOptHelper.getUpdatesSkipped()
                + SkyFogSamplerOptHelper.getSkyHits() + SkyFogSamplerOptHelper.getFogHits();
        sendAndLog(source, logBuf, Component.literal(String.format(
                "[GPU]  %s (%d active) | culled/skipped=%d (BER=%d, Entity=%d, Particle=%d, LightTex=%d, SkyFog=%d)",
                AtmMemOptConfig.ENABLE_GPU_OPTIMIZATIONS.get() ? "ON" : "OFF",
                com.atmmemopt.mixin.AtmMemOptMixinPlugin.getAppliedCount(com.atmmemopt.OptCategory.GPU),
                gpuSaved,
                BerCullingHelper.getCulledCount(),
                EntityCullingHelper.getCulledCount(),
                ParticleCullingHelper.getTotalCulled() + ParticleCullingHelper.getShadowPassRenderSkipped(),
                LightTextureOptHelper.getUpdatesSkipped(),
                SkyFogSamplerOptHelper.getSkyHits() + SkyFogSamplerOptHelper.getFogHits()
        )).withStyle(ChatFormatting.GREEN));

        AtmMemOptServerCommands.appendCpuLoadIoDiagSummary(source, logBuf);

        sendAndLog(source, logBuf, Component.literal(
                "Tip: run /atmmemopt status detail for full per-feature breakdown."
        ).withStyle(ChatFormatting.GRAY));
        AtmMemOpt.LOGGER.info("\n{}", logBuf);
        return 1;
    }

    private static int executeStatus(CommandSourceStack source) {
        StringBuilder logBuf = new StringBuilder();
        sendAndLog(source, logBuf, Component.literal("=== AtmMemOpt Detailed Status ===").withStyle(ChatFormatting.GOLD));
        AtmMemOptServerCommands.appendJvmMemorySummary(source, logBuf);
        AtmMemOptServerCommands.appendCommonModulesStatus(source, logBuf);

        boolean m4Cfg = ModList.get().isLoaded("iris") && AtmMemOptConfig.ENABLE_IRIS_SHADER_CACHE_PURGE.get();
        sendAndLog(source, logBuf, Component.literal(String.format(
                "M4 (Iris ShaderCache): %s | purges=%d, clearedEntries=%d",
                AtmMemOptServerCommands.formatModuleState("M4", m4Cfg),
                IrisCachePurger.getPurgeCount(),
                IrisCachePurger.getTotalEntriesCleared()
        )).withStyle(ChatFormatting.GREEN));

        sendAndLog(source, logBuf, Component.literal(String.format(
                "M5 (NativeImage Diag): mixin=%s, runtime=%s, sites=%d/%d, dropped=%d, shallow=%s",
                NativeImageTracker.isMixinApplied() ? "APPLIED" : "OFF",
                NativeImageTracker.isRuntimeEnabled() ? "RECORDING" : "PAUSED",
                NativeImageTracker.getSiteCount(),
                NativeImageTracker.getMaxSites(),
                NativeImageTracker.getDroppedSites(),
                NativeImageTracker.isShallow()
        )).withStyle(ChatFormatting.YELLOW));

        boolean m8JeiCfg = ModList.get().isLoaded("jei") && AtmMemOptConfig.ENABLE_JEI_PARALLEL_FILTER.get();
        boolean m8JeiStuffCfg = ModList.get().isLoaded("jeistuff") && AtmMemOptConfig.ENABLE_JEISTUFF_SKIP_LOOT_SCAN.get();
        sendAndLog(source, logBuf, Component.literal(String.format(
                "M8 (Startup/Load): jeiParallel=%s (last=%dms, lazyTips=%d, deferred=%d, deferredDiscarded=%d, fuelCacheHits=%d), jeiStuffSkip=%s (skipped=%d), reloadProfiles=%d",
                AtmMemOptServerCommands.formatModuleState("M8a", m8JeiCfg),
                JeiFilterOptHelper.getLastBuildMs(),
                JeiFilterOptHelper.getLazyTooltipBuilds(),
                JeiFilterOptHelper.getDeferredElementCount(),
                JeiFilterOptHelper.getDeferredDiscarded(),
                JeiFuelRecipeCacheHelper.getHits(),
                AtmMemOptServerCommands.formatModuleState("M8b", m8JeiStuffCfg),
                ReloadProfiler.getJeiStuffLootSkipped(),
                ReloadProfiler.getReloadProfilesLogged()
        )).withStyle(ChatFormatting.GREEN));

        sendAndLog(source, logBuf, Component.literal(String.format(
                "M9a/b (Render Opt): berCull=%s (dist=%d/shadow=%d, culled=%d [shadow=%d], rendered=%d, classStats=%d, cacheEvals=%d), unfocusedFps=%s (%dfps)",
                AtmMemOptServerCommands.formatModuleState("M9a", AtmMemOptConfig.ENABLE_BER_DISTANCE_CULLING.get()),
                BerCullingHelper.getCachedMaxDist(),
                BerCullingHelper.getCachedShadowMaxDist(),
                BerCullingHelper.getCulledCount(),
                BerCullingHelper.getShadowCulledCount(),
                BerCullingHelper.getRenderedCount(),
                BerCullingHelper.getClassStatsSize(),
                BerCullingHelper.getWhitelistCacheEvaluations(),
                AtmMemOptServerCommands.formatModuleState("M9b", AtmMemOptConfig.ENABLE_UNFOCUSED_FPS_LIMIT.get()),
                UnfocusedFpsLimitHelper.getCachedLimit()
        )).withStyle(ChatFormatting.GREEN));

        sendAndLog(source, logBuf, Component.literal(String.format(
                "M9c/d (Cull Opt): particleCull=%s (dist=%d, culled=%d [dist=%d, unfocus=%d]), entityCull=%s (dist=%d/%d/%d, culled=%d [shadowPass=%d, blobShadow=%d, nameTag=%d], classStats=%d, cacheEvals=%d)",
                AtmMemOptServerCommands.formatModuleState("M9c", AtmMemOptConfig.ENABLE_PARTICLE_DISTANCE_CULLING.get()),
                ParticleCullingHelper.getCachedMaxDist(),
                ParticleCullingHelper.getTotalCulled(),
                ParticleCullingHelper.getCulledDistance(),
                ParticleCullingHelper.getCulledUnfocused(),
                AtmMemOptServerCommands.formatModuleState("M9d", AtmMemOptConfig.ENABLE_ENTITY_DISTANCE_CULLING.get()),
                EntityCullingHelper.getCachedGeneralDist(),
                EntityCullingHelper.getCachedItemDist(),
                EntityCullingHelper.getCachedXpDist(),
                EntityCullingHelper.getCulledCount(),
                EntityCullingHelper.getShadowPassCulledCount(),
                EntityCullingHelper.getBlobShadowsCulledCount(),
                EntityCullingHelper.getNameTagsCulledCount(),
                EntityCullingHelper.getClassStatsSize(),
                EntityCullingHelper.getWhitelistCacheEvaluations()
        )).withStyle(ChatFormatting.GREEN));

        sendAndLog(source, logBuf, Component.literal(String.format(
                "M14 (SpriteMipmap): %s | spritesTrimmed=%d, reTrims=%d, mipImagesClosed=%d, estFreed=%s",
                AtmMemOptServerCommands.formatModuleState("M14", AtmMemOptConfig.ENABLE_SPRITE_MIPMAP_RELEASE.get()),
                SpriteMipmapReleaseHelper.getSpritesTrimmed(),
                SpriteMipmapReleaseHelper.getReTrims(),
                SpriteMipmapReleaseHelper.getImagesClosed(),
                fmtMB(SpriteMipmapReleaseHelper.getEstimatedBytesFreed())
        )).withStyle(ChatFormatting.GREEN));

        sendAndLog(source, logBuf, Component.literal(String.format(
                "M24 (Font NativeImage): %s (AUDIT ONLY - no release) | imagesClosed=%d, estFreed=%s, observed=%d, providerCloses=%d, estObserved=%s",
                AtmMemOptServerCommands.formatModuleState("M24", AtmMemOptConfig.ENABLE_FONT_NATIVE_IMAGE_RELEASE.get()),
                FontNativeImageHelper.getImagesClosed(),
                fmtMB(FontNativeImageHelper.getEstimatedBytesFreed()),
                FontNativeImageHelper.getImagesObserved(),
                FontNativeImageHelper.getProviderCloses(),
                fmtMB(FontNativeImageHelper.getEstimatedObservedBytes())
        )).withStyle(ChatFormatting.GREEN));

        sendAndLog(source, logBuf, Component.literal(String.format(
                "M15/17 (BakedQuad): %s | vertHits=%d, quadHits=%d, estSaved=%s, vertex=%d/%d, quad=%d/%d, capRej=%d/%d, postBake=%d, evicted=%d",
                AtmMemOptServerCommands.formatModuleState("M15", AtmMemOptConfig.ENABLE_BAKED_QUAD_VERTEX_DEDUP.get()),
                BakedQuadOptHelper.getVertexHits(),
                BakedQuadOptHelper.getQuadHits(),
                fmtMB(BakedQuadOptHelper.getEstimatedBytesSaved()),
                BakedQuadOptHelper.getCacheSize(),
                BakedQuadOptHelper.getCachedMaxEntries(),
                BakedQuadOptHelper.getQuadCacheSize(),
                BakedQuadOptHelper.getCachedMaxQuadEntries(),
                BakedQuadOptHelper.getVertexCapRejections(),
                BakedQuadOptHelper.getQuadCapRejections(),
                BakedQuadOptHelper.getInternedPostBake(),
                BakedQuadOptHelper.getEvictions()
        )).withStyle(ChatFormatting.GREEN));

        sendAndLog(source, logBuf, Component.literal(String.format(
                "M27 (ModelVertex): %s | hits=%d, cache=%d/%d, capRej=%d, evicted=%d",
                AtmMemOptServerCommands.formatModuleState("M27", AtmMemOptConfig.ENABLE_MODEL_VERTEX_DEDUP.get()),
                ModelVertexOptHelper.getHits(),
                ModelVertexOptHelper.getCacheSize(),
                ModelVertexOptHelper.getCachedMaxEntries(),
                ModelVertexOptHelper.getCapRejections(),
                ModelVertexOptHelper.getEvictions()
        )).withStyle(ChatFormatting.GREEN));

        boolean m28Cfg = ModList.get().isLoaded("jei") && AtmMemOptConfig.ENABLE_JEI_TYPED_ITEM_STACK_DEDUP.get();
        sendAndLog(source, logBuf, Component.literal(String.format(
                "M28 (JEI TypedItemStack): %s | plainHits=%d, patchedHits=%d, cache=%d+%d/%d, capRej=%d, evicted=%d, trims=%d, trimPurged=%d, lastTrim=%d->%d, shrinks=%d, shrunk=%d, lastShrink=%d->%d, estShrinkFreed=%s",
                AtmMemOptServerCommands.formatModuleState("M28", m28Cfg),
                JeiTypedItemStackOptHelper.getPlainHits(),
                JeiTypedItemStackOptHelper.getPatchedHits(),
                JeiTypedItemStackOptHelper.getPlainCacheSize(),
                JeiTypedItemStackOptHelper.getPatchedCacheSize(),
                JeiTypedItemStackOptHelper.getCachedMaxEntries(),
                JeiTypedItemStackOptHelper.getCapRejections(),
                JeiTypedItemStackOptHelper.getEvictions(),
                JeiTypedItemStackOptHelper.getTrimRuns(),
                JeiTypedItemStackOptHelper.getTrimPurged(),
                JeiTypedItemStackOptHelper.getLastTrimBefore(),
                JeiTypedItemStackOptHelper.getLastTrimAfter(),
                JeiTypedItemStackOptHelper.getShrinkRuns(),
                JeiTypedItemStackOptHelper.getShrinkEvicted(),
                JeiTypedItemStackOptHelper.getLastShrinkBefore(),
                JeiTypedItemStackOptHelper.getLastShrinkAfter(),
                fmtMB(JeiTypedItemStackOptHelper.getEstimatedShrinkBytesFreed())
        )).withStyle(ChatFormatting.GREEN));

        // M35 is emitted once, by appendCommonModulesStatus() above (shared with the server
        // command). Do not add a second M35 line here; it duplicated the detail output.

        if (ModList.get().isLoaded("jei")) {
            boolean m33Cfg = AtmMemOptConfig.ENABLE_JEI_UID_MEMOIZATION.get();
            sendAndLog(source, logBuf, Component.literal(String.format(
                    "M33 (JEI UID memo): %s | %s | distinctUid[Ingredient=%d,Recipe=%d] (compare ON vs OFF: must match)",
                    AtmMemOptServerCommands.formatModuleState("M33", m33Cfg),
                    JeiUidMemoBridge.status(),
                    JeiUidMemoBridge.distinctIngredientUids(),
                    JeiUidMemoBridge.distinctRecipeUids()
            )).withStyle(ChatFormatting.GREEN));
            boolean m34Cfg = AtmMemOptConfig.ENABLE_JEI_PARALLEL_ADD_RECIPES.get();
            sendAndLog(source, logBuf, Component.literal(String.format(
                    "M34 (JEI addRecipes parallel): %s | %s",
                    AtmMemOptServerCommands.formatModuleState("M34", m34Cfg),
                    JeiParallelBridge.status()
            )).withStyle(ChatFormatting.GREEN));
        }

        sendAndLog(source, logBuf, Component.literal(String.format(
                "M39/42 (GPU/Client Opt): lightTex=%s (skipped=%d, ran=%d), shadowParticleSkips=%d, skyFogCache=%s (skyHits=%d, fogHits=%d, misses=%d)",
                AtmMemOptServerCommands.formatModuleState("M39a", AtmMemOptConfig.ENABLE_LIGHT_TEXTURE_CACHE.get()),
                LightTextureOptHelper.getUpdatesSkipped(),
                LightTextureOptHelper.getUpdatesExecuted(),
                ParticleCullingHelper.getShadowPassRenderSkipped(),
                AtmMemOptServerCommands.formatModuleState("M42", AtmMemOptConfig.ENABLE_SKY_FOG_SAMPLER_CACHE.get()),
                SkyFogSamplerOptHelper.getSkyHits(),
                SkyFogSamplerOptHelper.getFogHits(),
                SkyFogSamplerOptHelper.getMisses()
        )).withStyle(ChatFormatting.GREEN));

        if (ModList.get().isLoaded("oracle_index")) {
            boolean m44Cfg = AtmMemOptConfig.ENABLE_ORACLE_INDEX_LAZY_EMBEDDINGS.get();
            sendAndLog(source, logBuf, Component.literal(String.format(
                    "M44 (Oracle Index Lazy ONNX): %s | deferred=%d, triggeredOnDemand=%d",
                    AtmMemOptServerCommands.formatModuleState("M44", m44Cfg),
                    com.atmmemopt.opt.startup.OracleIndexOptHelper.getDeferredCount(),
                    com.atmmemopt.opt.startup.OracleIndexOptHelper.getTriggeredOnDemand()
            )).withStyle(ChatFormatting.GREEN));
        }

        AtmMemOpt.LOGGER.info("\n{}", logBuf);
        return 1;
    }

    private static int executePurgeShaderCache(CommandSourceStack source) {
        if (!ModList.get().isLoaded("iris")) {
            source.sendSuccess(() -> Component.literal(
                    "[AtmMemOpt] Iris is not loaded."
            ).withStyle(ChatFormatting.RED), false);
            return 0;
        }
        IrisCachePurger.PurgeResult res = IrisCachePurger.purgeNow();
        Component msg = Component.literal(String.format(
                "[AtmMemOpt] Purged Iris/glsl_transformer caches: transformCache=%d, buildCache=%d, parseCache=%d, secondaryCache=%d, streams=%d",
                res.transformCache(), res.buildCache(), res.parseCache(), res.secondaryCache(), res.clearedStreams()
        )).withStyle(ChatFormatting.GREEN);
        source.sendSuccess(() -> msg, false);
        AtmMemOpt.LOGGER.info("{}", msg.getString());
        return 1;
    }

    private static int executeNativeImageReport(CommandSourceStack source) {
        if (!NativeImageTracker.isMixinApplied()) {
            source.sendSuccess(() -> Component.literal(
                    "[AtmMemOpt] NativeImage diagnostics mixin is OFF. Set enableNativeImageDiagnostics = true in config/atmmemopt-common.toml and restart."
            ).withStyle(ChatFormatting.RED), false);
            return 0;
        }

        NativeImageTracker.Totals totals = NativeImageTracker.getTotals();
        List<NativeImageTracker.SiteSnapshot> top = NativeImageTracker.getTopUnclosed(20);

        StringBuilder logBuf = new StringBuilder();
        sendAndLog(source, logBuf, Component.literal(String.format(
                "=== NativeImage Diagnostics (created=%d, closed=%d, unclosed=%d, sites=%d/%d, dropped=%d, shallow=%s, recording=%s) ===",
                totals.created(), totals.closed(), totals.unclosed(), totals.distinctSites(),
                NativeImageTracker.getMaxSites(), NativeImageTracker.getDroppedSites(),
                NativeImageTracker.isShallow(),
                NativeImageTracker.isRuntimeEnabled() ? "ON" : "OFF"
        )).withStyle(ChatFormatting.GOLD));

        if (top.isEmpty()) {
            sendAndLog(source, logBuf, Component.literal("No unclosed NativeImage allocations recorded.").withStyle(ChatFormatting.GREEN));
        } else {
            int rank = 1;
            for (NativeImageTracker.SiteSnapshot s : top) {
                sendAndLog(source, logBuf, Component.literal(String.format(
                        "#%02d unclosed=%d (created=%d, closed=%d) | %s",
                        rank++, s.unclosed(), s.created(), s.closed(), s.site()
                )).withStyle(ChatFormatting.WHITE));
            }
        }

        AtmMemOpt.LOGGER.info("\n{}", logBuf);
        return 1;
    }

    private static int executeNativeImageToggle(CommandSourceStack source, boolean enable) {
        if (!NativeImageTracker.isMixinApplied()) {
            source.sendSuccess(() -> Component.literal(
                    "[AtmMemOpt] NativeImage mixin is not loaded. Enable enableNativeImageDiagnostics in config/atmmemopt-common.toml and restart first."
            ).withStyle(ChatFormatting.RED), false);
            return 0;
        }
        NativeImageTracker.setRuntimeEnabled(enable);
        source.sendSuccess(() -> Component.literal(
                "[AtmMemOpt] NativeImage tracking " + (enable ? "ENABLED." : "PAUSED.")
        ).withStyle(ChatFormatting.GREEN), false);
        return 1;
    }

    private static int executeNativeImageReset(CommandSourceStack source) {
        NativeImageTracker.reset();
        source.sendSuccess(() -> Component.literal(
                "[AtmMemOpt] NativeImage tracking counters cleared."
        ).withStyle(ChatFormatting.GREEN), false);
        return 1;
    }

    private static int executePurgeAllCaches(CommandSourceStack source) {
        // Route through the server-side bridge; no direct optional-helper reference here.
        int m3Cleared = ModList.get().isLoaded("irons_spellbooks")
                ? AtmMemOptServerCommands.IronsSpellbooksBridge.clearWeakCache() : 0;
        int m4Cleared = ModList.get().isLoaded("iris") ? IrisCachePurger.purgeNow().totalEntries() : 0;
        int m6Cleared = ItemEnchantmentsOptHelper.clearCache();
        int m7Cleared = VoxelShapeOptHelper.clearWeakCaches();
        int m10Cleared = DataComponentPatchOptHelper.clearCache();
        int m12Cleared = ResourceLocationOptHelper.clearWeakCache();
        int m13Cleared = ClimateParameterOptHelper.clearCache();
        int m15Cleared = BakedQuadOptHelper.clearCache();
        int m16Cleared = TagEntryOptHelper.clearCache();
        int m22Cleared = StyleOptHelper.clearCache();
        int m27Cleared = ModelVertexOptHelper.clearCache();
        int m28Cleared = JeiTypedItemStackOptHelper.clearCache();
        // JEI helpers are client-only; mirror AtmMemOpt's Dist guard for the fuel cache.
        if (FMLEnvironment.dist == Dist.CLIENT) {
            JeiFuelRecipeCacheHelper.clearCache();
        }
        int m33Cleared = ModList.get().isLoaded("jei") ? JeiUidMemoBridge.clearCache() : 0;
        // M32/M34: diagnostic snapshots only; the learned blocklists are safety state
        // and are preserved on purpose.
        RecipeParallelDecodeHelper.resetDiag();
        int m35Cleared = RecipeMemoizationHelper.clearCache();
        RecipeMemoizationHelper.resetDiag();
        int m40Cleared = NbtInternOptHelper.clearCache() + LiteralContentsOptHelper.clearCache();
        if (ModList.get().isLoaded("jei")) {
            JeiParallelBridge.resetDiag();
        }

        Component msg = Component.literal(String.format(
                "[AtmMemOpt] Purged caches: M3=%d, M4=%d, M6=%d, M7=%d, M10=%d, M12=%d, M13=%d, M15=%d, M16=%d, M22=%d, M27=%d, M28=%d, M33=%d, M35=%d, M40=%d",
                m3Cleared, m4Cleared, m6Cleared, m7Cleared, m10Cleared, m12Cleared, m13Cleared, m15Cleared, m16Cleared,
                m22Cleared, m27Cleared, m28Cleared, m33Cleared, m35Cleared, m40Cleared
        )).withStyle(ChatFormatting.GREEN);
        source.sendSuccess(() -> msg, false);
        AtmMemOpt.LOGGER.info("{}", msg.getString());
        return 1;
    }

    private static int executeBerDiagReport(CommandSourceStack source) {
        List<BerCullingHelper.BerDiagSnapshot> top = BerCullingHelper.getTopBerStats(20);
        StringBuilder logBuf = new StringBuilder();
        sendAndLog(source, logBuf, Component.literal(String.format(
                "=== BER Culling Diagnostics (dist=%d, rendered=%d, culled=%d, classStats=%d, cacheEvals=%d) ===",
                BerCullingHelper.getCachedMaxDist(),
                BerCullingHelper.getRenderedCount(),
                BerCullingHelper.getCulledCount(),
                BerCullingHelper.getClassStatsSize(),
                BerCullingHelper.getWhitelistCacheEvaluations()
        )).withStyle(ChatFormatting.GOLD));

        if (top.isEmpty()) {
            sendAndLog(source, logBuf, Component.literal("No BER dispatches recorded yet.").withStyle(ChatFormatting.GREEN));
        } else {
            int rank = 1;
            for (BerCullingHelper.BerDiagSnapshot s : top) {
                sendAndLog(source, logBuf, Component.literal(String.format(
                        "#%02d rendered=%d, culled=%d%s | %s",
                        rank++, s.rendered(), s.culled(),
                        s.whitelisted() ? " [WHITELIST]" : "",
                        s.className()
                )).withStyle(ChatFormatting.WHITE));
            }
        }
        AtmMemOpt.LOGGER.info("\n{}", logBuf);
        return 1;
    }

    private static int executeBerDiagReset(CommandSourceStack source) {
        BerCullingHelper.resetDiag();
        source.sendSuccess(() -> Component.literal(
                "[AtmMemOpt] BER diagnostic counters cleared."
        ).withStyle(ChatFormatting.GREEN), false);
        return 1;
    }

    private static int executeEntityDiagReport(CommandSourceStack source) {
        List<EntityCullingHelper.EntityDiagSnapshot> top = EntityCullingHelper.getTopEntityStats(20);
        StringBuilder logBuf = new StringBuilder();
        sendAndLog(source, logBuf, Component.literal(String.format(
                "=== Entity Culling Diagnostics (dist=%d/item=%d/xp=%d, rendered=%d, culled=%d, classStats=%d, cacheEvals=%d) ===",
                EntityCullingHelper.getCachedGeneralDist(),
                EntityCullingHelper.getCachedItemDist(),
                EntityCullingHelper.getCachedXpDist(),
                EntityCullingHelper.getRenderedCount(),
                EntityCullingHelper.getCulledCount(),
                EntityCullingHelper.getClassStatsSize(),
                EntityCullingHelper.getWhitelistCacheEvaluations()
        )).withStyle(ChatFormatting.GOLD));

        if (top.isEmpty()) {
            sendAndLog(source, logBuf, Component.literal("No entity renders recorded yet.").withStyle(ChatFormatting.GREEN));
        } else {
            int rank = 1;
            for (EntityCullingHelper.EntityDiagSnapshot s : top) {
                sendAndLog(source, logBuf, Component.literal(String.format(
                        "#%02d rendered=%d, culled=%d%s | %s",
                        rank++, s.rendered(), s.culled(),
                        s.whitelisted() ? " [WHITELIST]" : "",
                        s.className()
                )).withStyle(ChatFormatting.WHITE));
            }
        }
        AtmMemOpt.LOGGER.info("\n{}", logBuf);
        return 1;
    }

    private static int executeEntityDiagReset(CommandSourceStack source) {
        EntityCullingHelper.resetDiag();
        source.sendSuccess(() -> Component.literal(
                "[AtmMemOpt] Entity diagnostic counters cleared."
        ).withStyle(ChatFormatting.GREEN), false);
        return 1;
    }

    private static int executeSpritesDiagReport(CommandSourceStack source) {
        SpriteMemoryDiagnostics.Report report = SpriteMemoryDiagnostics.inspect();
        StringBuilder logBuf = new StringBuilder();
        sendAndLog(source, logBuf, Component.literal(String.format(
                "=== SpriteAtlas NativeImage Diagnostics (atlases=%d, sprites=%d, animated=%d, liveImg=%d, closedImg=%d, estNative=%s) ===",
                report.atlases().size(),
                report.totalSprites(),
                report.totalAnimated(),
                report.totalLiveImages(),
                report.totalClosedImages(),
                fmtMB(report.totalNativeBytes())
        )).withStyle(ChatFormatting.GOLD));

        int rank = 1;
        for (SpriteMemoryDiagnostics.AtlasSummary a : report.atlases()) {
            sendAndLog(source, logBuf, Component.literal(String.format(
                    "#%02d %s | sprites=%d (anim=%d), liveImg=%d, closedImg=%d, estNative=%s",
                    rank++, a.atlasId(), a.sprites(), a.animated(), a.liveImages(), a.closedImages(), fmtMB(a.nativeBytes())
            )).withStyle(ChatFormatting.WHITE));
        }
        AtmMemOpt.LOGGER.info("\n{}", logBuf);
        return 1;
    }

    private static int executeJeiUidDiagReport(CommandSourceStack source) {
        if (!ModList.get().isLoaded("jei")) {
            source.sendSuccess(() -> Component.literal(
                    "[AtmMemOpt] JEI is not loaded."
            ).withStyle(ChatFormatting.RED), false);
            return 0;
        }
        String report = "[AtmMemOpt] " + JeiUidMemoBridge.status();
        Component msg = Component.literal(report).withStyle(ChatFormatting.GOLD);
        source.sendSuccess(() -> msg, false);
        AtmMemOpt.LOGGER.info("{}", report);
        return 1;
    }

    private static int executeJeiUidDiagReset(CommandSourceStack source) {
        if (!ModList.get().isLoaded("jei")) {
            source.sendSuccess(() -> Component.literal(
                    "[AtmMemOpt] JEI is not loaded."
            ).withStyle(ChatFormatting.RED), false);
            return 0;
        }
        JeiUidMemoBridge.resetDiag();
        source.sendSuccess(() -> Component.literal(
                "[AtmMemOpt] JEI UID memoization diagnostics cleared."
        ).withStyle(ChatFormatting.GREEN), false);
        return 1;
    }

    private static int executeJeiAddRecipesDiagReport(CommandSourceStack source) {
        if (!ModList.get().isLoaded("jei")) {
            source.sendSuccess(() -> Component.literal(
                    "[AtmMemOpt] JEI is not loaded."
            ).withStyle(ChatFormatting.RED), false);
            return 0;
        }
        String report = "[AtmMemOpt] " + JeiParallelBridge.status();
        Component msg = Component.literal(report).withStyle(ChatFormatting.GOLD);
        source.sendSuccess(() -> msg, false);
        AtmMemOpt.LOGGER.info("{}", report);
        return 1;
    }

    private static int executeJeiAddRecipesDiagReset(CommandSourceStack source) {
        if (!ModList.get().isLoaded("jei")) {
            source.sendSuccess(() -> Component.literal(
                    "[AtmMemOpt] JEI is not loaded."
            ).withStyle(ChatFormatting.RED), false);
            return 0;
        }
        JeiParallelBridge.resetDiag();
        source.sendSuccess(() -> Component.literal(
                "[AtmMemOpt] JEI addRecipes diagnostics cleared (learned category blocklist preserved)."
        ).withStyle(ChatFormatting.GREEN), false);
        return 1;
    }

    private static int executeAllDiagnostics(CommandSourceStack source) {
        executeStatus(source);
        executeSpritesDiagReport(source);
        executeBerDiagReport(source);
        executeEntityDiagReport(source);
        if (NativeImageTracker.isMixinApplied()) {
            executeNativeImageReport(source);
        }
        return 1;
    }

    private static void sendAndLog(CommandSourceStack source, StringBuilder logBuf, Component msg) {
        source.sendSuccess(() -> msg, false);
        logBuf.append(msg.getString()).append('\n');
    }

    private static String fmtMB(long bytes) {
        if (bytes < 0) {
            return "N/A";
        }
        return String.format("%.1f MB", bytes / (1024.0 * 1024.0));
    }

    /** Lazy bridge; only initialized when JEI is actually loaded (JEI API types in helper). */
    private static final class JeiUidMemoBridge {
        private static String status() {
            return JeiUidMemoizationHelper.status();
        }

        private static int distinctIngredientUids() {
            return JeiUidMemoizationHelper.getDistinctIngredientUids();
        }

        private static int distinctRecipeUids() {
            return JeiUidMemoizationHelper.getDistinctRecipeUids();
        }

        private static int clearCache() {
            return JeiUidMemoizationHelper.clearCache();
        }

        private static void resetDiag() {
            JeiUidMemoizationHelper.resetDiag();
        }
    }

    /** Lazy bridge for M34; only initialized with JEI present (JEI API types in helper). */
    private static final class JeiParallelBridge {
        private static String status() {
            return JeiParallelAddRecipesHelper.status();
        }

        private static void resetDiag() {
            JeiParallelAddRecipesHelper.resetDiag();
        }
    }
}
