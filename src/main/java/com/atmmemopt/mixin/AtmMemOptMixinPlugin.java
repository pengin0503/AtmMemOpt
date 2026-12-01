package com.atmmemopt.mixin;

import com.atmmemopt.OptCategory;
import com.atmmemopt.config.AtmMemOptConfig;
import net.neoforged.fml.loading.LoadingModList;
import org.objectweb.asm.tree.ClassNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

import java.util.EnumMap;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Controls conditional application of AtmMemOpt mixins based on target mod presence
 * (LoadingModList), category master switches ([categories]), and per-feature flags ([modules]).
 */
public class AtmMemOptMixinPlugin implements IMixinConfigPlugin {
    private static final Logger LOGGER = LoggerFactory.getLogger("AtmMemOptMixinPlugin");
    private static final String MIXIN_PACKAGE_PREFIX = "com.atmmemopt.mixin.";
    private static final Set<String> APPLIED_MODULES = ConcurrentHashMap.newKeySet();
    private static final Set<String> DEGRADED_MODULES = ConcurrentHashMap.newKeySet();
    private static final EnumMap<OptCategory, Set<String>> APPLIED_BY_CATEGORY = new EnumMap<>(OptCategory.class);

    static {
        for (OptCategory cat : OptCategory.values()) {
            APPLIED_BY_CATEGORY.put(cat, ConcurrentHashMap.newKeySet());
        }
    }

    public static boolean isModuleApplied(String moduleId) {
        return APPLIED_MODULES.contains(moduleId);
    }

    /** M-06: true when a require=0 injector's target could not be resolved at apply time. */
    public static boolean isModuleDegraded(String moduleId) {
        return DEGRADED_MODULES.contains(moduleId);
    }

    /** Marks enabled modules degraded and logs one clear WARN per module. */
    private static void markDegraded(String moduleId, String reason) {
        if (isModuleApplied(moduleId) && DEGRADED_MODULES.add(moduleId)) {
            LOGGER.warn("[AtmMemOpt] Module {} DEGRADED: {}; /atmmemopt status will show DEGRADED.",
                    moduleId, reason);
        }
    }

    /**
     * Same standard as the pre-existing SpellContainer lambda check: verify that the
     * target method(s) the require=0 injectors rely on actually exist in the transformed
     * class. We do not change require values (a version drift must not crash startup).
     */
    private static boolean hasMethod(ClassNode targetClass, String name, String descriptor) {
        for (var method : targetClass.methods) {
            if (name.equals(method.name) && (descriptor == null || descriptor.equals(method.desc))) {
                return true;
            }
        }
        return false;
    }

    public static int getAppliedCount(OptCategory category) {
        Set<String> set = APPLIED_BY_CATEGORY.get(category);
        return set == null ? 0 : set.size();
    }

    public static boolean isCategoryEnabledEarly(OptCategory category) {
        return AtmMemOptConfig.getEarlyBoolean(category.configKey(), true);
    }

    private static boolean recordAndReturn(String moduleId, boolean apply) {
        OptCategory category = OptCategory.ofModule(moduleId);
        boolean effective = apply && isCategoryEnabledEarly(category);
        if (effective) {
            APPLIED_MODULES.add(moduleId);
            APPLIED_BY_CATEGORY.get(category).add(moduleId);
        }
        return effective;
    }

    /** M-06: register a module applied directly by a helper/constructor (no mixin hook). */
    public static void recordDirectlyApplied(String moduleId) {
        recordAndReturn(moduleId, true);
    }

    @Override
    public void onLoad(String mixinPackage) {
        LOGGER.info("AtmMemOptMixinPlugin loaded for package {}", mixinPackage);
    }

    @Override
    public String getRefMapperConfig() {
        return null;
    }

    @Override
    public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        if (!mixinClassName.startsWith(MIXIN_PACKAGE_PREFIX)) {
            // Fail closed: mixins outside our package are not part of this mod's config
            // gates, so applying them blindly would bypass every toggle below.
            LOGGER.warn("[AtmMemOpt] Mixin '{}' is outside the mod's mixin package; skipping it.", mixinClassName);
            return false;
        }
        String relative = mixinClassName.substring(MIXIN_PACKAGE_PREFIX.length());

