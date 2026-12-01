package com.atmmemopt.config;

import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.common.ModConfigSpec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Common configuration for AtmMemOpt.
 * Provides both standard NeoForge ModConfigSpec values and early boot-time reads
 * for IMixinConfigPlugin before NeoForge loads ModConfig instances.
 */
public final class AtmMemOptConfig {
    private static final Logger LOGGER = LoggerFactory.getLogger("AtmMemOptConfig");

    public static final ModConfigSpec SPEC;

    public static final ModConfigSpec.BooleanValue ENABLE_RAM_OPTIMIZATIONS;
    public static final ModConfigSpec.BooleanValue ENABLE_GPU_OPTIMIZATIONS;
    public static final ModConfigSpec.BooleanValue ENABLE_CPU_OPTIMIZATIONS;
    public static final ModConfigSpec.BooleanValue ENABLE_LOAD_OPTIMIZATIONS;
    public static final ModConfigSpec.BooleanValue ENABLE_IO_OPTIMIZATIONS;
    public static final ModConfigSpec.BooleanValue ENABLE_DIAGNOSTICS;
    public static final ModConfigSpec.IntValue AUTO_PURGE_HEAP_THRESHOLD_PERCENT;

    public static final ModConfigSpec.BooleanValue ENABLE_OWO_DERIVED_MAP_OPT;
    public static final ModConfigSpec.BooleanValue ENABLE_PATCHED_COMPONENT_MAP_OPT;
    public static final ModConfigSpec.BooleanValue ENABLE_IRONS_SPELL_CONTAINER_OPT;
    public static final ModConfigSpec.IntValue SPELL_CONTAINER_STRONG_CACHE_MAX_ENTRIES;
    public static final ModConfigSpec.IntValue SPELL_CONTAINER_CACHE_MAX_ENTRIES;
    public static final ModConfigSpec.IntValue SPELL_CONTAINER_EMPTY_SLOT_MAX_LENGTH;
    public static final ModConfigSpec.BooleanValue ENABLE_IRIS_SHADER_CACHE_PURGE;
    public static final ModConfigSpec.IntValue IRIS_AUTO_PURGE_DELAY_SECONDS;
    public static final ModConfigSpec.BooleanValue ENABLE_NATIVE_IMAGE_DIAGNOSTICS;
    public static final ModConfigSpec.IntValue NATIVE_IMAGE_DIAG_MAX_SITES;
    public static final ModConfigSpec.BooleanValue NATIVE_IMAGE_DIAG_SHALLOW;
    public static final ModConfigSpec.BooleanValue ENABLE_ITEM_ENCHANTMENTS_OPT;
    public static final ModConfigSpec.IntValue ITEM_ENCHANTMENTS_MAX_CACHE_ENTRIES;
    public static final ModConfigSpec.BooleanValue ENABLE_VOXEL_SHAPE_OPT;
    public static final ModConfigSpec.IntValue VOXEL_SHAPE_MAX_CACHE_ENTRIES;
    public static final ModConfigSpec.IntValue VOXEL_SHAPE_COORD_LIST_MAX_LENGTH;
    public static final ModConfigSpec.IntValue VOXEL_SHAPE_DOUBLE_LIST_MAX_ENTRIES;
    public static final ModConfigSpec.IntValue DISCRETE_SHAPE_MAX_CACHE_ENTRIES;
    public static final ModConfigSpec.BooleanValue CUBE_SHAPE_INTERN_ENABLED;
    public static final ModConfigSpec.BooleanValue ENABLE_JEI_PARALLEL_FILTER;
    public static final ModConfigSpec.BooleanValue JEI_LAZY_TOOLTIP_INDEX;
    public static final ModConfigSpec.BooleanValue JEI_SKIP_TOOLTIP_INDEX;
    public static final ModConfigSpec.IntValue JEI_DEFERRED_SNAPSHOT_TTL_SECONDS;
    public static final ModConfigSpec.BooleanValue ENABLE_JEISTUFF_SKIP_LOOT_SCAN;
    public static final ModConfigSpec.BooleanValue ENABLE_RELOAD_PROFILER;
    public static final ModConfigSpec.BooleanValue ENABLE_BER_DISTANCE_CULLING;
    public static final ModConfigSpec.IntValue BER_CULLING_DISTANCE;
    public static final ModConfigSpec.IntValue BER_SHADOW_CULLING_DISTANCE;
    public static final ModConfigSpec.ConfigValue<List<? extends String>> BER_CULLING_WHITELIST;
    public static final ModConfigSpec.BooleanValue ENABLE_UNFOCUSED_FPS_LIMIT;
    public static final ModConfigSpec.IntValue UNFOCUSED_FPS_LIMIT;
    public static final ModConfigSpec.BooleanValue ENABLE_PARTICLE_DISTANCE_CULLING;
    public static final ModConfigSpec.IntValue PARTICLE_CULLING_DISTANCE;
    public static final ModConfigSpec.BooleanValue UNFOCUSED_SKIP_PARTICLES;
    public static final ModConfigSpec.BooleanValue ENABLE_ENTITY_DISTANCE_CULLING;
    public static final ModConfigSpec.BooleanValue ENABLE_NAMEPLATE_CULLING;
    public static final ModConfigSpec.IntValue ENTITY_CULLING_DISTANCE;
    public static final ModConfigSpec.IntValue ITEM_ENTITY_CULLING_DISTANCE;
    public static final ModConfigSpec.IntValue XP_ORB_CULLING_DISTANCE;
    public static final ModConfigSpec.IntValue ENTITY_SHADOW_PASS_CULLING_DISTANCE;
    public static final ModConfigSpec.IntValue ENTITY_BLOB_SHADOW_DISTANCE;
    public static final ModConfigSpec.ConfigValue<List<? extends String>> ENTITY_CULLING_WHITELIST;
    public static final ModConfigSpec.BooleanValue ENABLE_DATA_COMPONENT_PATCH_OPT;
    public static final ModConfigSpec.IntValue DATA_COMPONENT_PATCH_MAX_CACHE_ENTRIES;
    public static final ModConfigSpec.IntValue DATA_COMPONENT_PATCH_MAX_KEY_PAYLOAD_BYTES;
    public static final ModConfigSpec.BooleanValue ENABLE_PALETTED_CONTAINER_OPT;
    public static final ModConfigSpec.BooleanValue ENABLE_RESOURCE_LOCATION_OPT;
    public static final ModConfigSpec.IntValue RESOURCE_LOCATION_MAX_CACHE_ENTRIES;
    public static final ModConfigSpec.IntValue RESOURCE_LOCATION_NAMESPACE_MAX_ENTRIES;
    public static final ModConfigSpec.BooleanValue RESOURCE_LOCATION_CONSERVATIVE_CACHE;
    public static final ModConfigSpec.BooleanValue ENABLE_CLIMATE_PARAMETER_OPT;
    public static final ModConfigSpec.IntValue CLIMATE_PARAMETER_MAX_CACHE_ENTRIES;
    public static final ModConfigSpec.IntValue CLIMATE_PARAMETER_ARRAY_MAX_CACHE_ENTRIES;
    public static final ModConfigSpec.BooleanValue ENABLE_SPRITE_MIPMAP_RELEASE;
    public static final ModConfigSpec.BooleanValue ENABLE_BAKED_QUAD_VERTEX_DEDUP;
    public static final ModConfigSpec.IntValue BAKED_QUAD_MAX_CACHE_ENTRIES;
    public static final ModConfigSpec.IntValue BAKED_QUAD_MAX_QUAD_ENTRIES;
    public static final ModConfigSpec.BooleanValue ENABLE_TAG_ENTRY_OPT;
    public static final ModConfigSpec.IntValue TAG_ENTRY_MAX_CACHE_ENTRIES;
    public static final ModConfigSpec.BooleanValue ENABLE_MOB_AI_THROTTLING;
    public static final ModConfigSpec.IntValue MOB_AI_THROTTLE_DISTANCE;
    public static final ModConfigSpec.IntValue MOB_AI_THROTTLE_FAR_DISTANCE;
    public static final ModConfigSpec.ConfigValue<List<? extends String>> MOB_AI_THROTTLE_WHITELIST;
    public static final ModConfigSpec.BooleanValue ENABLE_ENTITY_MERGE_OPT;
    public static final ModConfigSpec.DoubleValue ITEM_MERGE_RADIUS;
    public static final ModConfigSpec.DoubleValue XP_MERGE_RADIUS;
    public static final ModConfigSpec.BooleanValue ENABLE_PLAIN_STYLE_INTERNING;
    public static final ModConfigSpec.IntValue PLAIN_STYLE_MAX_CACHE_ENTRIES;
    public static final ModConfigSpec.BooleanValue ENABLE_FONT_NATIVE_IMAGE_RELEASE;
    public static final ModConfigSpec.BooleanValue ENABLE_RELOAD_ARTIFACT_AUDIT;
    public static final ModConfigSpec.BooleanValue ENABLE_MODEL_BAKERY_CLEANUP;
    public static final ModConfigSpec.BooleanValue ENABLE_MODEL_VERTEX_DEDUP;
    public static final ModConfigSpec.IntValue MODEL_VERTEX_MAX_CACHE_ENTRIES;
    public static final ModConfigSpec.BooleanValue ENABLE_JEI_TYPED_ITEM_STACK_DEDUP;
    public static final ModConfigSpec.IntValue JEI_TYPED_ITEM_STACK_MAX_CACHE_ENTRIES;
    public static final ModConfigSpec.BooleanValue ENABLE_KUBEJS_SKIP_LOG_OPT;
    public static final ModConfigSpec.BooleanValue ENABLE_HOPPER_OPT;
    public static final ModConfigSpec.BooleanValue ENABLE_STARTUP_SAMPLER;
    public static final ModConfigSpec.BooleanValue ENABLE_PARALLEL_RECIPE_DECODE;
    public static final ModConfigSpec.IntValue PARALLEL_RECIPE_DECODE_MIN_RECIPES;
    public static final ModConfigSpec.ConfigValue<String> PARALLEL_RECIPE_DECODE_BLOCKLIST;
    public static final ModConfigSpec.BooleanValue ENABLE_JEI_UID_MEMOIZATION;
    public static final ModConfigSpec.IntValue JEI_UID_CACHE_MAX_ENTRIES;
    public static final ModConfigSpec.BooleanValue JEI_DISTINCT_TRACKING_DIAGNOSTICS;
    public static final ModConfigSpec.BooleanValue ENABLE_JEI_PARALLEL_ADD_RECIPES;
    public static final ModConfigSpec.ConfigValue<String> JEI_PARALLEL_CATEGORY_ALLOWLIST;
    public static final ModConfigSpec.BooleanValue ENABLE_RECIPE_MEMOIZATION;
    public static final ModConfigSpec.IntValue RECIPE_MEMO_MAX_ENTRIES;
    public static final ModConfigSpec.BooleanValue ENABLE_KUBEJS_SKIP_ASSET_VALIDATION;
    public static final ModConfigSpec.BooleanValue ENABLE_PARALLEL_JSON_RELOAD;
    public static final ModConfigSpec.IntValue PARALLEL_JSON_RELOAD_MIN_FILES;
    public static final ModConfigSpec.BooleanValue ENABLE_DATA_MAP_PREPARSE;
    public static final ModConfigSpec.BooleanValue ENABLE_ADVANCEMENT_PREDECODE;
    public static final ModConfigSpec.BooleanValue ENABLE_TAG_LOADER_LOAD_PREPARSE;
    public static final ModConfigSpec.BooleanValue ENABLE_TAG_LOADER_LOAD_PREPARSE_DIAGNOSTICS;
    public static final ModConfigSpec.BooleanValue ENABLE_REGION_COMPRESSION_OPT;
    public static final ModConfigSpec.ConfigValue<String> REGION_COMPRESSION_MODE;
    public static final ModConfigSpec.BooleanValue ENABLE_STARTUP_LOG_SPAM_FILTER;
    public static final ModConfigSpec.BooleanValue ENABLE_LIGHT_TEXTURE_CACHE;
    public static final ModConfigSpec.BooleanValue ENABLE_SHADOW_PASS_PARTICLE_SKIP;
    public static final ModConfigSpec.BooleanValue ENABLE_IRIS_BLOB_SHADOW_SKIP;
    public static final ModConfigSpec.BooleanValue ENABLE_NBT_INTERN_OPT;
    public static final ModConfigSpec.IntValue NBT_KEY_MAX_CACHE_ENTRIES;
    public static final ModConfigSpec.IntValue STRING_TAG_MAX_CACHE_ENTRIES;
    public static final ModConfigSpec.BooleanValue ENABLE_LITERAL_CONTENTS_INTERN_OPT;
    public static final ModConfigSpec.IntValue LITERAL_CONTENTS_MAX_CACHE_ENTRIES;
    public static final ModConfigSpec.BooleanValue ENABLE_ENTITY_PUSH_THROTTLING;
    public static final ModConfigSpec.IntValue ENTITY_PUSH_THROTTLE_DISTANCE;
    public static final ModConfigSpec.BooleanValue ENABLE_SKY_FOG_SAMPLER_CACHE;
    public static final ModConfigSpec.BooleanValue ENABLE_AETHER_RECIPE_RELOAD_SKIP;
    public static final ModConfigSpec.BooleanValue ENABLE_ORACLE_INDEX_LAZY_EMBEDDINGS;
    public static final ModConfigSpec.BooleanValue ENABLE_BIOME_LOOKUP_CACHE;
    public static final ModConfigSpec.BooleanValue ENABLE_POST_LOAD_CACHE_TRIM;

