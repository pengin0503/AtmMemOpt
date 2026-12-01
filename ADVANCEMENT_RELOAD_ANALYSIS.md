# ServerAdvancementManager parallel-reload feasibility (Wave 18, analysis only)

**Status:** analysis only. No production code, config key, mixin, or version change is made
in this wave. The only code artifact is the behavior-capture test
`src/test/java/com/atmmemopt/opt/startup/AdvancementReloadBehaviorCaptureTest.java`, which
passes against unmodified vanilla `apply` behavior.

**Governing principle:** the game working properly outranks performance. Any change that can
silently drop, skip, corrupt, or stale legitimate advancement content is worse than no
optimization; every path below falls closed to exact vanilla behavior on any doubt.

---

## 0. Verdict summary

| Phase / work unit | Parallel today? | Verdict | One-line reason |
|---|---|---|---|
| `prepare` directory scan + per-file JSON read/Gson parse | **Yes, within a listener via M37** (default ON, ≥256 files); otherwise serial | **GO** (already implemented; no new advancement work) | Pure file I/O + parse into a local map; M37 replays in exact `listMatchingResources` order and preserves duplicate/error semantics. |
| `prepare` advancement codec decode / condition evaluation | No | **NO-GO** (general) / **conditional-GO** only for a condition-free subset, not recommended as the first step | Conditions need `TagManager` results and the injected `ConditionContext`; during prepare the result set is the previous reload's (or empty on first load), so moving decode here changes skip/error semantics. |
| `apply` per-entry decode `ICondition.getWithWithConditionsCodec(Advancement.CONDITIONAL_CODEC, …)` for condition-free entries | No (game thread) | **CONDITIONAL-GO** (recommended M47 design) | Decode is a read-only function of JSON + frozen registry ops; per-entry outcomes can be pre-decoded on workers in the apply window and replayed at the exact vanilla call site. Exact conditions in §4/V3. |
| `apply` decode including entries with `neoforge:conditions` | No | **CONDITIONAL-GO with extra conditions** (not recommended first) | Requires caller-warmed `ConditionContext`; custom `ICondition.test` is arbitrary mod code and cannot be proven pure/thread-safe. |
| `apply` `validate` (`ProblemReporter`, criteria walk, warnings) | No | **NO-GO for M47** (keep caller-side) | Read-only but log-order-sensitive and cheap relative to decode; parallelising it would complicate exact warning order. |
| `apply` `ImmutableMap.Builder` build + field assignment | No | **NO-GO** | Trivial work; it is the state-mutating path and must remain the single, ordered vanilla write. |
| `apply` `AdvancementTree.addAll` + `TreeNodePosition.run` | No | **NO-GO** | Root/task insertion order and identity-hash child iteration change display positions; `DisplayInfo` is mutated in place. |
| Listener order, context injection/reset, `missingTagAccessPolicy` flip, `updateRegistryTags` | No | **NO-GO** | Load-bearing for other mods (KubeJS/AlmostUnified/etc.); the Wave 14 analysis already rejected moving work across these boundaries. |

**Recommended outcome:** a narrowly scoped, opt-in (default **OFF**) M47 that pre-decodes only
condition-free advancements on the bounded shared worker pool *inside the apply window*, then
lets the unmodified vanilla `apply` loop perform every validation, log, `builder.put`, tree
build, and field write in the exact original order. NO-GO for prepare-phase decoding, for
parallel `validate`/tree/build, and for any listener-order or tag-binding change.

**Mapping the M46 pattern to this listener:** M46's "prepare-only" label describes where
`DataMapLoader`'s expensive decode lives (its prepare task). The transferable invariant is not
the phase name but: *workers run the exact vanilla decode body, the vanilla load remains the
only state-mutating path, replay is in the original order, and errors are identical.* For
`ServerAdvancementManager` that decode body executes in `apply` (`lambda$apply$0`), after
`TagManager.apply` and the earlier listener applies. Running it in `prepare` would move
condition evaluation across the tag/barrier boundary and is rejected in V2. M47 therefore
applies the M46 invariant at apply HEAD; it does **not** reimplement `apply`.

---

## 1. Measured context (why this is worth analysing, and how much is actually at stake)

From `docs/load_profile.md` §2-2 (ATM10 v8.6, server datapack reload, 22,412 ms / 136 listeners):

| Listener | total | prepare | apply |
|---|---:|---:|---:|
| `ServerAdvancementManager` | 3,738 ms | **2,736 ms** | **1,001 ms** |
| `DataMapLoader` (NeoForge) | 2,690 ms | 2,689 ms | 0 ms |
| `TagManager` | 1,515 ms | 1,514 ms | 0 ms |

`docs/v012-benchmark-and-next-research.md` §3 Priority B.5 lists
`ServerAdvancementManager` at **2,306 ms** in a different run and names it one of the
remaining top reload listeners. The two runs are not directly comparable, and the v012 note
explicitly says only `TagManager`/`DataMapLoader` get no benefit from M37 because they do not
go through `SimpleJsonResourceReloadListener`. `ServerAdvancementManager` *does* go through
that class, and M37 (`enableParallelJsonReload`, default **true**, minimum 256 files) already
parallelises its prepare-phase per-file read/Gson parse. Therefore:

- the **prepare** number in the older profile (2,736 ms) is largely already addressed by M37
  for large advancement directories;
- the **apply** number (1,001 ms) is the residual blocking work that this wave can safely
  target; the 2,306 ms headline must not be assumed to be all apply time;