        // Module 1: owo-lib DerivedComponentMap optimization
        if (relative.startsWith("owo.")) {
            return recordAndReturn("M1", isModPresent("owo") && AtmMemOptConfig.getEarlyBoolean("enableOwoDerivedMapOpt", true));
        }

        // Module 2: PatchedDataComponentMap optimization
        if (relative.startsWith("components.")) {
            return recordAndReturn("M2", AtmMemOptConfig.getEarlyBoolean("enablePatchedComponentMapOpt", true));
        }

        // Module 3: Iron's Spellbooks SpellContainer sharing
        if (relative.startsWith("irons.")) {
            return recordAndReturn("M3", isModPresent("irons_spellbooks") && AtmMemOptConfig.getEarlyBoolean("enableIronsSpellContainerOpt", true));
        }

        // Module 4: Iris / glsl_transformer cache purge
        if (relative.startsWith("iris.")) {
            return recordAndReturn("M4", isModPresent("iris") && AtmMemOptConfig.getEarlyBoolean("enableIrisShaderCachePurge", true));
        }

        // Module 5: NativeImage diagnostics (default OFF). EARLY-READ FLAG: read straight
        // from the config file here because mixins must decide before the spec loads;
        // the ModConfigSpec value is not consulted, so a change requires a restart.
        if (relative.startsWith("diag.")) {
            boolean enabled = AtmMemOptConfig.getEarlyBoolean("enableNativeImageDiagnostics", false);
            boolean applied = recordAndReturn("M5", enabled);
            if (applied && relative.equals("diag.NativeImageDiagMixin")) {
                com.atmmemopt.diag.NativeImageTracker.markMixinApplied();
            }
            return applied;
        }

        // Module 6: ItemEnchantments interning
        if (relative.startsWith("enchant.")) {
            return recordAndReturn("M6", AtmMemOptConfig.getEarlyBoolean("enableItemEnchantmentsOpt", true));
        }

        // Module 7: VoxelShape / DoubleArrayList deduplication
        if (relative.startsWith("shapes.")) {
            return recordAndReturn("M7", AtmMemOptConfig.getEarlyBoolean("enableVoxelShapeOpt", true));
        }

        // Module 8: Startup & world-load optimizations
        if (relative.equals("startup.JeiElementSearchMixin")
                || relative.equals("startup.JeiElementPrefixParserInvoker")
                || relative.equals("startup.JeiIngredientFilterInvoker")
                || relative.equals("startup.JeiIngredientFilterRegistrationMixin")) {
            return recordAndReturn("M8a", isModPresent("jei") && AtmMemOptConfig.getEarlyBoolean("enableJeiParallelFilter", true));
        }
        if (relative.equals("startup.JeiStuffLootRecipesMixin")) {
            return recordAndReturn("M8b", isModPresent("jeistuff") && AtmMemOptConfig.getEarlyBoolean("enableJeiStuffSkipLootScan", true));
        }
        if (relative.equals("startup.SimpleReloadInstanceMixin")) {
            // M8c is a diagnostic (default OFF), kept in sync with the ModConfigSpec default.
            boolean reloadProfiler = AtmMemOptConfig.getEarlyBoolean("enableReloadProfiler", false);
            // M25 reuses this mixin's points; it is only recorded as applied when both its
            // own toggle and the M8c mixin gate are on (fail closed).
            if (reloadProfiler && AtmMemOptConfig.getEarlyBoolean("enableReloadArtifactAudit", false)) {
                recordAndReturn("M25", true);
            }
            return recordAndReturn("M8c", reloadProfiler);
        }