    private static volatile Map<String, String> earlyValues;

    static {
        ModConfigSpec.Builder builder = new ModConfigSpec.Builder();

        builder.comment("Master switches by effect category (RAM / GPU / CPU / LOAD / IO / DIAG). Disabling a category disables all features in that group. Changes require a game restart.")
               .push("categories");

        ENABLE_RAM_OPTIMIZATIONS = builder
                .comment("[RAM] Master switch for all memory/heap deduplication and texture/shader cache release optimizations.")
                .define("enableRamOptimizations", true);

        ENABLE_GPU_OPTIMIZATIONS = builder
                .comment("[GPU] Master switch for all rendering culling, Iris shader, lightmap, and sky/fog optimizations.")
                .define("enableGpuOptimizations", true);

        ENABLE_CPU_OPTIMIZATIONS = builder
                .comment("[CPU] Master switch for all server TPS & entity/hopper tick optimizations.")
                .define("enableCpuOptimizations", true);

        ENABLE_LOAD_OPTIMIZATIONS = builder
                .comment("[LOAD] Master switch for all startup, reload, recipe, JEI, KubeJS, Aether, and Oracle Index acceleration.")
                .define("enableLoadOptimizations", true);

        ENABLE_IO_OPTIMIZATIONS = builder
                .comment("[IO] Master switch for all storage (LZ4 chunk compression) and disk log-spam suppression optimizations.")
                .define("enableIoOptimizations", true);

        ENABLE_DIAGNOSTICS = builder
                .comment("[DIAG] Master switch for diagnostic/profiling tools (individual heavy diagnostics remain OFF by default).")
                .define("enableDiagnostics", true);

        AUTO_PURGE_HEAP_THRESHOLD_PERCENT = builder
                .comment("[RAM] Event-driven JVM low-memory guard: automatically purges AtmMemOpt's bounded caches when Heap/Old-Gen usage exceeds this percentage (60s cooldown, 0 disables). Zero polling overhead.")
                .defineInRange("autoPurgeHeapThresholdPercent", 88, 0, 98);

        builder.pop();

        builder.comment("Fine-grained per-feature toggles (all governed by [categories] master switches above). Changes to Mixin toggles require a game restart.")
               .push("modules");

        ENABLE_OWO_DERIVED_MAP_OPT = builder
                .comment("Module 1: Lazily allocate/skip owo-lib DerivedComponentMap and its delegate PatchedDataComponentMap when not needed. Requires restart (mixin toggle read at startup).")
                .define("enableOwoDerivedMapOpt", true);

        ENABLE_PATCHED_COMPONENT_MAP_OPT = builder
                .comment("Module 2: Optimize PatchedDataComponentMap empty/duplicate patch handling safely without breaking CoW. Requires restart (mixin toggle read at startup).")
                .define("enablePatchedComponentMapOpt", true);

        ENABLE_IRONS_SPELL_CONTAINER_OPT = builder
                .comment("Module 3: Share immutable empty/duplicate SpellContainer, SpellSlot, and SpellData instances in Iron's Spellbooks. Requires restart (mixin toggle read at startup).")
                .define("enableIronsSpellContainerOpt", true);

        SPELL_CONTAINER_STRONG_CACHE_MAX_ENTRIES = builder
                .comment("Module 3: Maximum entries in each strong SpellData / SpellSlot / empty-container cache (formerly a hard-coded 8192). Applied on config reload.")
                .defineInRange("spellContainerStrongCacheMaxEntries", 8192, 0, 262144);

        SPELL_CONTAINER_CACHE_MAX_ENTRIES = builder
                .comment("Module 3: Maximum entries in the weak SpellContainer instance cache (formerly a hard-coded 32768). Applied on config reload.")
                .defineInRange("spellContainerCacheMaxEntries", 32768, 0, 262144);

        SPELL_CONTAINER_EMPTY_SLOT_MAX_LENGTH = builder
                .comment("Module 3: Longest SpellSlot[] for which an empty array is cached (formerly a hard-coded 64). Longer arrays are always allocated uncached at full length.")
                .defineInRange("spellContainerEmptySlotMaxLength", 64, 1, 1024);

        ENABLE_IRIS_SHADER_CACHE_PURGE = builder
                .comment("Module 4: Purge Iris / glsl_transformer AST and token caches after shader pack load and expose purge command. Requires restart (mixin toggle read at startup).")
                .define("enableIrisShaderCachePurge", true);

        IRIS_AUTO_PURGE_DELAY_SECONDS = builder
                .comment("Delay in seconds after Iris shader pipeline preparation before automatically purging glsl_transformer caches (0 disables auto-purge, manual command still works).")
                .defineInRange("irisAutoPurgeDelaySeconds", 30, 0, 600);

        ENABLE_NATIVE_IMAGE_DIAGNOSTICS = builder
                .comment("Module 5: Track NativeImage allocation stack traces and close() calls for /atmmemopt diag nativeimage. Default OFF due to stack-capture overhead. EARLY-READ FLAG: the mixin plugin reads this value directly from atmmemopt-common.toml before the ModConfigSpec is loaded; changing it in-game/GUI has no effect until restart.")
                .define("enableNativeImageDiagnostics", false);

        NATIVE_IMAGE_DIAG_MAX_SITES = builder
                .comment("Module 5: Maximum number of distinct allocation sites kept in the NativeImage diagnostic map. Additional sites are dropped and counted (0 disables site tracking). Applied on config reload.")
                .defineInRange("nativeImageDiagMaxSites", 512, 0, 65536);

        NATIVE_IMAGE_DIAG_SHALLOW = builder
                .comment("Module 5: When true, skip the StackWalker walk and record all NativeImage allocations under a single '<shallow>' site. Applied on config reload.")
                .define("nativeImageDiagShallow", false);

        ENABLE_ITEM_ENCHANTMENTS_OPT = builder
                .comment("Module 6: Intern immutable ItemEnchantments instances and unify empty instances to ItemEnchantments.EMPTY. Requires restart (mixin toggle read at startup).")
                .define("enableItemEnchantmentsOpt", true);

        ITEM_ENCHANTMENTS_MAX_CACHE_ENTRIES = builder
                .comment("Module 6: Maximum entries in the ItemEnchantments weak intern cache (0 disables non-empty interning while keeping empty unification).")
                .defineInRange("itemEnchantmentsMaxCacheEntries", 32768, 0, 262144);

        ENABLE_VOXEL_SHAPE_OPT = builder
                .comment("Module 7: Deduplicate immutable ArrayVoxelShape DoubleArrayList coordinates and identical VoxelShape instances. Requires restart (mixin toggle read at startup).")
                .define("enableVoxelShapeOpt", true);

        VOXEL_SHAPE_MAX_CACHE_ENTRIES = builder
                .comment("Module 7: Maximum entries in VoxelShape intern cache to avoid CHM/key bloat from rare shapes (0 disables VoxelShape body caching while keeping DoubleArrayList deduplication). Raised from 32768 to 65536 in 8a7eea9.")
                .defineInRange("voxelShapeMaxCacheEntries", 131072, 0, 262144);

        VOXEL_SHAPE_COORD_LIST_MAX_LENGTH = builder
                .comment("Module 7: Coordinate DoubleList arrays longer than this are returned uncached (bounds the size of each cached double[] value).")
                .defineInRange("voxelShapeCoordListMaxLength", 4096, 2, 262144);

        VOXEL_SHAPE_DOUBLE_LIST_MAX_ENTRIES = builder
                .comment("Module 7: Maximum entries in the strong DoubleArrayList coordinate cache (formerly a hard-coded 16384; raised to 65536 for ATM10). This cache is also cleared on purge/reload.")
                .defineInRange("voxelShapeDoubleListMaxEntries", 65536, 0, 262144);

        DISCRETE_SHAPE_MAX_CACHE_ENTRIES = builder
                .comment("Module 7: Maximum entries in the BitSetDiscreteVoxelShape weak cache (raised from 16384 to 32768 for ATM10).")
                .defineInRange("discreteShapeMaxCacheEntries", 32768, 0, 262144);

        CUBE_SHAPE_INTERN_ENABLED = builder
                .comment("Module 7: Also intern immutable CubeVoxelShape instances by their six bounds in a bounded weak cache (majority vanilla box()/join path).")
                .define("cubeShapeInternEnabled", true);

        ENABLE_JEI_PARALLEL_FILTER = builder
                .comment("Module 8a: Parallelize JEI ElementSearch index building (keeps TOOLTIPS/COLORS/CREATIVE_TABS on main thread). Requires restart (mixin toggle read at startup).")
                .define("enableJeiParallelFilter", true);

        JEI_LAZY_TOOLTIP_INDEX = builder
                .comment("Module 8a: Defer building JEI's heavy TOOLTIPS index (15.9s) until the first '$' tooltip search is performed. Only effective when enableJeiParallelFilter=true (the JEI mixins are not applied otherwise); no restart needed for this sub-flag itself.")
                .define("jeiLazyTooltipIndex", true);

        JEI_SKIP_TOOLTIP_INDEX = builder
                .comment("Module 8a (optional): Permanently skip building JEI's $tooltip search index. Only effective when enableJeiParallelFilter=true (the JEI mixins are not applied otherwise); no restart needed for this sub-flag itself.")
                .define("jeiSkipTooltipIndex", false);

        JEI_DEFERRED_SNAPSHOT_TTL_SECONDS = builder
                .comment("Module 8a: If a deferred TOOLTIPS element snapshot has not been consumed by a '$' search within this many seconds, discard it lazily on the next JEI search/add call (0 disables the TTL). A later '$' search rebuilds the index from JEI's live element view. Requires enableJeiParallelFilter=true and enableJeiLazyTooltipIndex=true to have an effect.")
                .defineInRange("jeiDeferredSnapshotTtlSeconds", 0, 0, 3600);

        ENABLE_JEISTUFF_SKIP_LOOT_SCAN = builder
                .comment("Module 8b: Skip JEIStuff's synchronous loot table scan on world join. Requires restart (mixin toggle read at startup).")
                .define("enableJeiStuffSkipLootScan", true);

        ENABLE_RELOAD_PROFILER = builder
                .comment("Module 8c (default OFF): Diagnostic only - logs the Top 10 slowest resource/datapack reload listeners for startup/world-load profiling, not an optimization; it wraps every reload listener. Off by default like the other diagnostics (M5/M24/M25/M26/M31). Requires restart (mixin toggle read at startup).")
                .define("enableReloadProfiler", false);

        ENABLE_BER_DISTANCE_CULLING = builder
                .comment("Module 9a: Cull BlockEntityRenderer rendering beyond berCullingDistance blocks from camera. Requires restart (mixin toggle read at startup).")
                .define("enableBerDistanceCulling", true);

        BER_CULLING_DISTANCE = builder
                .comment("Module 9a: Maximum render distance (in blocks) for non-whitelisted BlockEntityRenderers.")
                .defineInRange("berCullingDistance", 48, 16, 256);

        BER_SHADOW_CULLING_DISTANCE = builder
                .comment("Module 9a (GPU/Iris): Tighter BER culling distance (in blocks) during Iris shader shadow passes (0 disables tighter shadow-pass culling).")
                .defineInRange("berShadowCullingDistance", 24, 0, 256);

        BER_CULLING_WHITELIST = builder
                .comment("Module 9a: Class name substrings excluded from BER distance culling (large multiblocks, contraptions, beacons, etc.).")
                .defineListAllowEmpty(
                        "berCullingWhitelist",
                        List.of(
                                "BeaconBlockEntity",
                                "EndGateway",
                                "StructureBlock",
                                "ConduitBlock",
                                "mekanism.generators",
                                "mekanism.common.tile.multiblock",
                                "zerocore",
                                "extremereactors",
                                "biggerreactors",
                                "immersiveengineering",
                                "com.simibubi.create",
                                "draconicevolution"
                        ),
                        o -> o instanceof String
                );

        ENABLE_UNFOCUSED_FPS_LIMIT = builder
                .comment("Module 9b: Cap framerate when Minecraft window is not focused to save GPU/CPU power. Requires restart (mixin toggle read at startup).")
                .define("enableUnfocusedFpsLimit", true);

        UNFOCUSED_FPS_LIMIT = builder
                .comment("Module 9b: Framerate limit when Minecraft window is unfocused.")
                .defineInRange("unfocusedFpsLimit", 15, 1, 60);

        ENABLE_PARTICLE_DISTANCE_CULLING = builder
                .comment("Module 9c: Skip creating particles beyond particleCullingDistance blocks (and optionally while unfocused).")
                .define("enableParticleDistanceCulling", true);

        PARTICLE_CULLING_DISTANCE = builder
                .comment("Module 9c: Maximum spawn distance (in blocks) for client particles.")
                .defineInRange("particleCullingDistance", 48, 16, 256);

        UNFOCUSED_SKIP_PARTICLES = builder
                .comment("Module 9c: Skip spawning new particles while the Minecraft window is unfocused.")
                .define("unfocusedSkipParticles", true);

        ENABLE_ENTITY_DISTANCE_CULLING = builder
                .comment("Module 9d: Distance-cull non-whitelisted entities in EntityRenderDispatcher#shouldRender.")
                .define("enableEntityDistanceCulling", true);

        ENABLE_NAMEPLATE_CULLING = builder
                .comment("Module 9d: Independently cull distant non-player nameplates (default 32 blocks, tightened when entityCullingDistance is smaller). EARLY-READ FLAG: the mixin plugin reads this value directly from atmmemopt-common.toml before the ModConfigSpec is loaded; changing it in-game/GUI has no effect until restart.")
                .define("enableNameplateCulling", true);

        ENTITY_CULLING_DISTANCE = builder
                .comment("Module 9d: Maximum render distance (in blocks) for general non-whitelisted entities.")
                .defineInRange("entityCullingDistance", 64, 16, 256);

        ITEM_ENTITY_CULLING_DISTANCE = builder
                .comment("Module 9d: Maximum render distance (in blocks) for dropped ItemEntity instances.")
                .defineInRange("itemEntityCullingDistance", 32, 8, 128);

        XP_ORB_CULLING_DISTANCE = builder
                .comment("Module 9d: Maximum render distance (in blocks) for ExperienceOrb instances.")
                .defineInRange("xpOrbCullingDistance", 24, 8, 128);

        ENTITY_SHADOW_PASS_CULLING_DISTANCE = builder
                .comment("Module 9d (GPU/Iris): Tighter entity culling distance (in blocks) during Iris shader shadow passes (0 disables tighter shadow-pass culling).")
                .defineInRange("entityShadowPassCullingDistance", 32, 0, 256);

        ENTITY_BLOB_SHADOW_DISTANCE = builder
                .comment("Module 9d (CPU/GPU): Skip vanilla entity blob shadow rendering (renderShadow) beyond this distance in blocks (ItemEntity/ExperienceOrb use half; 0 disables).")
                .defineInRange("entityBlobShadowDistance", 24, 0, 128);

        ENTITY_CULLING_WHITELIST = builder
                .comment("Module 9d: Class name substrings excluded from entity distance culling (bosses, contraptions, vehicles, etc.).")
                .defineListAllowEmpty(
                        "entityCullingWhitelist",
                        List.of(
                                "com.simibubi.create",
                                "Boss",
                                "Dragon",
                                "Wither",
                                "cataclysm",
                                "irons_spellbooks",
                                "twilightforest.entity.boss"
                        ),
                        o -> o instanceof String
                );

        ENABLE_DATA_COMPONENT_PATCH_OPT = builder
                .comment("Module 10: Intern immutable DataComponentPatch instances and share their backing Reference2ObjectMap copy-on-write in PatchedDataComponentMap.")
                .define("enableDataComponentPatchOpt", true);

        DATA_COMPONENT_PATCH_MAX_CACHE_ENTRIES = builder
                .comment("Module 10: Maximum entries in the DataComponentPatch weak intern cache (0 disables patch interning while keeping CoW map sharing).")
                .defineInRange("dataComponentPatchMaxCacheEntries", 65536, 0, 262144);

        DATA_COMPONENT_PATCH_MAX_KEY_PAYLOAD_BYTES = builder
                .comment("Module 10: Maximum shallow estimated bytes of component payload retained by a cache key. Patches with larger (NBT/collection/map/string/unknown-heavy) payloads are not cached; the key payload is counted in status.")
                .defineInRange("dataComponentPatchMaxKeyPayloadBytes", 4096, 0, 1048576);

        ENABLE_PALETTED_CONTAINER_OPT = builder
                .comment("Module 11 (default OFF): Replaces vanilla's per-PalettedContainer ThreadingDetector (Semaphore + ReentrantLock) concurrency detector with a shared no-op detector to save ~25-30MB and lock overhead. OFF because it is a safety trade-off whose benefit was never measured in ATM10 sessions (audit verdict REMOVE-or-DEFAULT-OFF); vanilla behaviour is the safer default. Requires restart (mixin toggle read at startup).")
                .define("enablePalettedContainerOpt", false);

        ENABLE_RESOURCE_LOCATION_OPT = builder
                .comment("Module 12: Intern ResourceLocation namespaces and deduplicate identical ResourceLocation instances within a bounded weak cache.")
                .define("enableResourceLocationOpt", true);

        RESOURCE_LOCATION_MAX_CACHE_ENTRIES = builder
                .comment("Module 12: Maximum entries in the ResourceLocation weak intern cache (0 disables instance caching while keeping namespace string interning).")
                .defineInRange("resourceLocationMaxCacheEntries", 262144, 0, 524288);

        RESOURCE_LOCATION_NAMESPACE_MAX_ENTRIES = builder
                .comment("Module 12: Maximum entries in the strong namespace String cache (formerly a hard-coded 4096). The cache is cleared on purge/reload.")
                .defineInRange("resourceLocationNamespaceMaxEntries", 4096, 0, 262144);

        RESOURCE_LOCATION_CONSERVATIVE_CACHE = builder
                .comment("Module 12: When true, the effective ResourceLocation instance cache cap is HALVED at config refresh time (e.g. 131072 -> 65536); namespace interning is unaffected. Lower memory, fewer deduplications.")
                .define("resourceLocationConservativeCache", false);

        ENABLE_CLIMATE_PARAMETER_OPT = builder
                .comment("Module 13: Intern immutable Biome Climate.Parameter instances.")
                .define("enableClimateParameterOpt", true);

        CLIMATE_PARAMETER_MAX_CACHE_ENTRIES = builder
                .comment("Module 13/18: Maximum entries in the Climate.Parameter weak cache (formerly a hard-coded 32768). Applied on config reload.")
                .defineInRange("climateParameterMaxCacheEntries", 32768, 0, 262144);

        CLIMATE_PARAMETER_ARRAY_MAX_CACHE_ENTRIES = builder
                .comment("Module 13/18: Maximum entries in the Climate.Parameter[] weak cache (formerly a hard-coded 32768). Applied on config reload.")
                .defineInRange("climateParameterArrayMaxCacheEntries", 32768, 0, 262144);

        ENABLE_SPRITE_MIPMAP_RELEASE = builder
                .comment("Module 14: Release mipmap NativeImage levels (1..N) of static SpriteContents after GPU atlas upload (keeps originalImage level 0 intact).")
                .define("enableSpriteMipmapRelease", true);

        ENABLE_BAKED_QUAD_VERTEX_DEDUP = builder
                .comment("Module 15: Deduplicate identical BakedQuad vertex int[] arrays within a bounded weak cache.")
                .define("enableBakedQuadVertexDedup", true);

        BAKED_QUAD_MAX_CACHE_ENTRIES = builder
                .comment("Module 15: Maximum entries in the BakedQuad vertex int[] weak intern cache. Kept separate from the quad-body cap.")
                .defineInRange("bakedQuadMaxCacheEntries", 131072, 0, 262144);

        BAKED_QUAD_MAX_QUAD_ENTRIES = builder
                .comment("Module 17: Maximum entries in the BakedQuad instance weak intern cache (independent of the vertex cache cap). Raised 65536 -> 131072 in Wave 16 to match bakedQuadMaxCacheEntries: the v0.1.2 benchmark measured vertex capRej=0 but quad capRej=18,684, so the old quad cap was rejecting legitimate live dedup candidates.")
                .defineInRange("bakedQuadMaxQuadEntries", 131072, 0, 262144);

        ENABLE_TAG_ENTRY_OPT = builder
                .comment("Module 16: Intern immutable TagEntry instances across datapack tags.")
                .define("enableTagEntryOpt", true);

        TAG_ENTRY_MAX_CACHE_ENTRIES = builder
                .comment("Module 16: Maximum entries in the TagEntry weak cache (formerly a hard-coded 65536). Applied on config reload.")
                .defineInRange("tagEntryMaxCacheEntries", 65536, 0, 262144);

        ENABLE_MOB_AI_THROTTLING = builder
                .comment("Module 20: Throttle Mob#serverAiStep() for distant non-critical mobs to reduce server/integrated TPS load.")
                .define("enableMobAiThrottling", true);

        MOB_AI_THROTTLE_DISTANCE = builder
                .comment("Module 20: Distance (in blocks) beyond which non-whitelisted mob AI runs every 2 ticks.")
                .defineInRange("mobAiThrottleDistance", 48, 16, 256);

        MOB_AI_THROTTLE_FAR_DISTANCE = builder
                .comment("Module 20: Distance (in blocks) beyond which non-whitelisted mob AI runs every 4 ticks.")
                .defineInRange("mobAiThrottleFarDistance", 64, 24, 256);

        MOB_AI_THROTTLE_WHITELIST = builder
                .comment("Module 20: Class name substrings excluded from distant mob AI throttling (bosses, villagers, companions, etc.).")
                .defineListAllowEmpty(
                        "mobAiThrottleWhitelist",
                        List.of(
                                "Boss",
                                "Dragon",
                                "Wither",
                                "cataclysm",
                                "irons_spellbooks",
                                "twilightforest.entity.boss",
                                "minecolonies"
                        ),
                        o -> o instanceof String
                );

        ENABLE_ENTITY_MERGE_OPT = builder
                .comment("Module 21: Expand ItemEntity and ExperienceOrb merge search radii to merge dense drops faster.")
                .define("enableEntityMergeOpt", true);

        ITEM_MERGE_RADIUS = builder
                .comment("Module 21: Horizontal merge search radius (in blocks) for dropped ItemEntity (vanilla default is 0.5).")
                .defineInRange("itemMergeRadius", 1.5D, 0.5D, 6.0D);

        XP_MERGE_RADIUS = builder
                .comment("Module 21: Merge search radius (in blocks) for ExperienceOrb (vanilla default is 0.5).")
                .defineInRange("xpMergeRadius", 1.5D, 0.5D, 6.0D);

        ENABLE_PLAIN_STYLE_INTERNING = builder
                .comment("Module 22: Intern plain Style instances (no click/hover event, font or insertion) from the Style#create factory path. Exact net.minecraft.network.chat.Style class only. Requires restart (mixin toggle read at startup).")
                .define("enablePlainStyleInterning", true);

        PLAIN_STYLE_MAX_CACHE_ENTRIES = builder
                .comment("Module 22: Maximum entries in the plain Style weak intern cache (0 disables non-empty interning while keeping the Style.EMPTY fast path). Applied on config reload.")
                .defineInRange("plainStyleMaxCacheEntries", 65536, 0, 262144);

        ENABLE_FONT_NATIVE_IMAGE_RELEASE = builder
                .comment("Module 24: DIAGNOSTICS ONLY in this stage. Vanilla BitmapProvider retains and reuses each glyph NativeImage after upload (Glyph#upload and isColored), so no post-upload close() is performed even when this is true; counters only. Requires restart (mixin toggle read at startup).")
                .define("enableFontNativeImageRelease", false);

        ENABLE_RELOAD_ARTIFACT_AUDIT = builder
                .comment("Module 25: DIAGNOSTICS ONLY. Record per-listener heap-used deltas (Runtime before/after each listener's apply task) in addition to M8c timings. Does not clear or modify recipe/reload state; requires enableReloadProfiler=true and a restart.")
                .define("enableReloadArtifactAudit", false);

        ENABLE_MODEL_BAKERY_CLEANUP = builder
                .comment("Module 26: AUDIT ONLY - cleanup is NOT implemented in this stage. Counts ModelBakery staging maps still reachable after a client model reload; never clears or modifies ModelBakery state. Requires restart (mixin toggle read at startup).")
                .define("enableModelBakeryCleanup", false);

        ENABLE_MODEL_VERTEX_DEDUP = builder
                .comment("Module 27 (default OFF): Deduplicate Vector3f positions created in ModelPart.Vertex within a bounded weak cache. OFF by default because the shared Vector3f is mutable: custom model loaders / animation code that calls pos.set()/add()/mul() can silently corrupt every model using the same cached position. Enable only if all model code treats positions as immutable. Requires restart (mixin toggle read at startup).")
                .define("enableModelVertexDedup", false);

        MODEL_VERTEX_MAX_CACHE_ENTRIES = builder
                .comment("Module 27: Maximum entries in the ModelPart.Vertex Vector3f weak intern cache (0 disables caching). Applied on config reload.")
                .defineInRange("modelVertexMaxCacheEntries", 65536, 0, 262144);

        ENABLE_JEI_TYPED_ITEM_STACK_DEDUP = builder
                .comment("Module 28 (Client, JEI): Deduplicate immutable JEI NormalizedTypedItem and NormalizedTypedItemStack instances within a bounded weak cache. Requires restart (mixin toggle read at startup).")
                .define("enableJeiTypedItemStackDedup", true);

        JEI_TYPED_ITEM_STACK_MAX_CACHE_ENTRIES = builder
                .comment("Module 28 (Client, JEI): Maximum entries in EACH of the JEI TypedItemStack weak intern caches (plain items and patched NormalizedTypedItemStack); 0 disables caching. Applied on config reload.")
                .defineInRange("jeiTypedItemStackMaxCacheEntries", 262144, 0, 524288);

        ENABLE_KUBEJS_SKIP_LOG_OPT = builder
                .comment("Module 29 (World Load, KubeJS): Suppress KubeJS RecipesKubeEvent#infoSkip per-recipe log spam (11,000+ synchronous disk writes during datapack load). Requires restart (mixin toggle read at startup).")
                .define("enableKubeJsSkipLogOpt", true);

        ENABLE_HOPPER_OPT = builder
                .comment("Module 30 (Server TPS): Skip HopperBlockEntity#getEntityContainer AABB entity scans when the target block is a full solid collision block. Requires restart (mixin toggle read at startup).")
                .define("enableHopperOpt", true);

        ENABLE_STARTUP_SAMPLER = builder
                .comment("Module 31 (Diagnostics, default OFF): Sample ALL thread stacks every 50ms from AtmMemOpt's constructor until the title screen (or a 240s timeout) and write a bounded aggregate to logs/atmmemopt-startup-samples.txt. Requires restart (read at mod construction).")
                .define("enableStartupSampler", false);

        ENABLE_PARALLEL_RECIPE_DECODE = builder
                .comment("Module 32 (World Load): Parallelize the per-recipe DFU codec decode in vanilla RecipeManager.apply() on a bounded daemon-worker pool; assembly of byName/byType stays sequential and keeps vanilla iteration order. Requires restart (mixin toggle read at startup).")
                .define("enableParallelRecipeDecode", true);

        PARALLEL_RECIPE_DECODE_MIN_RECIPES = builder
                .comment("Module 32: Minimum recipe count before parallel decode is used. Below this the exact vanilla path runs on the calling thread. Applied on config reload.")
                .defineInRange("parallelRecipeDecodeMinRecipes", 2000, 0, 1000000);

        PARALLEL_RECIPE_DECODE_BLOCKLIST = builder
                .comment("Module 32: Comma-separated recipe serializer type ids (e.g. kubejs:shaped,create:sequenced_assembly) that must always be decoded sequentially. Types that fail in a parallel worker are also learned into an in-memory (per-JVM) blocklist. Applied on config reload.")
                .define("parallelRecipeDecodeBlocklist", "");

        ENABLE_JEI_UID_MEMOIZATION = builder
                .comment("Module 33 (Client, JEI): Memoize ItemStack UIDs during JEI registration only, with a bounded weak cache discarded at registration end/restart. Requires restart (mixin toggle read at startup).")
                .define("enableJeiUidMemoization", true);

        JEI_UID_CACHE_MAX_ENTRIES = builder
                .comment("Module 33: Maximum entries in the JEI UID weak cache (default 262144, range 0..524288). ATM10 measured ~95k distinct UIDs (Ingredient 91,645 / Recipe 95,611 in the 2026-11-29 session), above the old 65536 cap; 262144 gives headroom and matches the distinct-tracker cap set in Wave 7b. 0 disables caching while keeping diagnostics. Applied on config reload.")
                .defineInRange("jeiUidCacheMaxEntries", 262144, 0, 524288);

        JEI_DISTINCT_TRACKING_DIAGNOSTICS = builder
                .comment("Module 33 ([DIAG], default OFF): Maintain the distinct-UID sets used only by /atmmemopt status diagnostics. OFF skips all ~12M per-UID set lookups and the strong UID sets during JEI registration without changing any JEI-visible value. ON preserves the previous diagnostics exactly. Applied on config load/reload.")
                .define("jeiDistinctTrackingDiagnostics", false);

        ENABLE_JEI_PARALLEL_ADD_RECIPES = builder
                .comment("Module 34 (Client, JEI): Parallelize only the per-recipe pre-computation inside RecipeManagerInternal.addRecipes; the merge into shared maps stays sequential in original order. Only namespaces on the allowlist use the parallel path, and categories that fail in a worker are blocked for the rest of the JVM run. Requires restart (mixin toggle read at startup).")
                .define("enableJeiParallelAddRecipes", true);

        JEI_PARALLEL_CATEGORY_ALLOWLIST = builder
                .comment("Module 34: Comma-separated recipe-type namespaces eligible for parallel pre-computation; default is the 14-namespace ATM10 set below (the original 13-namespace PR #32 set, 137 categories, plus modern_industrialization audited in Wave 20); the 25 unsafe categories found are builtin-blocked in code. Categories outside the list stay on the exact JEI sequential path, and any category that fails in a worker also falls back sequentially and is blocked for the rest of the JVM run. Applied on config reload.")
                .define("jeiParallelCategoryAllowlist",
                        "minecraft,farmersdelight,create,botanypots,xycraft_machines,irons_spellbooks,silentgear,generatorgalore,industrialforegoing,mekanism,ae2,enderio,immersiveengineering,modern_industrialization");

        ENABLE_RECIPE_MEMOIZATION = builder
                .comment("Module 35 (World Load): Memoize decoded vanilla recipes in-JVM across reloads/world re-entry in RecipeManager.apply(). The whole cache is dropped when tags, packs, KubeJS scripts, mod versions or the MC version change; when any key input is unavailable everything is decoded fresh. Requires restart (mixin toggle read at startup).")
                .define("enableRecipeMemoization", true);

        RECIPE_MEMO_MAX_ENTRIES = builder
                .comment("Module 35: Maximum memoized recipe entries. The whole cache is cleared on overflow (never unbounded). 0 disables storing entries while diagnostics keep running. Applied on config reload.")
                .defineInRange("recipeMemoMaxEntries", 131072, 0, 1048576);

        ENABLE_KUBEJS_SKIP_ASSET_VALIDATION = builder
                .comment("Module 36 (Startup / Disk I/O, KubeJS): Skip KubeFileResourcePack#scanForInvalidFiles dev-time filename walk (~5.2s of synchronous disk I/O over 2,094+ files on ATM10 launch). Requires restart (mixin toggle read at startup).")
                .define("enableKubeJsSkipAssetValidation", true);

        ENABLE_PARALLEL_JSON_RELOAD = builder
                .comment("Module 37 (World Load / Reload): Parallelize JSON file reading and Gson parsing in SimpleJsonResourceReloadListener.scanDirectory for large directories (recipes, advancements, loot modifiers, etc.) while preserving vanilla insertion order. Requires restart (mixin toggle read at startup).")
                .define("enableParallelJsonReload", true);

        PARALLEL_JSON_RELOAD_MIN_FILES = builder
                .comment("Module 37: Minimum JSON file count in a directory before parallel scanning is used. Applied on config reload.")
                .defineInRange("parallelJsonReloadMinFiles", 256, 16, 100000);

        ENABLE_DATA_MAP_PREPARSE = builder
                .comment("Module 46 (World Load / Reload, default OFF): Pre-read and pre-decode DataMapLoader's data-map JSON on the bounded worker pool before the sequential vanilla load replays the parsed results in exact order. The vanilla load/apply path, error logging/skip semantics and iteration order are unchanged; any pre-parse failure or identity mismatch falls back to the exact sequential readData. Requires restart (mixin toggle read at startup). EXPERIMENTAL: keep OFF until an ON/OFF ATM10 parity run matches.")
                .define("enableDataMapPreparse", false);

        ENABLE_ADVANCEMENT_PREDECODE = builder
                .comment("Module 47 (World Load / Reload, default OFF): Pre-decode condition-free advancement JSON on the bounded worker pool inside ServerAdvancementManager.apply, then serve those exact decoded values (or the exact cached exception) from the unchanged vanilla loop. Condition-bearing entries, duplicate JSON identities, inputs below the internal minimum, and any worker/interruption/Error doubt fall back to exact vanilla decoding. Requires restart (mixin toggle read at startup). EXPERIMENTAL: keep OFF until an ON/OFF ATM10 parity run matches.")
                .define("enableAdvancementPredecode", false);

        ENABLE_TAG_LOADER_LOAD_PREPARSE = builder
                .comment("Module 48 (World Load / Reload, default OFF): Parse tag JSON files on the bounded worker pool before the unchanged sequential TagLoader.load loop replays them in exact pack/file order. Only file parsing is parallel; TagLoader.build (dependency sort + insertion-ordered resolution), replace/removal application, listener order and the reload barrier are unchanged. Small loads, identity mismatches, per-file exceptions and any worker/interruption/Error doubt fall back to the exact stock code path for that item (or the whole load). Requires restart (mixin toggle read at startup). EXPERIMENTAL: keep OFF until an ON/OFF ATM10 parity run matches.")
                .define("enableTagLoaderLoadPreparse", false);

        ENABLE_TAG_LOADER_LOAD_PREPARSE_DIAGNOSTICS = builder
                .comment("Module 48 diagnostics (default OFF): Compute and show an order-sensitive SHA-256 fingerprint of the final merged tag view in /atmmemopt status, next to the M48 parsed/redone/failed counters. The fingerprint is fed from TagsUpdatedEvent, not from the TagLoader mixin, so it can be enabled with enableTagLoaderLoadPreparse=false to capture the OFF baseline; ON vs OFF fingerprints must then match. Costs one pass over all bound tags per tag update while enabled. Applied on config reload.")
                .define("enableTagLoaderLoadPreparseDiagnostics", false);

        ENABLE_REGION_COMPRESSION_OPT = builder
                .comment("Module 38a (Storage / Chunk I/O): Configure MC 1.21.1's native RegionFileVersion for chunk saves (default 'lz4': 5-10x faster chunk save/load CPU & I/O, 100% vanilla-readable).")
                .define("enableRegionCompressionOpt", true);

        REGION_COMPRESSION_MODE = builder
                .comment("Module 38a: Native RegionFileVersion mode ('lz4', 'deflate', or 'none'). Default 'lz4'.")
                .define("regionCompressionMode", "lz4");

        ENABLE_STARTUP_LOG_SPAM_FILTER = builder
                .comment("Module 38b (Disk I/O / Startup): Suppress verified harmless high-volume INFO/WARN log spam (potionsmaster listResources, JEI AdvancedRegistration INFO, SoundEngine missing sounds, ClientRecipeBook unknown categories) to cut synchronous disk writes. Never suppresses ERROR/FATAL.")
                .define("enableStartupLogSpamFilter", true);

        ENABLE_LIGHT_TEXTURE_CACHE = builder
                .comment("Module 39a (GPU / Client CPU): Cache LightTexture.updateLightTexture inputs and skip redundant 16x16 lightmap recalculation + glTexSubImage2D GPU uploads when lighting has not changed. Requires restart (mixin toggle read at startup).")
                .define("enableLightTextureCache", true);

        ENABLE_SHADOW_PASS_PARTICLE_SKIP = builder
                .comment("Module 39b (GPU / Iris): Skip particle rendering during Iris shader shadow passes. Applied on config reload.")
                .define("enableShadowPassParticleSkip", true);

        ENABLE_IRIS_BLOB_SHADOW_SKIP = builder
                .comment("Module 39c (GPU / Iris): Skip vanilla round entity blob shadows when an Iris shader pack is actively rendering dynamic shadows. Applied on config reload.")
                .define("enableIrisBlobShadowSkip", true);

        ENABLE_NBT_INTERN_OPT = builder
                .comment("Module 40a/b (RAM): Intern short (<= 64 chars) CompoundTag keys and immutable StringTag values in bounded caches. Requires restart (mixin toggle read at startup).")
                .define("enableNbtInternOpt", true);

        NBT_KEY_MAX_CACHE_ENTRIES = builder
                .comment("Module 40a: Maximum entries in the bounded NBT key intern cache (0 disables key interning). Applied on config reload.")
                .defineInRange("nbtKeyMaxCacheEntries", 32768, 0, 262144);

        STRING_TAG_MAX_CACHE_ENTRIES = builder
                .comment("Module 40b: Maximum entries in the bounded weak StringTag intern cache (0 disables StringTag interning). Applied on config reload.")
                .defineInRange("stringTagMaxCacheEntries", 65536, 0, 262144);

        ENABLE_LITERAL_CONTENTS_INTERN_OPT = builder
                .comment("Module 40c (RAM): Intern short (<= 64 chars) immutable PlainTextContents.LiteralContents instances in a bounded weak cache. Requires restart (mixin toggle read at startup).")
                .define("enableLiteralContentsInternOpt", true);

        LITERAL_CONTENTS_MAX_CACHE_ENTRIES = builder
                .comment("Module 40c: Maximum entries in the bounded weak LiteralContents intern cache (0 disables caching). Applied on config reload.")
                .defineInRange("literalContentsMaxCacheEntries", 65536, 0, 262144);

        ENABLE_ENTITY_PUSH_THROTTLING = builder
                .comment("Module 41 (Server TPS): Throttle LivingEntity#pushEntities() (per-tick AABB entity collision scan) to 1 in 4 ticks for distant non-critical entities. Requires restart (mixin toggle read at startup).")
                .define("enableEntityPushThrottling", true);

        ENTITY_PUSH_THROTTLE_DISTANCE = builder
                .comment("Module 41: Distance (in blocks) beyond which non-critical entities throttle pushEntities() to 1 in 4 ticks. Applied on config reload.")
                .defineInRange("entityPushThrottleDistance", 32, 16, 256);

        ENABLE_SKY_FOG_SAMPLER_CACHE = builder
                .comment("Module 42 (Client CPU / GPU): Cache 6x6x6 biome-blended CubicSampler results in ClientLevel#getSkyColor and FogRenderer#setupColor on a 0.25-block grid (eliminates up to 432 biome Voronoi lookups per frame). Requires restart (mixin toggle read at startup).")
                .define("enableSkyFogSamplerCache", true);

        ENABLE_AETHER_RECIPE_RELOAD_SKIP = builder
                .comment("Module 43 (World Load / RAM, Aether): Skip Aether RecipeReloadListener#prepare(), which parses all 50,000+ recipe JSONs (~6.2s + hundreds of MB of garbage) even though its apply() ignores the parsed map and only clears FreezingBlock caches. Requires restart (mixin toggle read at startup).")
                .define("enableAetherRecipeReloadSkip", true);

        ENABLE_ORACLE_INDEX_LAZY_EMBEDDINGS = builder
                .comment("Module 44 (Client Startup CPU + Native/Heap RAM, Oracle Index): Lazily defer starting Oracle Index's ONNX Runtime + AllMiniLmL6V2 neural-network embedding thread (~6.8s CPU + ~50-150 MB RAM at startup) until the player actually opens Oracle Index semantic search. Requires restart (mixin toggle read at startup).")
                .define("enableOracleIndexLazyEmbeddings", true);

        ENABLE_BIOME_LOOKUP_CACHE = builder
                .comment("Module 45 ([CPU]): Exact 16-entry direct-mapped ThreadLocal cache on BiomeManager#getBiome(BlockPos) to avoid repeated 8-corner 3D Voronoi calculations for identical coordinates. EARLY-READ FLAG: the mixin plugin reads this value directly from atmmemopt-common.toml before the ModConfigSpec is loaded; changing it in-game/GUI has no effect until restart.")
                .define("enableBiomeLookupCache", true);

        ENABLE_POST_LOAD_CACHE_TRIM = builder
                .comment("Modules 12/28 ([RAM]): Trim provably dead weak references from the M12 (ResourceLocation) and M28 (JEI TypedItemStack) intern caches at post-load/registration-end lifecycle points. Default true (dead-reference-only trim has zero behavior change). When false, no trim fires while M12/M28 interning stays active. Applied on config reload.")
                .define("enablePostLoadCacheTrim", true);

        builder.pop();
        SPEC = builder.build();
    }