- no per-step breakdown of the 1,001 ms apply exists. It contains codec decode, validation,
  `ImmutableMap` build, `AdvancementTree.addAll`, and `TreeNodePosition.run`. The design's
  ceiling is the whole apply time; the realistic gain is smaller and must be measured with M8c
  (`enableReloadProfiler`) or `ProfiledReloadInstance` before claiming a number.

**Practical ceiling:** even a perfect apply-phase parallelisation saves at most ~1 s of a
~24 s reload (~4%). This is not a headline optimization; it is only worth keeping if an
ON/OFF ATM10 run shows `failed=0 / skipped=0 / reordered=0` and a repeatable gain.

---

## 2. What the reload pipeline actually does today

### 2.1 Listener scheduling and ordering

`net.minecraft.server.ReloadableServerResources`:

- `loadResources(...)` runs `ReloadableServerRegistries.reload(...)` first (dynamic registries
  populated and frozen), then constructs the resources and gets
  `listeners() = [tagManager, recipes, functionLibrary, advancements]`
  (`ReloadableServerResources.java:76-78`); NeoForge/mod listeners from
  `EventHooks.onResourceReload(...)` are **appended after** that list.
- Every `ContextAwareReloadListener` gets
  `injectContext(reloadableserverresources.context, reloadableserverresources.registryLookup)`
  before scheduling (`ReloadableServerResources.java:107-117`). The context is reset to
  `IContext.EMPTY` / `RegistryAccess.EMPTY` only after `done()` completes
  (`ReloadableServerResources.java:126-133`).
- `ConfigurableRegistryLookup.missingTagAccessPolicy` starts as **`CREATE_NEW`** and is
  flipped to **`FAIL`** in `whenComplete` after `done()`
  (`ReloadableServerResources.java:122-125`, `:155-195`).

`net.minecraft.server.packs.resources.SimpleReloadInstance` (`:58-93`):

- each listener's `reload(...)` is invoked immediately; its **prepare** work runs on the
  background executor (`supplyAsync` in `SimplePreparableReloadListener.reload`);
- `PreparationBarrier.wait()` waits for **all preparations** *and* the previous listener's
  future (`:63-72`), so **apply** runs on the game executor in strict listener order:
  `tagManager` → `recipes` → `functionLibrary` → `advancements` → mod listeners.

Consequences that matter here:

- `TagManager.apply` (which only assigns `this.results`) runs **before**
  `ServerAdvancementManager.apply`, so `ConditionContext.getAllTags(...)` can see the new
  `TagManager` results during advancement apply.
- `ReloadableServerResources.updateRegistryTags()` (bind tags into registries, rebuild caches,
  post `TagsUpdatedEvent`) runs **after all listeners finish**
  (`ReloadableServerResources.java:139-153`). Therefore registry tag lookups made by an
  advancement codec during apply still observe the previous reload's bound registry state,
  while `ConditionContext` observes the new `TagManager` results. That asymmetry is vanilla
  behavior and must be preserved byte-for-byte.

### 2.2 Prepare phase

`SimpleJsonResourceReloadListener.prepare` → `scanDirectory(...)`
(`SimpleJsonResourceReloadListener.java:28-51`):

- `FileToIdConverter.json(directory).listMatchingResources(resourceManager)` returns a
  `TreeMap` sorted by `ResourceLocation` (`MultiPackResourceManager.listResources` uses
  `new TreeMap<>()` at `:89-98`; `FallbackResourceManager.listResources` also returns a
  `TreeMap`).
- for each resource, open a reader, `GsonHelper.fromJson(..., JsonElement.class)`, put into the
  output `HashMap`; a duplicate id throws `IllegalStateException`; `IllegalArgumentException`,
  `IOException`, `JsonParseException` are logged as `Couldn't parse data file ...` and that
  file is skipped.
- `HashMap` iteration order (not the sorted listing order) is what `apply` later sees. M37
  preserves the exact insertion sequence, so the final `HashMap` contents/order match vanilla.

M37 (`ParallelJsonReloadHelper.scanDirectoryParallel`, wired by
`mixin/startup/SimpleJsonReloadMixin`) runs the same per-file open/parse body in 256-file
chunks on the shared self-expiring pool, then replays outcomes into the output map in exact
listing order, with the same duplicate throw and same per-file error log. It is default ON and
applies to the `advancement` directory like any other `SimpleJsonResourceReloadListener`.
**No advancement-specific prepare work remains to design.**

### 2.3 Apply phase (`ServerAdvancementManager.apply`, `:41-68`)

```java
RegistryOps<JsonElement> registryops = this.makeConditionalOps();
Builder<ResourceLocation, AdvancementHolder> builder = ImmutableMap.builder();
p_136034_.forEach((id, json) -> {
    try {
        Advancement advancement = ICondition.getWithWithConditionsCodec(
                Advancement.CONDITIONAL_CODEC, registryops, json).orElse(null);
        if (advancement == null) {
            LOGGER.debug("Skipping loading advancement {} as its conditions were not met", id);
            return;                                  // condition-false: debug-level skip, NOT an error
        }
        this.validate(id, advancement);              // warnings only; does not remove the entry
        builder.put(id, new AdvancementHolder(id, advancement));
    } catch (Exception exception) {
        LOGGER.error("Parsing error loading custom advancement {}: {}",
                id, exception.getMessage());         // per-entry error, logged and skipped
    }
});
this.advancements = builder.buildOrThrow();
AdvancementTree tree = new AdvancementTree();
tree.addAll(this.advancements.values());
for (AdvancementNode root : tree.roots()) {
    if (root.holder().value().display().isPresent()) {
        TreeNodePosition.run(root);                  // mutates DisplayInfo x/y in place
    }
}
this.tree = tree;
```