        // Module 9: Render CPU/GPU optimizations
        if (relative.equals("render.BlockEntityRenderDispatcherMixin")) {
            return recordAndReturn("M9a", AtmMemOptConfig.getEarlyBoolean("enableBerDistanceCulling", true));
        }
        if (relative.equals("render.MinecraftFpsLimitMixin")) {
            return recordAndReturn("M9b", AtmMemOptConfig.getEarlyBoolean("enableUnfocusedFpsLimit", true));
        }
        if (relative.equals("render.ParticleEngineMixin")) {
            return recordAndReturn("M9c", AtmMemOptConfig.getEarlyBoolean("enableParticleDistanceCulling", true));
        }
        if (relative.equals("render.EntityRenderDispatcherMixin")) {
            return recordAndReturn("M9d", AtmMemOptConfig.getEarlyBoolean("enableEntityDistanceCulling", true));
        }
        // Nameplate culling has its own toggle so users can keep entity culling while
        // leaving all nameplates visible (default ON to preserve existing behaviour).
        // EARLY-READ FLAG: this value comes from the config file here (before the spec
        // loads) because the mixin must decide now; spec/GUI edits require a restart.
        if (relative.equals("render.EntityRendererNameTagMixin")) {
            return recordAndReturn("M9d", AtmMemOptConfig.getEarlyBoolean("enableEntityDistanceCulling", true)
                    && AtmMemOptConfig.getEarlyBoolean("enableNameplateCulling", true));
        }
        // Module 39a (GPU/Client CPU): LightTexture redundant GPU upload skip
        if (relative.equals("render.LightTextureOptMixin")) {
            return recordAndReturn("M39a", AtmMemOptConfig.getEarlyBoolean("enableLightTextureCache", true));
        }
        // Module 42 (Client CPU/GPU): Sky & Fog CubicSampler biome-blend cache
        if (relative.equals("render.ClientLevelSkyColorMixin")
                || relative.equals("render.FogRendererOptMixin")) {
            return recordAndReturn("M42", AtmMemOptConfig.getEarlyBoolean("enableSkyFogSamplerCache", true));
        }

        // Module 10: DataComponentPatch interning & CoW map sharing
        if (relative.startsWith("patch.")) {
            return recordAndReturn("M10", AtmMemOptConfig.getEarlyBoolean("enableDataComponentPatchOpt", true));
        }

        // Module 11: PalettedContainer ThreadingDetector optimization
        if (relative.startsWith("chunk.")) {
            // Default OFF: vanilla ThreadingDetector is the safer concurrency guard.
            return recordAndReturn("M11", AtmMemOptConfig.getEarlyBoolean("enablePalettedContainerOpt", false));
        }

        // Module 12: ResourceLocation interning
        if (relative.startsWith("resloc.")) {
            return recordAndReturn("M12", AtmMemOptConfig.getEarlyBoolean("enableResourceLocationOpt", true));
        }

        // Module 13: Biome Climate.Parameter interning
        if (relative.startsWith("climate.")) {
            return recordAndReturn("M13", AtmMemOptConfig.getEarlyBoolean("enableClimateParameterOpt", true));
        }

        // Module 14: Static SpriteContents mipmap NativeImage release
        if (relative.startsWith("texture.")) {
            return recordAndReturn("M14", AtmMemOptConfig.getEarlyBoolean("enableSpriteMipmapRelease", true));
        }

        // Module 27: ModelPart.Vertex Vector3f deduplication (must precede general model.* branch)
        if (relative.equals("model.ModelPartVertexMixin")) {
            return recordAndReturn("M27", AtmMemOptConfig.getEarlyBoolean("enableModelVertexDedup", false));
        }

        // Module 15: BakedQuad vertex int[] deduplication
        if (relative.startsWith("model.")) {
            return recordAndReturn("M15", AtmMemOptConfig.getEarlyBoolean("enableBakedQuadVertexDedup", true));
        }

        // Module 48 (World Load / Reload, default ON): TagLoader.load file preparse.
        // Gating here means the flag-off path has no injected tag-load code at all and starts
        // no worker threads. TagLoader is a vanilla class present on both physical sides.
        // Must precede the generic tags.* branch below (which gates Module 16).
        if (relative.equals("tags.TagLoaderLoadPreparseMixin")) {
            return recordAndReturn("M48",
                    AtmMemOptConfig.getEarlyBoolean("enableTagLoaderLoadPreparse", true));
        }