    private AtmMemOptConfig() {
    }

    /**
     * Fast, exception-free check for whether NeoForge's ModConfigSpec has been loaded.
     * Prevents millions of IllegalStateException stack traces during early mod loading.
     */
    public static boolean isSpecLoaded() {
        return SPEC.isLoaded();
    }

    /**
     * Reads a boolean toggle directly from config/atmmemopt-common.toml during early Mixin loading.
     * Mixins must decide before the spec exists, so for early-only toggles (including
     * enableNativeImageDiagnostics, enableNameplateCulling and enableBiomeLookupCache)
     * this file value - not the ModConfigSpec value - is authoritative until a restart.
     */
    public static boolean getEarlyBoolean(String key, boolean defaultValue) {
        Map<String, String> values = loadEarlyValues();
        String raw = values.get(key);
        if (raw == null) {
            return defaultValue;
        }
        String value = raw.trim();
        // Boolean.parseBoolean() silently maps typos ("ture", "1", "yes") to false,
        // disabling a module before NeoForge's ModConfigSpec can validate the value.
        if (value.equalsIgnoreCase("true")) {
            return true;
        }
        if (value.equalsIgnoreCase("false")) {
            return false;
        }
        LOGGER.warn("[AtmMemOpt] Invalid boolean value '{}' for '{}' in config/atmmemopt-common.toml; using default {}.",
                value, key, defaultValue);
        return defaultValue;
    }