Step-by-step state read/write:

1. **`makeConditionalOps()`** builds a `ConditionalOps` over
   `registryLookup.createSerializationContext(JsonOps.INSTANCE)` and the injected condition
   context (`ContextAwareReloadListener.makeConditionalOps`). It is a fresh, immutable wrapper;
   both the listener's context and registry lookup are stable for the whole reload.
2. **Decode** via `ICondition.getWithWithConditionsCodec` (`ICondition.java:45-47`):
   `Advancement.CONDITIONAL_CODEC.parse(ops, json).promotePartial(m -> {}).getOrThrow(
   JsonParseException::new).map(WithConditions::carrier)`.
   - `Advancement.CONDITIONAL_CODEC` is
     `ConditionalOps.createConditionalCodecWithConditions(Advancement.CODEC)`
     (`Advancement.java:29-40`).
   - `ConditionalDecoder.decode` (`ConditionalOps.java:203-269`): if the input is not a map, or
     the map has **no `neoforge:conditions` key**, it forwards directly to
     `Advancement.CODEC` and returns `Optional.of(carrier)`; no `ICondition` is executed.
     If the key is present, it decodes the condition list, gets the `ICondition.IContext` from
     the ops, runs `conditions.stream().allMatch(c -> c.test(context))`, and returns
     `Optional.empty()` when any condition is false.
   - `Advancement.CODEC` itself is a `RecordCodecBuilder` over parent/display/rewards/criteria/
     requirements/telemetry, with `.validate(Advancement::validate)` (requirements exactly
     match criteria). It is a pure function of JSON + registry ops. The constructor uses
     `Map.copyOf` and `Component` creation; the resulting `Advancement` is a record whose
     `DisplayInfo` x/y fields are the only later-mutated state (by `TreeNodePosition`).
