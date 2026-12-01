package com.atmmemopt;

import com.atmmemopt.command.AtmMemOptCommands;
import com.atmmemopt.command.AtmMemOptServerCommands;
import com.atmmemopt.config.AtmMemOptConfig;
import com.atmmemopt.diag.NativeImageTracker;
import com.atmmemopt.mixin.AtmMemOptMixinPlugin;
import com.atmmemopt.opt.climate.ClimateParameterOptHelper;
import com.atmmemopt.opt.enchant.ItemEnchantmentsOptHelper;
import com.atmmemopt.opt.font.FontNativeImageHelper;
import com.atmmemopt.opt.irons.SpellContainerOptHelper;
import com.atmmemopt.opt.model.BakedQuadOptHelper;
import com.atmmemopt.opt.model.ModelBakeryAuditHelper;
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
import com.atmmemopt.opt.startup.AetherOptHelper;
import com.atmmemopt.opt.startup.DataMapPreparseHelper;
import com.atmmemopt.opt.startup.KubeJsSkipLogFilter;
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
import com.atmmemopt.opt.text.LiteralContentsOptHelper;
import com.atmmemopt.opt.text.StyleOptHelper;
import com.atmmemopt.opt.tick.EntityMergeOptHelper;
import com.atmmemopt.opt.tick.EntityPushThrottleHelper;
import com.atmmemopt.opt.tick.MobAiThrottleHelper;
import com.mojang.logging.LogUtils;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.server.packs.resources.ResourceManagerReloadListener;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.fml.event.config.ModConfigEvent;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.RegisterClientCommandsEvent;
import net.neoforged.neoforge.client.event.RegisterClientReloadListenersEvent;
import net.neoforged.neoforge.client.event.ScreenEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.TagsUpdatedEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import org.slf4j.Logger;

@Mod(AtmMemOpt.MOD_ID)
public class AtmMemOpt {
    public static final String MOD_ID = "atmmemopt";
    public static final Logger LOGGER = LogUtils.getLogger();