        // Module 16: TagEntry interning
        if (relative.startsWith("tags.")) {
            return recordAndReturn("M16", AtmMemOptConfig.getEarlyBoolean("enableTagEntryOpt", true));
        }

        // Module 20: Distant mob AI throttling
        if (relative.equals("tick.MobAiThrottleMixin")) {
            return recordAndReturn("M20", AtmMemOptConfig.getEarlyBoolean("enableMobAiThrottling", true));
        }

        // Module 21: ItemEntity / ExperienceOrb merge radius optimization
        if (relative.equals("tick.ItemEntityMergeMixin") || relative.equals("tick.ExperienceOrbMergeMixin")) {
            return recordAndReturn("M21", AtmMemOptConfig.getEarlyBoolean("enableEntityMergeOpt", true));
        }

        // Module 41 (Server TPS): Distant LivingEntity#pushEntities throttling
        if (relative.equals("tick.EntityPushThrottleMixin")) {
            return recordAndReturn("M41", AtmMemOptConfig.getEarlyBoolean("enableEntityPushThrottling", true));
        }

        // Module 45 ([CPU]): Exact 16-entry ThreadLocal BiomeManager#getBiome cache.
        // EARLY-READ FLAG: file value is read here before the spec exists; the spec value
        // is not used for this mixin toggle until the next restart.
        if (relative.equals("tick.BiomeManagerCacheMixin")) {
            return recordAndReturn("M45", AtmMemOptConfig.getEarlyBoolean("enableBiomeLookupCache", true));
        }

        // Module 40c (RAM): PlainTextContents.LiteralContents interning (must precede text.* M22 branch)
        if (relative.equals("text.PlainTextContentsInternMixin")) {
            return recordAndReturn("M40c", AtmMemOptConfig.getEarlyBoolean("enableLiteralContentsInternOpt", true));
        }

        // Module 22: plain Style interning (Style#create factory path only, never setStyle)
        if (relative.startsWith("text.")) {
            return recordAndReturn("M22", AtmMemOptConfig.getEarlyBoolean("enablePlainStyleInterning", true));
        }

        // Module 40a/b (RAM): NBT CompoundTag key & StringTag interning
        if (relative.startsWith("nbt.")) {
            return recordAndReturn("M40", AtmMemOptConfig.getEarlyBoolean("enableNbtInternOpt", true));
        }

        // Module 24: font glyph NativeImage diagnostics (default OFF; no release hook)
        if (relative.startsWith("font.")) {
            return recordAndReturn("M24", AtmMemOptConfig.getEarlyBoolean("enableFontNativeImageRelease", false));
        }

        // Module 26: ModelBakery staging audit (audit only, default OFF)
        if (relative.startsWith("bakery.")) {
            return recordAndReturn("M26", AtmMemOptConfig.getEarlyBoolean("enableModelBakeryCleanup", false));
        }

        // Module 8a (Client, JEI): FuelRecipeMaker duplicate-scan memoization
        if (relative.equals("jei.JeiFuelRecipeCacheMixin")) {
            return recordAndReturn("M8a", isModPresent("jei")
                    && AtmMemOptConfig.getEarlyBoolean("enableJeiParallelFilter", true));
        }

        // Module 29 (World Load, KubeJS): RecipesKubeEvent#infoSkip log suppression
        if (relative.equals("startup.KubeJsRecipeLogMixin")) {
            return recordAndReturn("M29", isModPresent("kubejs")
                    && AtmMemOptConfig.getEarlyBoolean("enableKubeJsSkipLogOpt", true));
        }

        // Module 36 (Startup / Disk I/O, KubeJS): KubeFileResourcePack#scanForInvalidFiles skip
        if (relative.equals("startup.KubeJsAssetValidationMixin")) {
            return recordAndReturn("M36", isModPresent("kubejs")
                    && AtmMemOptConfig.getEarlyBoolean("enableKubeJsSkipAssetValidation", true));
        }