3. **`validate(id, advancement)`** (`ServerAdvancementManager.java:70-74`) creates a
   `ProblemReporter.Collector`, calls `Advancement.validate(reporter, registries.asGetterLookup())`
   (iterates `criteria` and each trigger instance's `validate`), and logs
   `Found validation problems in advancement ...` at WARN if any. It never throws for a normal
   validation problem and never removes the entry.
4. **`builder.put`** into a Guava `ImmutableMap.Builder`. Input keys are unique by `Map`
   contract, so `buildOrThrow()` normally cannot see a duplicate.
5. **Field write** `this.advancements = ...` happens **before** the tree is built. If tree
   building/positioning throws an `Error`, the manager is left with the new map and the old
   tree; any design must not move or duplicate this mutation.
6. **Tree build** (`AdvancementTree.java:55-94`): copies `advancements.values()` into an
   `ArrayList`, then repeatedly `removeIf(tryInsert)`. `tryInsert` only links a node when its
   parent is already in `nodes`; unresolved children stay in the list for the next pass. If a
   pass inserts nothing, it logs `Couldn't load advancements: ...` and breaks, leaving those
   holders **in the `advancements` map but absent from the tree**. `nodes` is an
   `Object2ObjectOpenHashMap`; `roots`/`tasks` are `ObjectLinkedOpenHashSet` (insertion order
   preserved). `AdvancementNode.children` is a `ReferenceOpenHashSet` (identity-hash order,
   not insertion order).
7. **Positioning**: for each root with a display, `TreeNodePosition.run` recursively walks
   children, computes x/y, and calls `DisplayInfo.setLocation(x, y)` in `finalizePosition`.
   The child iteration order comes from the `ReferenceOpenHashSet`, and the layout is
   order/identity-sensitive.

### 2.4 Interaction with recipes and functions

`RecipeManager.apply` and `ServerFunctionLibrary.apply` run before the advancement apply in the
same barrier chain, but the advancement decode/validate path does **not** read
`RecipeManager.byName`/`byType` or the function library. Advancement criteria that mention
recipes (`RecipeUnlockedTrigger`, `RecipeCraftedTrigger`) store only `ResourceLocation` keys in
their trigger instances; they are resolved against the recipe manager later at gameplay time,
not during reload decode. The only cross-listener state advancement decode observes is:

- the *frozen registries* (elements and the pre-reload bound tags) through `RegistryOps`;
- the injected `ConditionalOps`/`ConditionContext` (conditions only);
- the input JSON map.

This matters for phase selection: an apply-HEAD pre-decode sees exactly the same registry/tag
state as the vanilla decode because no intervening core listener mutates registries/tags (tag
binding is after all applies). A prepare-phase pre-decode would run before
`RecipeManager.apply`/`ServerFunctionLibrary.apply` and before any mod listener apply, so it
would additionally miss any mod side effect on registries/tags performed in those applies.

### 2.5 What is actually parallel today

| Work | Where | Parallel? |
|---|---|---|
| Listener prepares | background executor | yes, across listeners |
| `advancement` per-file JSON read/Gson parse | advancement prepare | yes, M37 (≥256 files), else serial |
| advancement `Advancement.CODEC` decode | advancement apply | **no** (game thread) |
| advancement validation / warnings | advancement apply | **no** |
| `ImmutableMap` build + field assign | advancement apply | **no** |
| `AdvancementTree.addAll` + display positioning | advancement apply | **no** |
| tag binding / `TagsUpdatedEvent` | after all applies | **no** |

The "parallel reload" headline is true only at listener granularity. Advancement decoding is
internally serial in apply.

---

## 3. Shared-state and semantic hazards (why not everything is parallelisable)

1. **Conditions need the new tag result set, which only exists after `TagManager.apply`.**
   `ConditionContext` (`ConditionContext.java:20-38`) lazily initialises `loadedTags` from
   `tagManager.getResult()` and throws `IllegalStateException("Tags have not been loaded yet.")`
   if the result list is empty. During **prepare**, `TagManager.apply` has not run: the first
   reload sees the empty list (throw), later reloads see the *previous* reload's tags (stale
   skip decisions). During **apply**, `TagManager.apply` has run, so conditions see the new
   results (modulo NeoForge's known "do not clear loadedTags after reload" TODO). Moving decode
   to prepare would therefore change condition results and error/skip semantics. This is the
   primary NO-GO reason for prepare-phase decoding.
   - `ConditionContext.getAllTags` is also not thread-safe on its first call (non-volatile
     `loadedTags`, unsynchronised check). M32 warms it on the calling thread before submitting
     workers; any full-condition parallel design would have to do the same.
2. **Custom `ICondition` implementations are arbitrary mod code.** A condition is a
   `ICondition` decoded from JSON; `test(context)` may read arbitrary state or have side
   effects. There is no contract that it is pure or thread-safe. Running it on a worker changes
   the thread and can race with other mods. Excluding condition-bearing advances from the
   parallel path avoids this class of risk entirely; condition-free entries never execute an
   `ICondition`.
2b. **Modded criterion/data-component codecs are also arbitrary mod code.** Condition-free
   only removes `ICondition.test`; it does not remove `Criterion.CODEC`'s dispatch to a
   registered trigger's `codec()`, nor `DisplayInfo`'s `ItemStack`/data-component codecs.
   `AtmMemOpt`'s M32/M46 already run modded recipe codecs on workers, so M47's codec-purity
   assumption is consistent with the shipped precedent, but it is an assumption, not a proof.
   If a pack is known to contain a thread-hostile criterion/component codec, keep the flag OFF
   or narrow eligibility to an explicit `minecraft:` trigger allowlist (cheap to read from the
   JSON `criteria[*].trigger` fields) and log the excluded count.
3. **Registry state and tag creation.** Registries are frozen before listeners start, so
   ordinary element lookups are read-only. NeoForge's `asTagAddingLookup` path can
   `getOrCreateTag(...)`; `MappedRegistry.getOrCreateTag` synchronises on `tagAdditionLock` and
   publishes a fresh copy-on-write `tags` map (`MappedRegistry.java:293-311`), so concurrent
   creation is safe, but it is still a side effect. In vanilla it happens on the game thread;
   in any parallel decode it can happen on workers. The effect is equivalent for successfully
   replayed entries; a discarded worker result may create a tag earlier than vanilla would.
   This is acceptable only because tag creation is idempotent and synchronised, but the design
   must keep a fallback and must not touch `updateRegistryTags`/`bindTags`.
4. **Map iteration order is the contract.** `apply` iterates the prepared `HashMap` via
   `forEach`; the `ImmutableMap` insertion order, `getAllAdvancements()` order, and tree root
   insertion order all follow that iteration. A parallel implementation must not rebuild or
   sort the map. The M47 design instead leaves `apply`'s loop untouched and only substitutes
   per-entry decode results; order is therefore preserved by construction.
5. **Error/skip semantics are asymmetric.** Condition-false is a `LOGGER.debug` skip and is
   *not* an error; a decode/validate failure is `LOGGER.error("Parsing error ...: {}", message)`
   and skips only that entry; a fatal `Error` is not caught and aborts the reload. A worker
   must return the same `Optional.empty`/throwable distinction, must not convert `Error` into a
   skip, and must not swallow a per-entry exception. The replay wrapper must throw the cached
   `RuntimeException`/`Error` at the exact call site inside the vanilla `try/catch`.
6. **Field mutation happens before tree building.** `advancements` is assigned before
   `AdvancementTree.addAll`; a tree failure leaves inconsistent state. Pre-computation must not
   move either assignment, and must not publish a partially built map.
7. **Tree/display order is identity-sensitive.** `AdvancementTree` root/task sets preserve
   insertion order; `AdvancementNode.children` is a reference hash set; `TreeNodePosition`
   mutates `DisplayInfo` in place. Any parallel tree construction would change child iteration
   and therefore x/y positions. This is a correctness/visual-contract NO-GO, not just a
   determinism preference.
8. **Executor contention.** Listener prepares already use the reload background executor. The
   project's M37/M46 pattern uses the shared bounded pool `AtmMemOptWorkers` (2–8 daemon
   threads, 10 s self-expiry) with 256-item chunks. M47 must do the same; it must not create a
   new pool or submit one task per advancement. At apply time other listeners' prepares are
   done, so contention is lower than during prepare, but the pool may still be shared with
   other late work.
9. **Other mods observe the advancement loop.** Mods inject at `ServerAdvancementManager.apply`
   HEAD/TAIL and may mutate the input map or registries. M32 deliberately runs at priority
   2000 and verifies input identity before reusing a predecoded value. M47 must run after
   other HEAD injectors and must verify per-entry identity (or fall back to live decode).

---

## 4. Phase-by-phase verdicts with evidence

### V1 — Prepare: per-file JSON read/Gson parse — **GO (already done by M37)**

Evidence:
- `SimpleJsonResourceReloadListener.scanDirectory` (`:34-51`) only reads `ResourceManager` and
  writes the local `Map`; no game state.
- M37 replays in exact listing order, throws the same duplicate-id exception, logs the same
  per-file error, and falls back on interruption (`ParallelJsonReloadHelper.java`).