    public AtmMemOpt(IEventBus modEventBus, ModContainer modContainer) {
        // M31 (diagnostics): earliest observable point for the startup sampler. Self-gates
        // on the early-read enableStartupSampler flag (default OFF) and the physical client.
        StartupSampler.start();

        // M29 extension: install before KubeJS loads its server scripts/datapacks. install()
        // self-gates on KubeJS presence and the early-read value of enableKubeJsSkipLogOpt.
        KubeJsSkipLogFilter.install();

        // M38b: install targeted startup/reload log-spam filter early to cut disk I/O.
        // M-06: applied directly (no mixin), so register it for status like mixin modules.
        if (StartupLogSpamFilter.install()) {
            AtmMemOptMixinPlugin.recordDirectlyApplied("M38b");
        }

        modContainer.registerConfig(ModConfig.Type.COMMON, AtmMemOptConfig.SPEC, "atmmemopt-common.toml");

        // M32/M35/M37/M38a/M43: read early config values before ModConfig finishes loading.
        RecipeParallelDecodeHelper.refreshConfig();
        RecipeMemoizationHelper.refreshConfig();
        ParallelJsonReloadHelper.refreshConfig();
        DataMapPreparseHelper.refreshConfig();
        TagLoaderPreparseHelper.refreshConfig();
        TagLoaderPreparseFingerprint.refreshConfig();
        AetherOptHelper.refreshConfig();
        RegionCompressionOptHelper.applyConfiguredMode();
        // M-06: M38a is applied by a helper rather than a mixin; reflect that in [IO] status.
        if (RegionCompressionOptHelper.isApplied()) {
            AtmMemOptMixinPlugin.recordDirectlyApplied("M38a");
        }

        // Event-driven JVM low-memory guard: auto-purges bounded caches under high heap pressure.
        com.atmmemopt.opt.memory.MemoryPressureGuard.install(AtmMemOpt::purgeBoundedCachesOnMemoryPressure);

        modEventBus.addListener((ModConfigEvent.Loading event) -> refreshCachedConfig(event.getConfig()));
        modEventBus.addListener((ModConfigEvent.Reloading event) -> refreshCachedConfig(event.getConfig()));

        NeoForge.EVENT_BUS.addListener((RegisterCommandsEvent event) ->
                AtmMemOptServerCommands.register(event.getDispatcher()));

        NeoForge.EVENT_BUS.addListener((ServerStoppedEvent event) -> clearWorldScopedCaches());
        NeoForge.EVENT_BUS.addListener((TagsUpdatedEvent event) -> {
            // M3 joins M6/M10/M16 here: Iron's registry objects are replaced on tag reload.
            if (ModList.get().isLoaded("irons_spellbooks")) {
                IronsCacheBridge.clearWeakCache();
            }
            ItemEnchantmentsOptHelper.clearCache();
            DataComponentPatchOptHelper.clearCache();
            TagEntryOptHelper.clearCache();
            // M12: TagsUpdatedEvent marks startup/datapack-reload completion. Only weak refs
            // whose ResourceLocation referent is already cleared are removed, so live
            // interning entries are never affected.
            onReloadCompletion();
            // M35: do NOT clear here — TagsUpdatedEvent fires immediately after RecipeManager.apply()
            // during world load and client sync, which previously wiped all ~73k newly stored entries
            // before they could ever hit on /reload. RecipeMemoizationHelper.globalKey() already hashes
            // every tag in every registry and auto-invalidates whenever any tag actually changes;
            // world exit (ServerStoppedEvent / LoggingOut) and MemoryPressureGuard still clear M35.
            if (FMLEnvironment.dist == Dist.CLIENT) {
                JeiTypedItemStackOptHelper.clearCache();
                JeiFuelRecipeCacheHelper.clearCache();
                if (ModList.get().isLoaded("jei")) {
                    JeiUidMemoBridge.clearCache();
                }
            }
            // M48 diagnostics (default OFF): fingerprint the final merged/bound tag view.
            // Diagnostic-only read; no TagLoader code is injected and no workers are started.
            TagLoaderPreparseFingerprint.onTagsUpdated(event.getRegistryAccess());
        });

        if (FMLEnvironment.dist == Dist.CLIENT) {
            ClientInit.register(modEventBus);
        }

        StartupSampler.recordMarker("AtmMemOpt constructor end");
        LOGGER.info("AtmMemOpt initialized.");
    }

    /**
     * M12 reload/startup-completion trim and cold-entry shrink shared by the TagsUpdatedEvent
     * and client resource-reload hooks. Package-visible so unit tests exercise the exact entry
     * point used by those hooks. No-op while {@link ResourceLocationOptHelper#beginReload()} is
     * active or {@code enablePostLoadCacheTrim} is false.
     */
    static int onReloadCompletion() {
        return ResourceLocationOptHelper.trimClearedEntries()
                + ResourceLocationOptHelper.shrinkColdEntries();
    }

    private static void clearWorldScopedCaches() {
        ItemEnchantmentsOptHelper.clearCache();
        DataComponentPatchOptHelper.clearCache();
        ClimateParameterOptHelper.clearCache();
        TagEntryOptHelper.clearCache();
        StyleOptHelper.clearCache();
        LiteralContentsOptHelper.clearCache();
        NbtInternOptHelper.clearCache();
        com.atmmemopt.opt.tick.BiomeLookupOptHelper.invalidateAll();
        RecipeMemoizationHelper.clearCache(RecipeMemoizationHelper.ClearReason.WORLD_SCOPE);
        RecipeParallelDecodeHelper.resetDiag();
        // m-11: canonicals that otherwise survive until TagsUpdatedEvent / memory pressure
        // must not outlive a world either (logout -> relogin can change registry contents).
        VoxelShapeOptHelper.clearWeakCaches();
        if (FMLEnvironment.dist == Dist.CLIENT) {
            BakedQuadOptHelper.clearCache();
            JeiTypedItemStackOptHelper.clearCache();
            JeiFuelRecipeCacheHelper.clearCache();
            LightTextureOptHelper.reset();
            SkyFogSamplerOptHelper.reset();
            if (ModList.get().isLoaded("jei")) {
                JeiUidMemoBridge.clearCache();
                JeiParallelBridge.resetDiag();
            }
        }
        // Strong Class keys in the render diag maps must not survive logout/server stop.
        BerCullingHelper.clearClassStats();
        EntityCullingHelper.clearClassStats();
        if (ModList.get().isLoaded("irons_spellbooks")) {
            IronsCacheBridge.clearWeakCache();
        }
    }

