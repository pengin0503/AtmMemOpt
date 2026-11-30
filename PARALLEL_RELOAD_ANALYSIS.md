# TagManager / DataMapLoader parallel-reload feasibility (Wave 14, analysis only)

**Status:** analysis only — no code is implemented in this wave.

**Evidence base (static, no runtime experiments):**
- Decompiled/patched sources for Minecraft 1.21.1 + NeoForge 21.1.266 from the Gradle cache:
  `~/.gradle/caches/neoformruntime/intermediate_results/sourcesAndCompiledWithNeoForge_6d2b6a97250fcb4fcf343652f3c50c340f678ccd_output.jar`
  and `~/.gradle/caches/modules-2/files-2.1/net.neoforged/neoforge/21.1.266/.../neoforge-21.1.266-sources.jar`.
  Classes read: `net.minecraft.tags.TagManager`, `TagLoader`, `net.minecraft.server.ReloadableServerResources`,
  `net.minecraft.server.packs.resources.SimpleReloadInstance`,
  `net.neoforged.neoforge.registries.DataMapLoader`, `net.neoforged.neoforge.registries.BaseMappedRegistry`,
  `net.minecraft.core.MappedRegistry`, `net.neoforged.neoforge.common.conditions.ConditionContext`,
  `net.neoforged.neoforge.resource.ContextAwareReloadListener`, `net.neoforged.neoforge.common.DataMapHooks`,
  `net.neoforged.neoforge.common.EventHooks`/`NeoForgeEventHandler`.
- This repo: `docs/v012-benchmark-and-next-research.md` (Priority B items 4–5 and the measured
  reload numbers), `src/main/java/com/atmmemopt/mixin/recipe/RecipeManagerMixin.java` (the M32
  non-cancelling pre-decode template), `src/main/java/com/atmmemopt/mixin/startup/SimpleReloadInstanceMixin.java`
  (M8c observer), `src/main/java/com/atmmemopt/opt/startup/ParallelJsonReloadHelper.java` (M37
  order-preserving chunked parse), `src/main/java/com/atmmemopt/opt/concurrent/AtmMemOptWorkers.java`.

---

## 0. Measured context (why this is worth analysing)

From `docs/v012-benchmark-and-next-research.md` §2.1 and §3 / Priority B.5, on ATM10 v8.6:
- Server datapack reload: **23,791 ms** across 136 listeners (`AuxRecipeManager apply=18,402 ms`).
- Client resource reload: 18,541 ms across 129 listeners.
- Top reload listeners: `DataMapLoader` **2,877 ms**, `TagManager` **2,724 ms**,
  `ServerAdvancementManager` 2,306 ms — with `prep` ≈ 100 % of the first two and neither going
  through `SimpleJsonResourceReloadListener`, so M37 gives them no benefit.
- Practical ceiling: even a perfect parallelization of both prepares saves at most ~5.5 s of a
  ~24 s reload; the dominant `RecipeManager.apply` is already covered by M32/M35.

---

## 1. What the reload pipeline actually does today

### 1.1 Listener scheduling (`SimpleReloadInstance`, `ReloadableServerResources`)
`ReloadableServerResources.loadResources` first runs `ReloadableServerRegistries.reload` (this is
where datapack-defined registries are populated and **frozen**), then constructs:
- a `ConfigurableRegistryLookup` whose `missingTagAccessPolicy` starts as **`CREATE_NEW`** and is
  flipped to **`FAIL`** when `SimpleReloadInstance.done()` completes;
- a `TagManager`, `RecipeManager`, `ServerAdvancementManager`, and a single
  `ConditionContext(tagManager)`;
- `listeners()` = `[tagManager, recipes, functionLibrary, advancements]`, then mod listeners from
  `EventHooks.onResourceReload`. NeoForge's own `NeoForgeEventHandler.onResourceReload` adds
  `LootModifierManager` and **`DataMapLoader`** here.
Every `ContextAwareReloadListener` gets `injectContext(context, registryLookup)` before scheduling;
after `done()` the contexts are reset to `IContext.EMPTY` / `RegistryAccess.EMPTY`.