- Config default `enableParallelJsonReload=true`, min files 256 (`AtmMemOptConfig.java:582-588`).

Conditions/limits: the directory must have ≥256 files for M37 to engage; smaller packs simply
stay sequential. No advancement-specific change is warranted; lowering the threshold would
affect every JSON listener and needs its own measurement.

### V2 — Prepare: advancement codec decode / condition evaluation — **NO-GO (general)**

Evidence:
- `ConditionalDecoder.decode` executes `ICondition.test(context)` when
  `neoforge:conditions` is present; `ConditionContext.getAllTags` needs
  `TagManager.getResult()`, which is assigned only in `TagManager.apply`
  (`TagManager.java:44-60`) after all preparations complete.
- During prepare, the result is empty on first load (`IllegalStateException`) or stale from the
  previous reload; on a later reload the skip decision can differ from the vanilla apply.
- `prepare` runs concurrently with other listeners' prepares; registry/tag state is not yet in
  its post-barrier state. Moving decode there also moves registry tag creation and any custom
  condition side effect to a different phase/thread.
- The prepared map is handed from a background thread to the game thread; a handoff cache
  keyed by map/JSON identity is possible, but it adds a stale-cache failure mode for no
  correctness gain over apply-window decode.

A **condition-free-only** prepare pre-decode is *conditionally* possible (no `ICondition` runs,
and registry tag state is the same pre-reload state in prepare and apply), but it still
requires a cross-phase handoff, runs concurrently with arbitrary other prepares, and would
have to prove that no other prepare mutates registry state. It is not recommended as the first
implementation; the apply-window variant achieves the same CPU work without the handoff.

### V3 — Apply: per-entry decode for condition-free entries — **CONDITIONAL-GO (recommended)**

Evidence for safety:
- `apply` is on the game thread after `TagManager.apply` and the earlier listener applies;
  the input map and listener context/registry lookup are stable for the rest of the method.
- For non-map JSON or an object without `neoforge:conditions`, `ConditionalDecoder` forwards
  directly to `Advancement.CODEC` and never touches `ICondition`/`ConditionContext`
  (`ConditionalOps.java:213-217`). Decode is a pure function of the JSON and the frozen
  registry ops.
- `Advancement.CODEC` is a record codec; errors are per-entry `DataResult`/`JsonParseException`;
  the only shared mutable state touched is the synchronised tag-creation path in
  `MappedRegistry` (safe, idempotent).
- M32 (`RecipeManagerMixin`) and M46 (`DataMapPreparseHelper`) already establish the pattern:
  caller-thread setup, bounded chunked workers running the exact decode body, per-input error
  capture, exact identity check, sequential replay, hard fallback to stock on any doubt.

Exact conditions (all mandatory):
1. Config flag **default OFF**; the mixin is gated off entirely when false (no class
   transformation / no code path).
2. Only entries whose JSON is **not a `JsonObject` with a `neoforge:conditions` member** are
   eligible. All condition-bearing entries are decoded by the unmodified vanilla loop.
3. Pre-decode runs at **`ServerAdvancementManager.apply` HEAD**, after any other mod's HEAD
   mutation (mixin priority 2000, same as M32), and *only* in that window. It never runs in
   `prepare`, never after the vanilla loop starts, and never after `done()`.
4. Workers run the **exact vanilla body**
   `ICondition.getWithWithConditionsCodec(Advancement.CONDITIONAL_CODEC, ops, json)`,
   producing an `Optional<Advancement>` or the exact `Throwable`; no worker calls `validate`,
   no worker writes `builder`/`advancements`/`tree`/registries.
5. The per-entry outcome is keyed by the **JSON element identity** (and the id/order is
   irrelevant because the vanilla loop drives replay). If the same `JsonElement` instance
   appears for more than one entry, those entries are ineligible (fail closed) to avoid
   ambiguous replay.
6. Replay verifies `codec == Advancement.CONDITIONAL_CODEC` **and** the `JsonElement` identity
   still matches; on any mismatch, missing outcome, interrupted worker, `ExecutionException`,
   or captured `Error`, the wrapper calls the original vanilla helper for that entry (or the
   whole session is discarded) — never a partial/synthesised result.
7. The vanilla loop remains the only writer. `validate`, `builder.put`, `buildOrThrow`,
   `advancements = ...`, `tree.addAll`, `TreeNodePosition.run`, and `tree = ...` are untouched.
8. In the normal path all worker futures are joined before the vanilla loop starts, so no
   worker survives into `done()`/the `CREATE_NEW → FAIL` flip. On caller interruption, abandon
   the session, cancel queued (not yet started) chunks with `cancel(false)` (M46 precedent),
   do not interrupt running chunks, never replay their results, restore the caller's interrupt
   flag after the fallback work, and let vanilla decode sequentially. A running chunk is
   read-only and may finish on its own, but it can never mutate `builder`/`advancements`/`tree`.
9. No cross-reload cache. Decoded `Advancement` objects contain a mutable `DisplayInfo`; reusing
   them across reloads would also risk stale conditions/tags/registry state. Per-apply only.
10. Diagnostics: one log line at apply RETURN with `inputs`, `eligible`, `conditionBearing`,
    `predecoded`, `errors`, `replayed`, `liveFallbacks`, `hookCalls`; if `hookCalls == 0` while
    enabled, log that the mixin target was not found (silent no-op detection).