    private static void purgeBoundedCachesOnMemoryPressure() {
        ItemEnchantmentsOptHelper.clearCache();
        VoxelShapeOptHelper.clearWeakCaches();
        DataComponentPatchOptHelper.clearCache();
        ResourceLocationOptHelper.clearWeakCache();
        ClimateParameterOptHelper.clearCache();
        TagEntryOptHelper.clearCache();
        StyleOptHelper.clearCache();
        LiteralContentsOptHelper.clearCache();
        NbtInternOptHelper.clearCache();
        // C-06: M35's decoded-recipe map is bounded but strongly held; drop it under pressure.
        // clearCache(reason) only resets CACHE + cachedGlobalKey, so memoization semantics stay
        // untouched; the reason is counted separately in M35 status.
        RecipeMemoizationHelper.clearCache(RecipeMemoizationHelper.ClearReason.MEMORY_PRESSURE);
        if (ModList.get().isLoaded("irons_spellbooks")) {
            IronsCacheBridge.clearWeakCache();
        }
        if (FMLEnvironment.dist == Dist.CLIENT) {
            BakedQuadOptHelper.clearCache();
            ModelVertexOptHelper.clearCache();
            JeiTypedItemStackOptHelper.clearCache();
            JeiFuelRecipeCacheHelper.clearCache();
            if (ModList.get().isLoaded("jei")) {
                JeiUidMemoBridge.clearCache();
            }
        }
    }

    private static void refreshCachedConfig(ModConfig config) {
        if (config.getSpec() != AtmMemOptConfig.SPEC) {
            return;
        }
        com.atmmemopt.opt.memory.MemoryPressureGuard.refreshConfig();
        ItemEnchantmentsOptHelper.refreshConfig();
        VoxelShapeOptHelper.refreshConfig();
        DataComponentPatchOptHelper.refreshConfig();
        ResourceLocationOptHelper.refreshConfig();
        ClimateParameterOptHelper.refreshConfig();
        TagEntryOptHelper.refreshConfig();
        ReloadProfiler.refreshConfig();
        KubeJsSkipLogFilter.refreshConfig();
        StartupLogSpamFilter.refreshConfig();
        StyleOptHelper.refreshConfig();
        LiteralContentsOptHelper.refreshConfig();
        NbtInternOptHelper.refreshConfig();
        if (ModList.get().isLoaded("irons_spellbooks")) {
            IronsCacheBridge.refreshConfig();
        }
        MobAiThrottleHelper.refreshConfig();
        EntityPushThrottleHelper.refreshConfig();
        EntityMergeOptHelper.refreshConfig();
        RecipeParallelDecodeHelper.refreshConfig();
        RecipeMemoizationHelper.refreshConfig();
        ParallelJsonReloadHelper.refreshConfig();
        DataMapPreparseHelper.refreshConfig();
        TagLoaderPreparseHelper.refreshConfig();
        TagLoaderPreparseFingerprint.refreshConfig();
        AetherOptHelper.refreshConfig();
        RegionCompressionOptHelper.applyConfiguredMode();
        if (FMLEnvironment.dist == Dist.CLIENT) {
            ClientInit.refreshConfig();
        }
    }

    private static final class IronsCacheBridge {
        private static void clearWeakCache() {
            SpellContainerOptHelper.clearWeakCache();
        }