        // Module 37 + 43 (World Load / Reload): Parallel SimpleJsonResourceReloadListener.scanDirectory
        // and Aether RecipeReloadListener unused full-recipe prepare() skip.
        if (relative.equals("startup.SimpleJsonReloadMixin")) {
            boolean parallelJson = AtmMemOptConfig.getEarlyBoolean("enableParallelJsonReload", true);
            boolean aetherSkip = isModPresent("aether")
                    && AtmMemOptConfig.getEarlyBoolean("enableAetherRecipeReloadSkip", true);
            boolean applied37 = recordAndReturn("M37", parallelJson);
            boolean applied43 = recordAndReturn("M43", aetherSkip);
            return applied37 || applied43;
        }

        // Module 44 (Client Startup CPU + RAM, Oracle Index): Lazy ONNX/embedding thread start
        if (relative.equals("startup.OracleSemanticSearchMixin")) {
            return recordAndReturn("M44", isModPresent("oracle_index")
                    && AtmMemOptConfig.getEarlyBoolean("enableOracleIndexLazyEmbeddings", true));
        }

        // Module 30 (Server TPS): HopperBlockEntity solid-block entity scan skip
        if (relative.equals("tick.HopperOptMixin")) {
            return recordAndReturn("M30", AtmMemOptConfig.getEarlyBoolean("enableHopperOpt", true));
        }

        // Shared invoker for ContextAwareReloadListener (used by M32, M35, M46, M47).
        // Must precede the generic recipe.* branch below so disabling M32+M35 does not
        // break M46 or M47 with ClassCastException.
        if (relative.equals("recipe.ContextAwareReloadListenerInvoker")) {
            boolean applied32 = AtmMemOptConfig.getEarlyBoolean("enableParallelRecipeDecode", true);
            boolean applied35 = AtmMemOptConfig.getEarlyBoolean("enableRecipeMemoization", true);
            boolean applied46 = AtmMemOptConfig.getEarlyBoolean("enableDataMapPreparse", true);
            boolean applied47 = AtmMemOptConfig.getEarlyBoolean("enableAdvancementPredecode", true);
            return applied32 || applied35 || applied46 || applied47;
        }

        // Modules 32 + 35 (World Load): RecipeManager.apply() is shared by both. The mixin is
        // applied if either toggle is on; its single injector dispatches to the enabled body.
        // RecipeManager is a vanilla class present on both physical sides; no mod gate.
        if (relative.startsWith("recipe.")) {
            boolean parallel = AtmMemOptConfig.getEarlyBoolean("enableParallelRecipeDecode", true);
            boolean memo = AtmMemOptConfig.getEarlyBoolean("enableRecipeMemoization", true);
            boolean applied32 = recordAndReturn("M32", parallel);
            boolean applied35 = recordAndReturn("M35", memo);
            return applied32 || applied35;
        }

        // Module 46 (World Load / Reload, default ON): DataMapLoader prepare-only pre-parse.
        // Gating here means the flag-off path has no injected DataMap code at all and starts
        // no worker threads. DataMapLoader is a NeoForge class on both physical sides.
        if (relative.startsWith("datamap.")) {
            return recordAndReturn("M46",
                    AtmMemOptConfig.getEarlyBoolean("enableDataMapPreparse", true));
        }

        // Module 47 (World Load / Reload, default ON): ServerAdvancementManager.apply
        // condition-free pre-decode. Gating here means the flag-off path has no injected
        // advancement code at all and starts no worker threads. ServerAdvancementManager is a
        // vanilla class present on both physical sides; no mod gate.
        if (relative.equals("startup.AdvancementPredecodeMixin")) {
            return recordAndReturn("M47",
                    AtmMemOptConfig.getEarlyBoolean("enableAdvancementPredecode", true));
        }