11. The M32/M46 codec-purity contract applies: every codec reachable from `Advancement.CODEC`
    (including modded criterion and data-component codecs) is assumed read-only/thread-safe.
    This is an assumption, not a proof; if a pack is known to violate it, keep the flag OFF or
    narrow eligibility to `minecraft:` trigger namespaces and record the excluded count. The
    first implementation should start with the narrow allowlist if the ON/OFF parity run shows
    any nondeterminism.

### V4 — Apply: decode including condition-bearing entries — **CONDITIONAL-GO, not recommended first**

This would warm `ConditionContext.getAllTags(Registries.ITEM)` on the caller (one call
initialises the whole tag map; M32 precedent), then evaluate conditions on workers. It is
technically feasible, but `ICondition.test` is arbitrary mod code; there is no enforceable
purity/thread-safety contract, and a condition that mutates state or depends on the calling
thread would change behavior. Because the majority of ATM10 advancements that actually carry
conditions are a minority of entries, the extra risk buys little. Treat it as a possible
second step only after a dedicated parity run and a review of every condition type in the pack.

### V5 — Apply: parallel `validate` — **NO-GO for M47**

`validate` is read-only with respect to advancement content, but it emits ordered WARN lines
and uses `ProblemReporter.Collector` per entry. Parallelising it would require ordered warning
replay and adds complexity for a small share of the 1,001 ms. Keep it caller-side; it also
ensures any exception from a trigger's `validate` is thrown at the same point and caught by the
same vanilla `catch (Exception)`.

### V6 — Apply: parallel `builder`/field assignment — **NO-GO**

`ImmutableMap.Builder` is not thread-safe, the input map iteration order defines the loaded
order, and `this.advancements`/`this.tree` are the only state-mutating writes. They must stay
on the caller in the exact vanilla order. There is no meaningful time to save.

### V7 — Apply: parallel `AdvancementTree.addAll`/`TreeNodePosition` — **NO-GO**

Evidence:
- `AdvancementTree.addAll` uses a repeated `removeIf(tryInsert)` over an `ArrayList` and
  preserves root/task insertion through `ObjectLinkedOpenHashSet`
  (`AdvancementTree.java:55-94`).
- `AdvancementNode.children` is a `ReferenceOpenHashSet`; child iteration order is identity
  hash order (`AdvancementNode.java:17`).
- `TreeNodePosition` mutates `DisplayInfo` in place and its layout depends on child order
  (`TreeNodePosition.java`, `finalizePosition`).
Parallel construction would change node identity/insertion and therefore x/y positions; this
breaks the visual contract and is exactly the kind of silent content change the governing
principle forbids.

### V8 — Listener order / context / tag binding — **NO-GO**

The Wave 14 analysis already established that listener order is load-bearing (KubeJS,
AlmostUnified, Cucumber, EnderIO, etc.) and that `updateRegistryTags`/`bindTags` must stay
after all listeners. Nothing in this audit changes that. In particular, do not move
advancement apply earlier to overlap with `TagManager.apply`, and do not move
`updateRegistryTags` before advancement apply; both change condition/tag semantics.

---

## 5. M47 design (if a future wave implements it)

**Module:** M47 — `ServerAdvancementManager` apply-window pre-decode (default **OFF**).
**Scope:** no version bump, no behavior change when OFF, no new user-facing flag except the
single opt-in flag when the implementation wave lands.

### 5.1 Config / gating

- `enableAdvancementPredecode` (`BooleanValue`, default `false`), early-read in
  `AtmMemOptMixinPlugin` so a restart is required; when false the mixin is not applied at all.
- Internal constants: `CHUNK_SIZE = 256` (matches M37/M46), `MIN_ENTRIES = 64` (below this,
  the caller runs the exact vanilla loop; the overhead is not worth it).
- No sub-flags. Do not add "include conditions" in the first implementation.

### 5.2 Hook placement (bytecode evidence)

`javap -c -p net.minecraft.server.ServerAdvancementManager` for 1.21.1/NeoForge 21.1.266 shows:

- `apply` calls `makeConditionalOps()` once, builds an `ImmutableMap.Builder`, and calls
  `Map.forEach` with a synthetic `lambda$apply$0(RegistryOps, ImmutableMap$Builder,
  ResourceLocation, JsonElement)`.
- `lambda$apply$0` contains the call to
  `ICondition.getWithWithConditionsCodec(Codec, DynamicOps, Object):Optional`, followed by
  `Optional.orElse(null)`, `validate`, and `builder.put`.
  The exact Mixin target (one line, whitespace is not allowed in a target string) is:

  ```text
  Lnet/neoforged/neoforge/common/conditions/ICondition;getWithWithConditionsCodec(Lcom/mojang/serialization/Codec;Lcom/mojang/serialization/DynamicOps;Ljava/lang/Object;)Ljava/util/Optional;
  ```

Therefore the replay hook must target **`lambda$apply$0`**, not `apply` (unlike M32, where the
compiled `RecipeManager.apply` contains the `Codec.parse` call directly and can be wrapped in
place). Design:

- `@Mixin(value = ServerAdvancementManager.class, priority = 2000)`
  `startup.AdvancementPredecodeMixin`.
- The `lambda$apply$0` target is synthetic and therefore an implementation detail of the
  pinned Minecraft artifact. `require = 0` plus the `hookCalls` diagnostic makes a future
  rename a logged no-op (vanilla stays in charge), never a crash.
- `@Inject(method = "apply", at = @At("HEAD"))`:
  clear any stale session; if config off / `input.size() < MIN_ENTRIES` return; build the
  session (below); store it in a `@Unique static ThreadLocal<AdvancementPredecodeSession>`.