`SimpleReloadInstance` starts **all** listeners' `reload(...)` immediately, so their `prepare`
stages run concurrently on the background executor. Each listener's `PreparationBarrier.wait()`
combines "all preparations finished" with **the previous listener's future**, so every `apply`
runs on the game executor in strict, deterministic listener order. `updateRegistryTags()`
(`tagManager.getResult()` -> `registry.bindTags(...)`, cache invalidation, `TagsUpdatedEvent`) runs
**after** all listeners finish.

### 1.2 `TagManager` (2,724 ms, prep-dominated)
`TagManager.reload` already submits **one `CompletableFuture.supplyAsync` per registry** on the
background executor (`createLoader` for every `RegistryAccess.RegistryEntry`). Each future calls
`TagLoader.loadAndBuild(resourceManager)`:
- `load(...)`: walks `FileToIdConverter.json(tagsDir).listMatchingResourceStacks(...)` in order and,
  per resource, opens a reader and parses JSON + `TagFile.CODEC`; pack override semantics are
  implemented by `list.clear()` on `tagfile.replace()`, then appending entries and removals with
  the pack id. All of this is sequential **within** one registry.
- `build(...)`: creates a mutable `HashMap` result plus a `TagEntry.Lookup` closure that reads it;
  feeds every tag into `DependencySorter` and resolves in dependency order via a callback that
  mutates the same map. It deliberately uses an insertion-ordered `LinkedHashSet` because
  "some tag consumers rely on this being the case" (NeoForge#256).

So the parallelism is *across registries*, not *within the large registry*. In ATM10 the item/block
tag directories dominate, so the single largest future governs the listener's duration.

### 1.3 `DataMapLoader` (2,877 ms, prep-dominated)
`DataMapLoader.reload` calls
`CompletableFuture.supplyAsync(() -> load(manager, profiler), backgroundExecutor)` — **one task for
all registries and all data maps**. Inside that one task:
- `makeConditionalOps()` builds `ConditionalOps` over the injected `ConditionContext`;
- for every registry, `FileToIdConverter.json("data_maps/" + getFolderLocation(...))` locates
  resource stacks, `RegistryManager.getDataMap(...)` resolves the attachment type, and
  `readData(ops, attachment, registryKey, resources)` parses each JSON and decodes it with
  `DataMapFile.codec(...).decode(ops, json)` — conditions are evaluated here, using the injected
  context and lookup;
- results accumulate in a `HashMap<registry, LoadResult>` whose inner `HashMap` is keyed by
  `DataMapType`.

`apply()` is a separate, sequential game-thread phase: for each registry it clears
`registry.dataMaps`, rebuilds each map with `buildDataMap` (an `IdentityHashMap`, a
`DataMapValueMerger`, and `resolve()` calling `registry.getTagOrEmpty(...)` / `getHolder(...)`),
posts `DataMapsUpdatedEvent`, and finally sets `results = null`.

### 1.4 M32/M34/M37 precedent
M32 (`RecipeManagerMixin`) never cancels vanilla apply: it pre-decodes on the calling thread with
a warmed condition context, substitutes per-input `DataResult`s through a `WrapOperation`, checks
input identity before reuse, rethrows exact decode errors, and falls back live on any divergence.
M34 chunks JEI pre-computation into 256-item tasks, keeps the sequential merge, and blocks failures.
M37 chunks JSON parsing into 256-file tasks and replays results in exact input order. Any proposal
below follows those same three invariants.

---

## 2. (a) Phases that are sequential today

| Phase | Parallel today? | Notes |
|---|---|---|
| Listener `prepare` (all listeners) | Yes, across listeners | `SimpleReloadInstance` schedules each `reload` on the background executor. |
| Listener `apply` (all listeners) | **No** | Strict chain via `PreparationBarrier.wait()` + previous listener future, on the game executor. Deterministic order is load-bearing for mods (KubeJS, AlmostUnified, Cucumber, EnderIO — see M32's priority-2000 comment). |
| `TagLoader.load` within one registry | **No** | Sequential resource-stack walk, JSON parse and `TagFile` decode; pack `replace`/append/remove order is significant. |
| `TagLoader.build` within one registry | **No** | DependencySorter + mutable result map + insertion-ordered `LinkedHashSet`. |
| `DataMapLoader.load` (all registries) | **No** | Exactly one `supplyAsync` task; all file locating/parsing/condition decoding is serial inside it. |
| `DataMapLoader.apply` | **No** | Game-thread clear/build/event loop per registry. |
| `updateRegistryTags()` / `bindTags` | **No** | Runs after all listeners; mutates registry tag maps and holder tag sets. |

Net: the "parallel reload" headline is true only at listener granularity. The two expensive
listeners in the v012 profile are internally serial in their prep, which is why the Priority B.5
note says M37 does not help them.

---

## 3. (b) Shared-mutable-state hazards

1. **Lazy tag init / `ConditionContext` (`getAllTags`).** `ConditionContext` holds one non-volatile,
   lazily initialized `IdentityHashMap loadedTags`; the first `getAllTags` call reads
   `tagManager.getResult()` and throws `IllegalStateException("Tags have not been loaded yet.")` if
   the field is still empty. `TagManager.results` itself is only assigned in
   `thenAcceptAsync(..., gameExecutor)` after the barrier. Two hazards: (i) a worker that evaluates
   conditions too early sees a different exception/result from the sequential path; (ii) concurrent
   first calls race on publication of `loadedTags`. M32 already handles (ii) by warming
   `getAllTags(Registries.ITEM)` on the calling thread before submitting workers
   (`RecipeManagerMixin` lines 249–260); the same warm-up (for every registry whose tags data maps
   can reference) is mandatory here. NeoForge's own TODO notes the context may leak and wants tag
   results invalidated after reload — do not retain it across reloads.

2. **Injected, mutable context fields.** `ContextAwareReloadListener.conditionContext` and
   `registryLookup` are plain fields injected before reload and reset to `EMPTY` after `done()`.
   Workers must be confined to the reload window; a late worker would silently evaluate conditions
   against an empty context.

3. **`missingTagAccessPolicy` flip.** `ConfigurableRegistryLookup` delegates tag lookups to
   `asTagAddingLookup()` while `CREATE_NEW` and to `asLookup()` after the flip to `FAIL`. Work that
   straddles `done()` can resolve missing tags differently. All pre-computation must finish before
   the barrier/`done()` and never be reused in a later reload.

4. **Registry freeze / tag binding order.** `ReloadableServerRegistries.reload` freezes dynamic
   registries before listeners start; `MappedRegistry.freeze()` binds unbound holders and marks the
   registry immutable (NeoForge also has an internal `unfreeze()` during datapack registry loading).
   `bindTags` mutates `this.tags`, each holder's tag set, and is guarded by `tagAdditionLock`.
   `DataMapLoader.buildDataMap` calls `registry.getTagOrEmpty(...)` and `getHolder(...)`; doing that
   on workers while tags are being bound, or before the freeze completes, changes which holders
   exist and therefore the data-map contents. `DataMapsUpdatedEvent` also triggers
   `DataMapHooks.onDataMapsUpdated`, which clears and rebuilds **static** maps
   (`INVERSE_OXIDIZABLES_DATAMAP_INTERNAL`, `INVERSE_WAXABLES_DATAMAP_INTERNAL`) and calls
   `BlockState.initCache()` — global mutable state that must stay on the game thread, once per
   registry, in vanilla order.

5. **Order-sensitive tag file semantics.** `TagLoader.load`'s `replace()` clears earlier entries,
   removals are appended with `required=false`, and `build` uses a `DependencySorter` over a shared
   map plus an insertion-ordered set whose order consumers rely on (NeoForge#256). Parallelizing
   the *build* stage would change tag iteration order and potentially recipe/ingredient matching.
   Parallelizing the *parse* stage is safe only if results are replayed into the exact same per-tag
   list in exact pack/file order.

6. **Other listeners' expectations.** M32's priority-2000 comment documents that other mods'
   HEAD hooks (BotanyPots, KubeJS, AlmostUnified, Cucumber, EnderIO, Deimos, Universal Sawmill)
   mutate the recipe/tag inputs before AtmMemOpt runs. Moving tag or data-map application earlier,
   later, or across threads changes what those hooks observe. Listener order and the barrier must
   remain untouched.

7. **Executor contention.** Listener prepares already use the reload background executor; adding
   more internal parallelism there competes with every other listener. Any new pool must be bounded
   (M34 uses ≤ 8 threads; M37 uses the self-expiring shared `AtmMemOptWorkers`) and measured, not
   assumed to help.

---

## 4. (c) Can an M32-style non-cancelling pre-computation design apply?

**In principle, yes — for the read-mostly `prepare` portions only.** The M32 pattern decomposes
cleanly:

1. **Caller-thread setup / warm-up.** Snapshot the exact input list (resource ids + stack order),
   compute any early config/fingerprint keys, and fully initialize shared lazy state on the caller
   before submitting anything — for data maps that means `makeConditionalOps()` plus a
   `ConditionContext.getAllTags(...)` warm-up for every registry that can be referenced.
2. **Chunked, read-only worker computation.** Parse/decode JSON into per-item immutable outcomes on
   bounded workers, tagged with input index and input identity; capture exceptions per item. No
   worker may write `TagManager.results`, `registry.dataMaps`, `registry.tags`, `ConditionContext`,
   or static caches. M34/M37's 256-item chunking keeps task counts low.
3. **Sequential, non-cancelling replay.** Back on the original thread, replay outcomes in the exact
   original order into the vanilla structures (honouring `replace` and removals), substituting only
   when the input identity still matches; on mismatch, exception, or any doubt, redo that item with
   the exact stock code path and rethrow the original error inside vanilla's own catch/log. Vanilla
   `reload`/`apply` continues to completion; diagnostics must report `redone`, `failed` and
   `droppedMerge=0` like M32/M34.

**Applicability by phase:**
- `DataMapLoader.readData` (JSON → `DataMapFile` decode) is the cleanest target: it is a pure
  function of `(ops, attachmentType, registryKey, resources)` once `ops` is warmed. Replay must
  rebuild the per-registry/per-attachment `LoadResult` in the original iteration order. The
  surrounding `load` (file locating) and all of `apply` stay sequential.
- `TagLoader.load`'s per-resource JSON/`TagFile` parse is also splittable by file, with replay in
  pack/file order. `TagLoader.build` should **stay sequential**: its dependency sort and
  insertion-ordered resolution are contractually order-sensitive. Parallelizing it would need a
  dependency-aware scheduler and would risk changing tag contents — a correctness-first no.
- No design may move work past the `PreparationBarrier.wait()` call, into `apply`, into
  `updateRegistryTags()`, or across the `CREATE_NEW -> FAIL` flip.

**Hard limits:** the v012 numbers cap the total upside at ~2.7–2.9 s per listener; `RecipeManager.apply`
(18.4 s) remains the dominant cost and is already addressed by M32/M35. Any net gain must be
measured against the extra worker pool and the barrier coordination.

---

## 5. (d) Recommendation and smallest safe first step

**Recommendation: CONDITIONAL GO** for a narrowly scoped, opt-in (**default OFF**) parallel
*pre-parse* of `DataMapLoader`'s JSON decode; **NO-GO** for TagManager's `build` stage, for any
`apply`-phase parallelism, for changing listener order, or for touching registry freeze/tag-binding
or `DataMapsUpdatedEvent`. The governing principle ("the game working properly outranks
performance") forbids trading deterministic tag/data-map contents for a few seconds.

**Smallest safe first step (not implemented here):**
1. Add a config flag, default **false**, plus a diagnostics/fingerprint flag following the existing
   M32/M33/M34 pattern.
2. Implement a helper that pre-parses `DataMapLoader.readData` JSON into ordered outcomes on the
   bounded shared worker pool, with: caller-thread `makeConditionalOps()` + full
   `ConditionContext.getAllTags` warm-up first; exact input-identity check before substitution;
   in-order reconstruction of each `LoadResult`; per-item exception capture with sequential rethrow;
   and immediate fallback to the stock sequential `load` for any unsupported registry/attachment,
   mismatch, interruption, or error.
3. Keep `reload`'s barrier, `apply()`, `updateRegistryTags()`, context injection/reset and listener
   order byte-for-byte unchanged. Never mutate shared state on workers.
4. Validate with an ON/OFF ATM10 parity run: identical registry/attachment/file counts, identical
   merged data-map fingerprints, `failed=0 / redone=0 / droppedMerge=0`, and no `DataMapsUpdatedEvent`
   ordering change. Only after parity is proven across reloads/world re-entry should a second step
   be considered: parallel *file parsing* (not `build`) in `TagLoader.load`, with the same
   in-order replay and the same default-off gate.

**Explicitly out of scope for this wave:** no mixins, no config keys, no defaults changes, and no
runtime behavior changes were made for this analysis.