        private static void refreshConfig() {
            SpellContainerOptHelper.refreshConfig();
        }
    }

    private static final class ClientInit {
        private static void register(IEventBus modEventBus) {
            NeoForge.EVENT_BUS.addListener((RegisterClientCommandsEvent event) ->
                    AtmMemOptCommands.register(event.getDispatcher()));
            if (AtmMemOptConfig.getEarlyBoolean("enableStartupSampler", false)) {
                // TitleScreen#init marks the end of the observable startup window for M31.
                NeoForge.EVENT_BUS.addListener((ScreenEvent.Init.Post event) -> {
                    if (event.getScreen() instanceof TitleScreen) {
                        StartupSampler.onTitleScreen();
                    }
                });
            }
            NeoForge.EVENT_BUS.addListener((ClientPlayerNetworkEvent.LoggingOut event) -> {
                clearWorldScopedCaches();
                BakedQuadOptHelper.clearCache();
                ModelVertexOptHelper.clearCache();
                JeiTypedItemStackOptHelper.clearCache();
                JeiFuelRecipeCacheHelper.clearCache();
                if (ModList.get().isLoaded("jei")) {
                    JeiUidMemoBridge.clearCache();
                }
                FontNativeImageHelper.reset();
                ModelBakeryAuditHelper.reset();
            });
            modEventBus.addListener((RegisterClientReloadListenersEvent event) ->
                    event.registerReloadListener((ResourceManagerReloadListener) resourceManager -> {
                        ResourceLocationOptHelper.beginReload();
                        int cleared;
                        try {
                            cleared = BakedQuadOptHelper.clearCache();
                            ModelVertexOptHelper.clearCache();
                            StyleOptHelper.clearCache();
                            LiteralContentsOptHelper.clearCache();
                            // Diagnostics only: reset font counters and audit reachable staging maps.
                            FontNativeImageHelper.reset();
                            ModelBakeryAuditHelper.audit();
                        } finally {
                            ResourceLocationOptHelper.endReload();
                        }
                        // M12: this listener runs at the end of every client resource reload
                        // (including the startup load). Trim only provably dead weak entries.
                        onReloadCompletion();
                        if (cleared > 0) {
                            LOGGER.debug("[AtmMemOpt] Cleared {} BakedQuad cache entries on resource reload.", cleared);
                        }
                    }));
        }

        private static void refreshConfig() {
            NativeImageTracker.refreshConfig();
            BerCullingHelper.refreshConfig();
            UnfocusedFpsLimitHelper.refreshConfig();
            ParticleCullingHelper.refreshConfig();
            EntityCullingHelper.refreshConfig();
            LightTextureOptHelper.refreshConfig();
            SkyFogSamplerOptHelper.refreshConfig();
            BakedQuadOptHelper.refreshConfig();
            ModelVertexOptHelper.refreshConfig();
            JeiTypedItemStackOptHelper.refreshConfig();
            if (ModList.get().isLoaded("jei")) {
                JeiUidMemoBridge.refreshConfig();
                JeiParallelBridge.refreshConfig();
            }
            FontNativeImageHelper.refreshConfig();
            ModelBakeryAuditHelper.refreshConfig();
        }
    }

    /**
     * Lazy bridge: this class is only initialized on the physical client with JEI present,
     * so the JEI API types in {@link JeiUidMemoizationHelper} never load on a dedicated
     * server or a client without JEI.
     */
    private static final class JeiUidMemoBridge {
        private static void refreshConfig() {
            JeiUidMemoizationHelper.refreshConfig();
        }

        private static void clearCache() {
            JeiUidMemoizationHelper.clearCache();
        }
    }

    /** Lazy bridge for M34; keeps JEI API types off a dedicated server / JEI-less client. */
    private static final class JeiParallelBridge {
        private static void refreshConfig() {
            JeiParallelAddRecipesHelper.refreshConfig();
        }

        private static void resetDiag() {
            JeiParallelAddRecipesHelper.resetDiag();
        }
    }
}