- `@WrapOperation(method = "lambda$apply$0", at = @At(value = "INVOKE",
  target = "Lnet/neoforged/neoforge/common/conditions/ICondition;getWithWithConditionsCodec(Lcom/mojang/serialization/Codec;Lcom/mojang/serialization/DynamicOps;Ljava/lang/Object;)Ljava/util/Optional;"))`:
  look up the session; verify `codec == Advancement.CONDITIONAL_CODEC` and `elements`
  identity; return the cached `Optional` or rethrow the cached `RuntimeException`/`Error`;
  otherwise `original.call(...)`.
- `@Inject(method = "apply", at = @At("RETURN"))`: clear the ThreadLocal, log diagnostics.
  On an uncaught `Error` the ThreadLocal is cleared at the next HEAD (M32 precedent) and the
  session is never consulted again because each apply has a fresh session.
- `require = 0` on the lambda hook with the `hookCalls` diagnostic: if a future Minecraft
  recompile renames the synthetic lambda, the feature becomes a no-op and logs it; it must
  never crash the game. (The name is version-pinned; the pinned 1.21.1 artifact is verified by
  javap.)

An alternative that avoids the synthetic method name is a small mixin on NeoForge's
`ICondition` static method, gated by the same ThreadLocal. It should be evaluated in Wave 19
only if the lambda target proves unstable; interface-static injection carries its own risk.

### 5.3 Session creation (caller thread, before the vanilla loop)

1. `ConditionalOps<JsonElement> ops = ((ContextAwareReloadListenerInvoker)(Object)this)
   .atmmemopt$makeConditionalOps();` — reuse the existing M32 accessor; this is the same
   `registryLookup`/context state vanilla will use. (Alternatively capture vanilla's own ops by
   wrapping the `makeConditionalOps()` call; not required for correctness because two
   `ConditionalOps` instances over the same stable lookup/context are equivalent, as M32
   relies on.)
2. Iterate `input.forEach` once in the exact map order. For each `(id, json)`:
   - if `json` is a `JsonObject` and has `ConditionalOps.DEFAULT_CONDITIONS_KEY`
     (`"neoforge:conditions"`), mark it condition-bearing and ineligible;
   - if `json` identity was already seen, mark the duplicate entries ineligible;
   - otherwise add an `Input(id, json, () -> ICondition.getWithWithConditionsCodec(
     Advancement.CONDITIONAL_CODEC, ops, json))`.
3. Submit `MIN_ENTRIES`-checked `Input` chunks (256) to `AtmMemOptWorkers.getPool()`. Each
   chunk runs the exact parser and stores `Outcome(Optional<Advancement>, Throwable)` in an
   index-aligned array; a worker interrupted mid-chunk fills the rest with an interruption
   marker. `ExecutionException`/rejected chunk/interruption → discard session and let the
   vanilla loop run (no replay).
4. Join every future before returning from HEAD. If any outcome is an `Error`, discard the
   session (fail closed to vanilla) rather than replaying a possibly transient JVM error.
5. Publish the session into the ThreadLocal. The session stores:
   - `IdentityHashMap<JsonElement, Outcome<Advancement>>` for eligible entries;
   - `ConditionalOps<JsonElement> ops` (for diagnostics/equivalence checks);
   - counters (`eligible`, `conditionBearing`, `predecoded`, `errors`, `hookCalls`,
     `replayed`, `liveFallbacks`).

**Cache keying:** per-apply invocation only, keyed by `JsonElement` identity. No content hash,
no cross-reload map, no reuse of `Advancement` objects across reloads (mutable `DisplayInfo`,
stale tags/conditions). A stale session from an earlier apply is never consulted because the
ThreadLocal is overwritten at HEAD and the JSON identities differ.

### 5.4 Replay semantics

Inside `lambda$apply$0`'s `try`/`catch`, the wrapper:

- returns the predecoded `Optional<Advancement>` → vanilla's `orElse(null)` debug-skip and
  `validate`/`builder.put` run unchanged;
- rethrows the cached `RuntimeException` (e.g. `JsonParseException`) or `Error` exactly where
  the vanilla helper would have thrown → the vanilla `catch (Exception)` logs the same message
  and skips; an `Error` aborts exactly as before;
- wraps any non-runtime, non-error `Throwable` in a `RuntimeException` (codecs cannot throw
  checked exceptions);
- on a missing/mismatched outcome, calls `original.call(codec, ops, elements)` and increments
  `liveFallbacks`. This is the fail-closed path for mod-mutated maps, duplicate JSON
  identities, or a changed codec.

The vanilla loop's `builder` and field writes are not touched, so loaded order, count,
validation logs, tree roots/links, and display positioning are byte-for-byte the same.

### 5.5 Diagnostics / parity plan

- Log one `[AtmMemOpt] M47 advancement predecode: inputs=... eligible=... conditionBearing=...
  predecoded=... errors=... replayed=... liveFallbacks=... hookCalls=...` at apply RETURN.
- ON/OFF ATM10 parity (before any default change): compare `Loaded N advancements` count,
  `getAllAdvancements()` id list, tree root/task counts, validation WARN lines, and the M8c
  per-listener apply ms over several reloads and world re-entries. Require
  `liveFallbacks=0`, `hookCalls>0`, and identical content fingerprints.
- Measure the actual decode share of the 1,001 ms apply with M8c before claiming a gain. If
  tree/positioning dominates, M47's benefit is small and should stay OFF.

### 5.6 Explicitly out of scope