    /**
     * Reads a string value directly from config/atmmemopt-common.toml during early Mixin loading
     * (used for Module 32's blocklist before the ModConfigSpec is available).
     */
    public static String getEarlyString(String key, String defaultValue) {
        String raw = loadEarlyValues().get(key);
        return raw == null ? defaultValue : EarlyConfigValueHelper.unquote(raw);
    }

    private static Map<String, String> loadEarlyValues() {
        Map<String, String> cached = earlyValues;
        if (cached != null) {
            return cached;
        }
        Map<String, String> parsed = new HashMap<>();
        Path configPath = FMLPaths.CONFIGDIR.get().resolve("atmmemopt-common.toml");
        if (Files.isRegularFile(configPath)) {
            try {
                for (String line : Files.readAllLines(configPath)) {
                    String trimmed = line.trim();
                    if (trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.startsWith("[")) {
                        continue;
                    }
                    int eq = trimmed.indexOf('=');
                    if (eq > 0) {
                        String k = trimmed.substring(0, eq).trim();
                        String v = trimmed.substring(eq + 1).trim();
                        int commentIdx = v.indexOf('#');
                        if (commentIdx >= 0) {
                            v = v.substring(0, commentIdx).trim();
                        }
                        parsed.put(k, v);
                    }
                }
            } catch (IOException e) {
                LOGGER.warn("Failed to read early config {}, falling back to defaults.", configPath, e);
            }
        }
        earlyValues = parsed;
        return parsed;
    }
}