        // Modules 28/33/34 (Client, JEI): shared registration-window lifecycle mixins.
        // Both JeiRegistrationWindowMixin and JeiStartObserverWindowMixin close M33's UID
        // cache, M34's shared thread pool and run M28's dead-reference trim, so they must
        // apply whenever JEI is present and EITHER M28, M33 or M34 is enabled.
        if (relative.equals("jei.JeiRegistrationWindowMixin")
                || relative.equals("jei.JeiStartObserverWindowMixin")) {
            boolean jeiPresent = isModPresent("jei");
            boolean applied28 = recordAndReturn("M28", jeiPresent
                    && AtmMemOptConfig.getEarlyBoolean("enableJeiTypedItemStackDedup", true));
            boolean applied33 = recordAndReturn("M33", jeiPresent
                    && AtmMemOptConfig.getEarlyBoolean("enableJeiUidMemoization", true));
            boolean applied34 = recordAndReturn("M34", jeiPresent
                    && AtmMemOptConfig.getEarlyBoolean("enableJeiParallelAddRecipes", true));
            return applied28 || applied33 || applied34;
        }

        // Module 33 (Client, JEI): UID memoization during JEI registration.
        // Must precede the generic jei.* branch below (which gates Module 28).
        if (relative.equals("jei.JeiItemStackUidCacheMixin")) {
            return recordAndReturn("M33", isModPresent("jei")
                    && AtmMemOptConfig.getEarlyBoolean("enableJeiUidMemoization", true));
        }

        // Module 34 (Client, JEI): parallel per-recipe pre-computation in addRecipes.
        // Must precede the generic jei.* branch below (which gates Module 28).
        if (relative.equals("jei.JeiAddRecipesParallelMixin")
                || relative.equals("jei.JeiRecipeMapUidOverrideMixin")) {
            return recordAndReturn("M34", isModPresent("jei")
                    && AtmMemOptConfig.getEarlyBoolean("enableJeiParallelAddRecipes", true));
        }

        // Module 28 (Client, JEI): NormalizedTypedItem / NormalizedTypedItemStack deduplication
        if (relative.startsWith("jei.")) {
            return recordAndReturn("M28", isModPresent("jei")
                    && AtmMemOptConfig.getEarlyBoolean("enableJeiTypedItemStackDedup", true));
        }