- No prepare-phase decode/handoff cache.
- No parallel `validate`, `AdvancementTree`, or `TreeNodePosition`.
- No listener-order, context-injection, or tag-binding change.
- No cross-reload advancement cache.
- No production mixin/config/version change in Wave 18.

---

## 6. Regression net added in this wave

`src/test/java/com/atmmemopt/opt/startup/AdvancementReloadBehaviorCaptureTest.java` (6 tests)
calls the real `ServerAdvancementManager.apply` via reflection with a `LinkedHashMap` whose
iteration order is known, and locks:

1. **Count + order**: valid entries load and `getAllAdvancements()` follows the input map
   iteration order.
2. **Fail-soft errors**: missing `criteria`, unknown trigger, invalid requirement set,
   `JsonNull`, and a JSON array are logged/skipped individually and never abort the reload.
3. **Condition skip**: a `neoforge:false` condition omits that entry without aborting and
   without reordering the survivors.
4. **Non-alphabetical order**: a reverse-alphabetical input map loads in that exact order (no
   sort/hash re-merge).
5. **Tree links**: a child listed before its parent still links to the parent; root order
   follows input order; children are attached.
6. **Orphan tree semantics**: an advancement whose parent never resolves stays in
   `getAllAdvancements()` but is absent from the tree.

**Harness note:** plain JUnit has no `en_us.json` on the classpath, so full
`Bootstrap.bootStrap()` fails in `CreativeModeTabs.validate → Language.loadDefault`. The test
flips the same `Bootstrap.isBootstrapped` guard used by existing tests
(`DataComponentPatchOptHelperTest`, `PropertyInterningTransparencyTest`, …), initialises
`BuiltInRegistries.TRIGGER_TYPES`, and registers the built-in `neoforge:false` condition that
`NeoForgeMod` normally adds. This is test setup only. The harness intentionally does not call
`BuiltInRegistries.bootStrap()`, so the registries remain unfrozen after seeding; the test only
reads them, and freezing guards writes, so this does not change the captured
count/order/error contract. The test also intentionally does not exercise display positioning
(no display icon; `DisplayInfo`/`TreeNodePosition` is out of scope and is rejected for
parallelisation anyway) and does not spin a live ATM10 server. It passes on unmodified vanilla
behavior.

Run it with the project's sandbox-safe command:

```bash
JAVA_HOME=~/tools/jdk21 GRADLE_USER_HOME=$PWD/.gradle-home \
JAVA_TOOL_OPTIONS=-Djava.net.preferIPv4Stack=true \
./gradlew test --tests 'com.atmmemopt.opt.startup.AdvancementReloadBehaviorCaptureTest'
```

---

## 7. Conclusion / recommendation for the next wave

**Recommended verdict:** **CONDITIONAL GO** for M47, a default-OFF apply-window pre-decode of
**condition-free** advancements, with the exact conditions in §4/V3 and the design in §5.
**NO-GO** for prepare-phase decode, condition-bearing decode in the first implementation,
parallel `validate`/tree/build/field writes, and any listener-order or tag-binding change.

**Smallest safe first step (not implemented in Wave 18):** land the helper/session + mixin
behind `enableAdvancementPredecode=false`; add unit tests for the chunk/identity/fallback
contract; run the ON/OFF ATM10 parity and an M8c timing comparison. Keep the flag OFF unless
the parity is clean and the measured apply-time gain is repeatable. The governing principle
means a ~0.3–0.8 s best-case saving is not worth any silent content divergence.

---

## Appendix — source paths examined

Minecraft/NeoForge (extracted under `.wave18-src/`, plus the NeoForge sources jar):
`net/minecraft/server/ServerAdvancementManager.java`,
`net/minecraft/server/packs/resources/SimpleJsonResourceReloadListener.java`,
`SimplePreparableReloadListener.java`, `SimpleReloadInstance.java`,
`ProfiledReloadInstance.java`, `MultiPackResourceManager.java`,
`FallbackResourceManager.java`,
`net/minecraft/server/ReloadableServerResources.java`,
`net/minecraft/advancements/Advancement.java`, `AdvancementTree.java`,
`AdvancementNode.java`, `TreeNodePosition.java`, `Criterion.java`, `CriteriaTriggers.java`,
`AdvancementRequirements.java`, `AdvancementHolder.java`,
`net/neoforged/neoforge/common/conditions/ICondition.java`, `ConditionalOps.java`,
`ConditionContext.java`, `FalseCondition.java`, `TagEmptyCondition.java`,
`ItemExistsCondition.java`, `net/neoforged/neoforge/resource/ContextAwareReloadListener.java`,
`net/minecraft/core/MappedRegistry.java`, `net/minecraft/tags/TagManager.java`.

This repo: `docs/v012-benchmark-and-next-research.md` §3 Priority B.5,
`docs/load_profile.md` §2-2, `PARALLEL_RELOAD_ANALYSIS.md`,
`src/main/java/com/atmmemopt/opt/startup/ParallelJsonReloadHelper.java`,
`src/main/java/com/atmmemopt/opt/startup/DataMapPreparseHelper.java`,
`DataMapPreparseSession.java`,
`src/main/java/com/atmmemopt/mixin/recipe/RecipeManagerMixin.java`,
`ContextAwareReloadListenerInvoker.java`,
`src/main/java/com/atmmemopt/mixin/startup/SimpleJsonReloadMixin.java`,
`src/main/java/com/atmmemopt/opt/startup/ReloadProfiler.java`,
`src/main/java/com/atmmemopt/opt/concurrent/AtmMemOptWorkers.java`,
`src/main/java/com/atmmemopt/config/AtmMemOptConfig.java`.
