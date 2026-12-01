# AtmMemOpt

Personal memory, rendering, tick, I/O, and load-time optimization mod for **All the Mods 10 (ATM10)**.

- **Version:** `0.1.2` (+ Waves 13–30 updates)
- **Minecraft:** 1.21.1 / **NeoForge:** 21.1.266 / **Java:** 21
- **Status:** In-game verified on ATM10 v8.6 (v0.1.2 benchmarked with 0 missing recipes, −1.3 GB heap, and −17.7 s JEI startup; Waves 13–30 add M46 `DataMapLoader` pre-parse, M47 `ServerAdvancementManager` pre-decode, and M48 `TagLoader` pre-parse all default ON, M34 expanded to 16 namespaces, M35 `SoftReference` memoization with `ReferenceQueue` pruning, M12/M28 epoch-based cold-entry cache shrink, and raised M17 quad cap). Verified in CI with 301 JUnit 5 unit, property, and Mixin safety-contract tests.
- **License:** MIT

> ⚠️ Built and tuned for one specific ATM10 (v8.6, 400+ mods) setup. It patches internals of Minecraft, NeoForge, and other mods via Mixins, so it may behave differently on other mod sets or versions. Use at your own risk. Every category and module can be switched off individually (see [Configuration](#configuration)).

## What it does

AtmMemOpt organizes its optimizations into **6 effect categories** (`RAM`, `GPU`, `CPU`, `LOAD`, `IO`, `DIAG`). All Mixin-based modules are gated twice — by `config/atmmemopt-common.toml` (`[categories]` master switches + `[modules]` per-feature flags) and by `AtmMemOptMixinPlugin`, which verifies target mod presence via `LoadingModList` and flags any unresolved `require = 0` targets as `DEGRADED` instead of crashing startup. An event-driven `MemoryPressureGuard` also watches JVM low-memory notifications and auto-purges bounded caches under high heap pressure (zero polling overhead).

### RAM — Memory & GC Optimization

| Module | Target | Effect |
|---|---|---|
| M1 | owo-lib (`DerivedComponentMap`) | Lazily allocates the delegate `PatchedDataComponentMap` and unwraps `DerivedComponentMap` on item stacks that do not override `deriveStackComponents` |
| M2 | Vanilla (`PatchedDataComponentMap`) | Normalizes empty patches; fast paths for empty `fromPatch` / `applyPatch` / `restorePatch` / `copy` (compatible with Accessories' `invasiveopts` and FerriteCore) |
| M3 | Iron's Spells 'n Spellbooks | Interns immutable `SpellData` / `SpellSlot` / empty `SpellSlot[]` / `SpellContainer` by `(spell, level, locked)` key; avoids redundant `getOrCreate` allocations |
| M4 | Iris (`glsl_transformer`) | Auto-purges `glsl_transformer` AST/token parser caches 30 s after shader pipeline load; manual purge command included |
| M6 | Vanilla (`ItemEnchantments`) | Interns immutable enchantment maps (reference-identity `Holder` weak keys + single-enchant fast path) and unifies empty instances to `ItemEnchantments.EMPTY` |
| M7 | Vanilla (`VoxelShape`) | Deduplicates `DoubleArrayList` coordinates, `BitSetDiscreteVoxelShape`, `ArrayVoxelShape`, and `CubeVoxelShape` in bounded caches (default 131,072 shapes / 65,536 coord lists / 32,768 discrete shapes) |
| M10 | Vanilla (`DataComponentPatch`) | Interns immutable `DataComponentPatch` instances (single-entry fast path + payload-bounded weak cache) and shares backing `Reference2ObjectMap` copy-on-write on `asPatch()` |
| M11 | Vanilla (`PalettedContainer`) | **Default OFF:** Replaces per-container `ThreadingDetector` (`Semaphore` + `ReentrantLock`) with a shared no-op detector (unmeasured safety trade-off; vanilla behavior is safer) |
| M12 | Vanilla (`ResourceLocation`) | Interns `namespace` strings (zero-alloc `"minecraft"` fast path), deduplicates `ResourceLocation` instances in a bounded weak cache (default 262,144), and trims dead weak entries plus epoch-based cold entries (zero hits in the current epoch) on reload completion (`enablePostLoadCacheTrim`, default ON; trim/shrink counters in status) |
| M13/18 | Vanilla (`Climate.Parameter` / `RTree`) | Interns immutable biome `Climate.Parameter(min, max)` instances and `Climate.Parameter[]` parameter-space arrays |
| M14 | Vanilla (`SpriteContents`) | Closes and drops static sprite mipmap `NativeImage` levels (`1..N`) after GPU atlas upload (keeps `originalImage` level 0 intact; measured −77.8 MB native memory) |
| M15/17 | Vanilla (`BakedQuad` / `FaceBakery`) | Deduplicates identical `BakedQuad` vertex `int[]` arrays and `BakedQuad` instances in separate bounded weak caches (default 131,072 each) |
| M16 | Vanilla (`TagEntry`) | Interns immutable `TagEntry` instances across datapack tags |
| M22 | Vanilla (`Style`) | Interns plain immutable `Style` instances (no click/hover event, font, or insertion) from `Style#create`; `Style.EMPTY` fast path |
| M27 | Vanilla (`ModelPart.Vertex`) | **Default OFF:** Deduplicates `Vector3f` positions in `ModelPart.Vertex` (off by default because `Vector3f` is mutable and custom animation code could mutate shared instances) |
| M28 | JEI (`NormalizedTypedItem` / `NormalizedTypedItemStack`) | Deduplicates immutable JEI typed item stack wrappers in bounded weak caches (default 262,144 each) and trims dead weak entries plus epoch-based cold entries (zero hits in the current epoch) after JEI registration (`enablePostLoadCacheTrim`, default ON; trim/shrink counters in status) |
| M40a/b | Vanilla (`CompoundTag` / `StringTag`) | Interns short (`<= 64` chars) `CompoundTag` keys and immutable `StringTag` values in bounded caches |
| M40c | Vanilla (`PlainTextContents.LiteralContents`) | Interns short (`<= 64` chars) immutable `LiteralContents` instances in a bounded weak cache |
| Guard | JVM MemoryMXBean | Event-driven low-memory guard (`autoPurgeHeapThresholdPercent`, default 88%, 60 s cooldown) that auto-purges bounded caches under high heap pressure |

### GPU — Rendering & Shader Optimization

| Module | Target | Effect |
|---|---|---|
| M9a | Vanilla (`BlockEntityRenderDispatcher`) | Distance-culls non-whitelisted BlockEntityRenderers beyond 48 blocks (24 blocks during Iris shadow passes); config hot-reload & `/atmmemopt diag ber` included |
| M9b | Vanilla (`Minecraft`) | Caps FPS at 15 while the game window is unfocused |
| M9c | Vanilla (`ParticleEngine`) | Distance-culls particle spawning beyond 48 blocks (before allocation) and suppresses new particles while unfocused |
| M9d | Vanilla (`EntityRenderDispatcher` / `EntityRenderer`) | Distance-culls non-whitelisted entities (64 blocks general / 32 `ItemEntity` / 24 `ExperienceOrb` / 32 Iris shadow pass), skips distant vanilla blob shadows (24 blocks), and culls distant non-player nameplates (32 blocks) |
| M39a | Vanilla (`LightTexture`) | Caches `LightTexture#updateLightTexture` inputs and skips redundant 16×16 lightmap recalculation and `glTexSubImage2D` GPU uploads when lighting is unchanged |
| M39b | Iris + Vanilla (`ParticleEngine`) | Skips particle rendering during Iris shader shadow passes |
| M39c | Iris + Vanilla (`EntityRenderDispatcher`) | Skips vanilla round entity blob shadows when an Iris shader pack is actively rendering dynamic shadows |
| M42 | Vanilla (`ClientLevel` / `FogRenderer`) | Caches 6×6×6 biome-blended `CubicSampler` results for sky and fog color on a 0.25-block grid (avoids up to 432 biome Voronoi lookups per frame) |

### CPU — Server TPS & Tick Optimization

| Module | Target | Effect |
|---|---|---|
| M20 | Vanilla (`Mob`) | Throttles `serverAiStep()` for distant non-critical mobs (1/2 beyond 48 blocks, 1/4 beyond 64 blocks; bosses, villagers, pets, named/persistent, active-target, and whitelisted mobs excluded) |
| M21 | Vanilla (`ItemEntity` / `ExperienceOrb`) | Expands drop/XP merge search radius (default 1.5 blocks vs. vanilla 0.5) to merge dense drops faster |
| M30 | Vanilla (`HopperBlockEntity`) | Skips `getEntityContainer` AABB entity scans when the target block above the hopper is a full solid collision block |
| M41 | Vanilla (`LivingEntity`) | Throttles `pushEntities()` per-tick AABB collision scans to 1 in 4 ticks for distant non-critical entities (beyond 32 blocks) |
| M45 | Vanilla (`BiomeManager`) | Exact 64-slot direct-mapped `ThreadLocal` cache on `BiomeManager#getBiome(BlockPos)` with O(1) generation invalidation on world stop/logout |

### LOAD — Startup, Reload & JEI Acceleration

| Module | Target | Effect |
|---|---|---|
| M8a | JEI (`ElementSearch` / `FuelRecipeMaker`) | Parallelizes JEI search-filter index construction, defers the heavy `TOOLTIPS` index until the first tooltip search (measured 18.8 s → 1.27 s), and caches fuel recipe lookups |
| M8b | JEIStuff (`LootRecipes`) | Skips the synchronous 2,595-entry loot-table scan on world join (~5.9 s saved) |
| M32 | Vanilla (`RecipeManager`) | Non-cancelling chunked parallel recipe DFU codec pre-decode (256 recipes/task) while preserving vanilla `RecipeManager.apply()` execution, iteration order, and dynamic mod recipe injection |
| M33 | JEI (`ItemStack` UID) | Memoizes `ItemStack` UIDs during JEI registration only in a bounded weak cache (default 262,144), discarded at registration end |
| M34 | JEI (`RecipeManagerInternal.addRecipes`) | Chunked parallel per-recipe pre-computation with sequential in-order merge for an audited 16-namespace allowlist (original 13 + Wave 20 `modern_industrialization` + Wave 27 `ironfurnaces`, `framedblocks`; 25 unsafe categories builtin-blocked; worker failures fall back sequentially and self-block; see `M34_BYTECODE_AUDIT.md` and `M34_BYTECODE_AUDIT_2.md`) |
| M35 | Vanilla (`RecipeManager`) | In-JVM `SoftReference`-based memoization of decoded vanilla recipes across reloads/re-entry with `ReferenceQueue` pruning (`live` / `reclaimed` / `redecoded` counters in status), keyed by streaming SHA-256 fingerprint of tags, packs, KubeJS scripts, mod versions, and MC version |
| M36 | KubeJS (`KubeFileResourcePack`) | Skips dev-time `scanForInvalidFiles` filename walk (~5.2 s of synchronous disk I/O at launch) |
| M37 | Vanilla (`SimpleJsonResourceReloadListener`) | Chunked parallel JSON file reading and Gson parsing for large directories (`>= 256` files) while preserving vanilla insertion order |
| M43 | Aether (`RecipeReloadListener`) | Skips Aether's unused full-recipe JSON `prepare()` parse (its `apply()` ignores the parsed map and only clears `FreezingBlock` caches) |
| M44 | Oracle Index (`SemanticSearch`) | Defers starting Oracle Index's ONNX Runtime / `AllMiniLmL6V2` embedding thread (~6.8 s CPU + ~50–150 MB RAM at startup) until semantic search is actually opened |
| M46 | NeoForge (`DataMapLoader`) | Prepare-only parallel pre-parse of condition-free data-map JSON on the bounded worker pool (`enableDataMapPreparse`, default ON) with recursive condition pre-screening, per-file partial replay (Wave 30), fail-closed sequential vanilla fallback, and adoption/fallback/partial counters in status |
| M47 | Vanilla (`ServerAdvancementManager`) | Apply-window parallel pre-decode of condition-free advancement JSON on the bounded worker pool (`enableAdvancementPredecode`, default ON) with recursive condition pre-screening, exact vanilla loop replay, fail-closed sequential fallback, and adoption/fallback counters in status |
| M48 | Vanilla (`TagLoader`) | Parallel pre-parse of condition-free tag JSON files on the bounded worker pool (`enableTagLoaderLoadPreparse`, default ON; `enableTagLoaderLoadPreparseDiagnostics` default OFF) before unchanged sequential `TagLoader.load` replay and `TagLoader.build`, with recursive condition pre-screening, fail-closed sequential fallback, and optional order-sensitive SHA-256 tag-view fingerprint diagnostics |

### IO — Storage & Disk I/O Optimization

| Module | Target | Effect |
|---|---|---|
| M29 | KubeJS (`RecipesKubeEvent`) | Suppresses KubeJS `infoSkip` per-recipe log spam (11,000+ synchronous disk writes during datapack load) |
| M38a | Vanilla (`RegionFileVersion`) | Configures MC 1.21.1's native chunk region compression (default `lz4`: 5–10× faster chunk save/load CPU & I/O, 100% vanilla-readable) |
| M38b | Log4j startup/reload spam | Suppresses verified harmless high-volume INFO/WARN log spam (`potionsmaster`, JEI `AdvancedRegistration`, `SoundEngine` missing sounds, `ClientRecipeBook` unknown categories); never suppresses ERROR/FATAL |

### DIAG — Diagnostics & Profiling (all default OFF)

| Module | Target | Effect |
|---|---|---|
| M5 | Vanilla (`NativeImage`) | Tracks unclosed `NativeImage` allocation sites and `close()` calls for `/atmmemopt diag nativeimage` |
| M8c | Vanilla (`SimpleReloadInstance`) | Logs the Top 10 slowest resource/datapack reload listeners (`prepare` / `apply` timings) |
| M24 | Vanilla (`BitmapProvider`) | Diagnostics only: counts font glyph `NativeImage` allocations (no post-upload close because vanilla reuses glyph images on later bakes) |
| M25 | Vanilla reload listeners | Diagnostics only (requires M8c): records per-listener heap-used deltas alongside M8c timings |
| M26 | Vanilla (`ModelBakery`) | Audit only: counts staging maps still reachable after client model reload without modifying state |
| M31 | JVM threads | Samples all thread stacks every 50 ms from mod construction until the title screen (or 240 s timeout) and writes an aggregate report to `logs/atmmemopt-startup-samples.txt` |

> **Removed module:** M23 (`TagKey` / `ResourceKey` interning) was removed in `7e6db76` after cross-registry `Holder` collisions were found.

## Measured Results (v0.1.2 on ATM10 v8.6)

Measured on ATM10 v8.6 (MC 1.21.1 / NeoForge 21.1.266 / Java 21 Generational ZGC, `-Xmx12G`, 2026-11-30). Full report in [`docs/v012-benchmark-and-next-research.md`](docs/v012-benchmark-and-next-research.md).

| Metric | Without AtmMemOpt | AtmMemOpt v0.1.2 ON | Delta |
|---|---:|---:|---:|
| Loaded recipes (`RecipeManager`) | `99,250` (0 errors) | **`99,251`** (0 errors, 0 fallbacks) | 0 missing |
| JEI ingredient filter build | `18.79 s` | **`1.27 s`** | **−17.5 s (~14.8× faster)** |
| JEI total startup (`Starting JEI`) | `51.23 s` | **`33.55 s`** | **−17.7 s (−34.5%)** |
| Heap used (Spark summary) | `8.9 GB / 11.7 GB` | **`7.6 GB / 11.7 GB`** | **−1.3 GB** |
| ZGC Old Generation | `6.4 GB` | **`5.4 GB`** | **−1.0 GB** |
| ZGC Minor Cycles (during sample) | `43` (avg `2.5 s`) | **`24`** (avg `5.2 s`) | **~2× less frequent** |
| ZGC Major Cycles (during sample) | `6` (avg `12.1 s`) | **`5`** (avg `19.5 s`) | **~1.6× longer interval** |
| Static sprite mipmap native RAM freed (M14) | — | **`77.8 MB`** (`279,308` images) | **−77.8 MB off-heap** |
| KubeJS `infoSkip` log lines suppressed (M29) | — | **`11,037`** | −11k sync writes |

Former top heap consumers (`DerivedComponentMap`, `DoubleArrayList`, `Climate$Parameter`, `DataComponentPatch`, `CommonToken`, `ArrayVoxelShape`, `BitSetDiscreteVoxelShape`) all dropped out of the Spark heap summary top list.

In a subsequent 2026-12-01 real-machine ATM10 run with Waves 24–30 code (M46, M47, and M48 live as default ON), M47 pre-decoded and replayed `27,972` advancements with all `22,568` fallbacks being recursive condition pre-screens, M48 replayed `18,151 / 18,151` tag files, and M34 pre-computed and merged `358,125` recipes with `0` failures. Heap totals from that run are session-dependent and not directly comparable to the v0.1.2 benchmark table above.

## Commands

Client commands (`/atmmemopt`):
- `/atmmemopt status` — 6-category summary (`RAM` / `GPU` / `CPU` / `LOAD` / `IO` / `DIAG`) plus JVM heap, non-heap, metaspace, and direct-buffer usage
- `/atmmemopt status detail` — full per-module Mixin state (including `DEGRADED` warnings) and savings counters across all modules
- `/atmmemopt purge-shader-cache` — immediately releases Iris `glsl_transformer` caches and stream references
- `/atmmemopt purge-caches` — purges bounded caches across M3, M4, M6, M7, M10, M12, M13, M15, M16, M22, M27, M28, M33, M35, and M40 (plus the JEI fuel cache) and resets M32/M34/M35 diagnostic counters while preserving learned safety blocklists
- `/atmmemopt diag all` — runs `status detail` + `sprites` + `ber` + `entity` (+ `nativeimage` if M5 is enabled) in one command
- `/atmmemopt diag nativeimage [on|off|reset]` — top 20 allocation sites of unclosed `NativeImage`s (requires M5 enabled + restart)
- `/atmmemopt diag ber [reset]` — top 20 dispatched/culled BlockEntityRenderer classes (with whitelist status)
- `/atmmemopt diag entity [reset]` — top 20 rendered/culled Entity classes (with whitelist status)
- `/atmmemopt diag sprites` — zero-overhead breakdown of `TextureAtlas` / `SpriteContents` live `NativeImage` counts and estimated native memory usage
- `/atmmemopt diag jei-uid [reset]` — M33 JEI UID memoization hit/miss stats (and distinct UID counts when `jeiDistinctTrackingDiagnostics = true`)
- `/atmmemopt diag jei-addrecipes [reset]` — M34 JEI parallel `addRecipes` batch/precompute/blocklist diagnostics

Server / OP commands (permission level 2):
- `/atmmemopt-server status` (or `/atmmemopt status` on Dedicated Server) — 6-category server/common summary and JVM memory usage
- `/atmmemopt-server status detail` (or `/atmmemopt status detail` on Dedicated Server) — full per-module server/common breakdown
- `/atmmemopt-server purge-caches` (or `/atmmemopt purge-caches` on Dedicated Server) — purges server/common caches

## Configuration

`config/atmmemopt-common.toml` is split into two sections:

- **`[categories]`** — 6 master switches (`enableRamOptimizations`, `enableGpuOptimizations`, `enableCpuOptimizations`, `enableLoadOptimizations`, `enableIoOptimizations`, `enableDiagnostics`, all `true` by default) plus `autoPurgeHeapThresholdPercent` (default `88`, `0` disables).
- **`[modules]`** — per-feature toggles and tunables. Mixin toggles are early-read from the TOML file before NeoForge loads `ModConfigSpec`, so changing Mixin toggles requires a game restart; most numeric limits and whitelists hot-reload.

Notable defaults (tuned for ATM10 v8.6):
- **Default OFF:** `enableNativeImageDiagnostics` (M5), `enableReloadProfiler` (M8c), `enablePalettedContainerOpt` (M11), `enableFontNativeImageRelease` (M24), `enableReloadArtifactAudit` (M25), `enableModelBakeryCleanup` (M26), `enableModelVertexDedup` (M27), `enableStartupSampler` (M31), `jeiDistinctTrackingDiagnostics` (M33 diag), and `enableTagLoaderLoadPreparseDiagnostics` (M48 diag).
- **Cache caps & trimming:** `enablePostLoadCacheTrim = true` (M12/M28 dead-reference trim + epoch-based cold-entry shrink at reload completion / JEI registration end), `voxelShapeMaxCacheEntries = 131072`, `voxelShapeDoubleListMaxEntries = 65536`, `discreteShapeMaxCacheEntries = 32768`, `dataComponentPatchMaxCacheEntries = 65536`, `resourceLocationMaxCacheEntries = 262144`, `bakedQuadMaxCacheEntries = 131072`, `bakedQuadMaxQuadEntries = 131072`, `jeiTypedItemStackMaxCacheEntries = 262144`, `jeiUidCacheMaxEntries = 262144`, `recipeMemoMaxEntries = 131072`, `nbtKeyMaxCacheEntries = 32768`, `stringTagMaxCacheEntries = 65536`, `literalContentsMaxCacheEntries = 65536`, `plainStyleMaxCacheEntries = 65536`.
- **Rendering / Tick / I/O:** `berCullingDistance = 48` (`berShadowCullingDistance = 24`), `entityCullingDistance = 64` (`entityShadowPassCullingDistance = 32`, `entityBlobShadowDistance = 24`), `particleCullingDistance = 48`, `unfocusedFpsLimit = 15`, `mobAiThrottleDistance = 48` / `64`, `entityPushThrottleDistance = 32`, `itemMergeRadius = 1.5`, `xpMergeRadius = 1.5`, `regionCompressionMode = "lz4"`.
- **JEI parallel `addRecipes` (M34):** `jeiParallelCategoryAllowlist` defaults to the 16 ATM10 namespaces: the 13 audited for PR #32 (`minecraft`, `farmersdelight`, `create`, `botanypots`, `xycraft_machines`, `irons_spellbooks`, `silentgear`, `generatorgalore`, `industrialforegoing`, `mekanism`, `ae2`, `enderio`, `immersiveengineering`), `modern_industrialization` audited in Wave 20 (`M34_BYTECODE_AUDIT.md`), plus `ironfurnaces` and `framedblocks` audited in Wave 27 (`M34_BYTECODE_AUDIT_2.md`); 25 unsafe categories are builtin-blocked in code.

See [`AtmMemOptConfig.java`](src/main/java/com/atmmemopt/config/AtmMemOptConfig.java) for every option, range, and comment.

## Building & Testing

Requires JDK 21. Target mod `compileOnly` dependencies are resolved automatically from Modrinth Maven and CurseMaven (you can optionally pass `-Patm10_mods_dir=<path>` to compile against local ATM10 mod JARs instead).

```bash
./gradlew --no-daemon build
```

This compiles all modules, runs the JUnit 5 test suite (unit, property, and Mixin safety-contract tests), and packages the JAR at `build/libs/atmmemopt-0.1.2.jar`. On Windows PowerShell, pass `"-Dorg.gradle.native=false"` if you encounter `native-platform.dll` issues (see [`docs/handoff.md`](docs/handoff.md) §1).

## Documentation

- [`docs/v012-benchmark-and-next-research.md`](docs/v012-benchmark-and-next-research.md) — v0.1.2 ATM10 v8.6 in-game benchmark results (ON vs. OFF) and next-optimization research
- [`docs/future_modpacks.md`](docs/future_modpacks.md) — Outlook for supporting other modpacks (1.21.1 NeoForge packs, ATM11/BMC6 on MC 26.1.2, and multi-loader considerations)
- [`PARALLEL_RELOAD_ANALYSIS.md`](PARALLEL_RELOAD_ANALYSIS.md) — Static feasibility analysis of `TagManager` / `DataMapLoader` parallel reload (Wave 14)
- [`M34_BYTECODE_AUDIT.md`](M34_BYTECODE_AUDIT.md) — Wave 20 bytecode audit of the M34 JEI allowlist; one added namespace (`modern_industrialization`) and fail-closed NO-GOs
- [`M34_BYTECODE_AUDIT_2.md`](M34_BYTECODE_AUDIT_2.md) — Wave 27 bytecode audit of additional M34 JEI allowlist candidates (`ironfurnaces`, `framedblocks`)
- [`REAL_DATA_SHAPES.md`](REAL_DATA_SHAPES.md) — Wave 28 real ATM10 corpus analysis for M46/M47/M48 data shapes (no divergences found)
- [`docs/handoff.md`](docs/handoff.md) — Early-phase (M1–M26) module specs, build notes, and Phase 4 checklist
- [`docs/investigation.md`](docs/investigation.md) — Phase 1 bytecode investigation of the initial target classes
- [`docs/load_profile.md`](docs/load_profile.md) — Phase 4 load-time analysis