        // Fail closed: a mixin added later but not wired into a branch above must not be
        // silently applied without a config gate / mod-presence check.
        LOGGER.warn("[AtmMemOpt] Mixin '{}' has no matching config gate; skipping it.", mixinClassName);
        return false;
    }

    private static boolean isModPresent(String modId) {
        LoadingModList list = LoadingModList.get();
        return list != null && list.getModFileById(modId) != null;
    }

    @Override
    public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {
    }

    @Override
    public List<String> getMixins() {
        return null;
    }

    @Override
    public void preApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
    }

    @Override
    public void postApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
        // E3: SpellContainerMixin injects into compiler-generated lambda names. With
        // require = 0 a renamed lambda no longer crashes startup, so warn explicitly that
        // interning on that decode path is degraded (skipped).
        if ("com.atmmemopt.mixin.irons.SpellContainerMixin".equals(mixinClassName)) {
            boolean codecLambda = false;
            boolean streamLambda = false;
            for (var method : targetClass.methods) {
                if ("lambda$static$4".equals(method.name)) {
                    codecLambda = true;
                } else if ("lambda$static$7".equals(method.name)) {
                    streamLambda = true;
                }
            }
            if (!codecLambda || !streamLambda) {
                LOGGER.warn("[AtmMemOpt] Iron's SpellContainer codec lambda names changed "
                        + "(codec={}, stream={}); container interning is degraded (skipped) for those decode paths.",
                        codecLambda, streamLambda);
            }
        }

        // M-06 (scoped): the highest-risk require=0 injectors. Verification is based on
        // whether the target method/injection point resolved, not on config values.
        if ("com.atmmemopt.mixin.recipe.RecipeManagerMixin".equals(mixinClassName)) {
            boolean applyResolved = hasMethod(targetClass, "apply",
                    "(Ljava/util/Map;Lnet/minecraft/server/packs/resources/ResourceManager;"
                            + "Lnet/minecraft/util/profiling/ProfilerFiller;)V");
            if (!applyResolved) {
                markDegraded("M32", "RecipeManager.apply(Map,ResourceManager,ProfilerFiller) not found");
                markDegraded("M35", "RecipeManager.apply(Map,ResourceManager,ProfilerFiller) not found");
            }
        } else if ("com.atmmemopt.mixin.jei.JeiRegistrationWindowMixin".equals(mixinClassName)) {
            boolean startResolved = hasMethod(targetClass, "start", "()V");
            boolean stopResolved = hasMethod(targetClass, "stop", "()V");
            if (!startResolved || !stopResolved) {
                String reason = "JeiStarter window methods missing (start=" + startResolved + ", stop=" + stopResolved + ")";
                markDegraded("M28", reason);
                markDegraded("M33", reason);
                markDegraded("M34", reason);
            }
        } else if ("com.atmmemopt.mixin.tick.BiomeManagerCacheMixin".equals(mixinClassName)) {
            // Both HEAD and RETURN injectors target this method; if it is gone, neither
            // half of the cache pair resolves and the module must not claim to be active.
            boolean getBiomeResolved = hasMethod(targetClass, "getBiome",
                    "(Lnet/minecraft/core/BlockPos;)Lnet/minecraft/core/Holder;");
            if (!getBiomeResolved) {
                markDegraded("M45", "BiomeManager.getBiome(BlockPos) not found");
            }
        } else if ("com.atmmemopt.mixin.datamap.DataMapLoaderMixin".equals(mixinClassName)) {
            // The HEAD pre-parse and the readData replay are both require=0. If either target
            // disappears on a NeoForge update the module must report DEGRADED rather than
            // silently doing wasted work or no work.
            boolean loadResolved = hasMethod(targetClass, "load",
                    "(Lnet/minecraft/server/packs/resources/ResourceManager;"
                            + "Lnet/minecraft/util/profiling/ProfilerFiller;)Ljava/util/Map;");
            boolean readDataResolved = hasMethod(targetClass, "readData",
                    "(Lnet/minecraft/resources/RegistryOps;"
                            + "Lnet/neoforged/neoforge/registries/datamaps/DataMapType;"
                            + "Lnet/minecraft/resources/ResourceKey;"
                            + "Ljava/util/List;)Ljava/util/List;");
            if (!loadResolved || !readDataResolved) {
                markDegraded("M46", "DataMapLoader targets missing (load=" + loadResolved
                        + ", readData=" + readDataResolved + ")");
            }
        } else if ("com.atmmemopt.mixin.startup.AdvancementPredecodeMixin".equals(mixinClassName)) {
            // The HEAD/RETURN hooks target apply, and the replay hook targets the
            // version-pinned synthetic lambda. If either disappears on a Minecraft/NeoForge
            // update, report DEGRADED instead of claiming the module is active.
            boolean applyResolved = hasMethod(targetClass, "apply",
                    "(Ljava/util/Map;Lnet/minecraft/server/packs/resources/ResourceManager;"
                            + "Lnet/minecraft/util/profiling/ProfilerFiller;)V");
            boolean lambdaResolved = hasMethod(targetClass, "lambda$apply$0", null);
            if (!applyResolved || !lambdaResolved) {
                markDegraded("M47", "ServerAdvancementManager targets missing (apply="
                        + applyResolved + ", lambda$apply$0=" + lambdaResolved + ")");
            }
        } else if ("com.atmmemopt.mixin.tags.TagLoaderLoadPreparseMixin".equals(mixinClassName)) {
            // The HEAD/RETURN hooks and all four call-site wrappers live inside load; if the
            // method disappears on a Minecraft update, report DEGRADED rather than claiming
            // the module is active. build/loadAndBuild are intentionally not targeted.
            boolean loadResolved = hasMethod(targetClass, "load",
                    "(Lnet/minecraft/server/packs/resources/ResourceManager;)Ljava/util/Map;");
            if (!loadResolved) {
                markDegraded("M48", "TagLoader.load(ResourceManager) not found");
            }
        }
    }
}
