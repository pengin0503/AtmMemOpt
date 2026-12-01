# M34 bytecode audit — Wave 20 (`jeiParallelCategoryAllowlist` expansion)

Status: **one namespace added — `modern_industrialization`**. All other screened
candidates are NO-GO / not audited (fail closed). No version bump.

## 1. Scope and evidence base

Wave 14 audited the original 13 namespaces from in-repo evidence and reached a
zero-change outcome. This wave goes one level deeper: it inspects the actual ATM10
mod JARs (bytecode + CFR decompilation) for the largest remaining JEI registration
groups.

Evidence used:

| Evidence | Use |
|---|---|
| `docs/v012-benchmark-and-next-research.md` §3 Priority B item 4 | Target: 13 namespaces / 340,043 of 426,443 recipes; ~86,400 remaining; `create:jei_plugin` ceiling. |
| `verify-v012/latest-v012-on.log` (`Registering recipes:` lines and `M34 ... total=426443 categories=579 counts=[...]`) | Ranking by measured registration time and the truncated per-category counts prefix. |
| `instance-logs/modlist.txt` | Exact ATM10 mod versions and Modrinth file hashes (503 mods). |
| Modrinth `/version_file/{sha1}` downloads into `ref/jars/` (git-ignored) | Exact ATM10 JARs, including `Modern-Industrialization-2.5.12.jar`. |
| `jei-decomp/jei-1.21.1-neoforge-19.70.0.469` (JAR + sources) | JEI 19.70 `RecipeManagerInternal.addRecipes` / `IngredientSupplierHelper` worker path. |
| `javap -p -c`, CFR 0.152 | Field writes, static state, call graph on the M34 worker path. |

Ranking limitation (recorded assumption): the M34 status line prints only the first
64 of 579 category counts (`MAX_REPORTED_CATEGORIES = 64`), so the full per-namespace
recipe histogram cannot be reconstructed from the saved log. The ranking below uses
the measured `Registering recipes` plugin times for the same v0.1.2 run; that is a
strictly conservative proxy for work remaining after the 13 allowlisted namespaces.
The `/version_file` hash fetch is exact-version, not "latest".

Worker path in JEI 19.70 (`IngredientSupplierHelper.getIngredientSupplier`):
`category.isHandled(recipe)` → `category.setRecipe(builder, recipe, FocusGroup.EMPTY)`
→ M34 walks the built supplier and calls
`IIngredientHelper#getUid(typed, UidContext.Recipe)`. The merge into `RecipeMap`,
`RecipeTypeData` and `recipeCategoriesVisibleCache` always stays on the caller thread.
`getRegistryName` is **not** called on this worker path.

## 2. Candidate ranking (unparallelized plugin groups)

| Candidate | Measured recipe-registration time (v0.1.2) | Observed `addRecipes` calls | Verdict |
|---|---:|---:|---|
| `jei` (`jei:information`) | JEI-internal category, populated by every plugin (not one timed line) | one call **per info page** | **NO-GO** |
| `create_dragons_plus` | 656.1 ms | per-category list | **NO-GO** |
| `modern_industrialization` | **537.2 ms** | 52 (one or more full lists per category) | **ADD** |
| `domum_ornamentum` | 280.8 ms | per-category | not selected (smaller; no full audit this wave) |
| `sfm` | 245.8 ms | per-category | not selected (smaller; no full audit this wave) |
| `jei_mekanism_multiblocks` | 189.6 ms | per-category | not selected (smaller) |
| `ironfurnaces` | 166.7 ms | per-category | not selected (smaller) |
| `framedblocks` | 165.1 ms | per-category | not selected (smaller) |
| `productivebees` | 141.4 ms | per-category | NO ADD (exact ATM10 JAR not obtainable from the pinned hash) |
| `justenoughbreeding` | not separately logged (all singleton calls) | 151 singleton calls | **NO-GO** |
| `pneumaticcraft` | 39.35 ms | per-category | **NO-GO** |
| `neovitae` | 49.73 ms | per-category | **NO-GO** |
| `oritech` | 22.52 ms | per-category | NO ADD (smaller + residual unproven state) |
| `minecolonies` | not separately logged | per-category | NO ADD (exact ATM10 JAR not obtainable) |

The saved `counts=[...]` prefix contains single categories with `22121` and `48356`
merged recipes, so large individual groups definitely remain. The status line truncates
at 64 of 579 categories, so the exact per-namespace split cannot be recovered from the
log; the table above therefore ranks by measured plugin time. The `jei:information`
category is large by construction (one info page per ingredient), but its registration
shape makes it a poor M34 target (see §3.1).

## 3. Candidate verdicts and exact evidence

### 3.1 `jei` — NO-GO

`jei:information` is the only JEI-namespace recipe type (`RecipeTypes.INFORMATION`,
`mezz.jei.api.constants.RecipeTypes`). `RecipeRegistration.addIngredientInfo` (JEI
19.70.0.469) implements it as:

```java
addRecipes(RecipeTypes.INFORMATION, List.of(recipe));
```

i.e. **one `addRecipes` call per info page** (the info category is populated by every
mod plugin). M34's `precompute` chunks per call, so on this namespace every call becomes
one 1-item task/Future — the exact ~342k-Future regression the `CHUNK_SIZE = 256`
chunking was introduced to avoid. The information category therefore gets no batching
benefit and is exposed to per-call pool latency. Safety evidence is not the blocker
(`IngredientInfoRecipe` is immutable and the category keeps no state), but adding this
namespace cannot be justified as a safe *optimization*; it is left sequential.

### 3.2 `create_dragons_plus` — NO-GO

Exact ATM10 JAR: `CreateDragonsPlus-1.11.9.jar` (Modrinth hash `67ffcb61…`).

- `CDPJeiPlugin` keeps a mutable instance `List<CreateRecipeCategory<?>> categories`,
  cleared/rebuilt in `registerCategories`; category recipes are built in plugin-side
  `getAllRecipes()` **before** `addRecipes` (the documented `create:jei_plugin`
  ceiling), so the measured 656 ms is mostly not M34-parallelizable.
- `DyeFluidCategoryHelper.dyeBucketIcons` is a static lazily initialized `ItemStack[]`
  (`getDyeBucketIcon()`), and the plugin inherits `CreateRecipeCategory` from Create.
  That inherited base was not re-proven thread-safe for these subclasses in this wave.
- Fail closed: one unproven criterion (no hidden mutable state on the whole reachable
  path) is enough to reject. The static lazy cache and mutable plugin list are the
  concrete evidence that the namespace is not “provably” clean.

### 3.3 `justenoughbreeding` — NO-GO

Exact JAR: `justenoughbreeding-neoforge-1.21.1-3.3.1.jar`.

`JEIUtils.registerRecipes` loops recipes and calls, for every recipe:

```java
registration.addRecipes(TYPE, Collections.singletonList(recipe));
```

The measured run logs 151 `Adding recipes` lines for its six categories, all singleton
lists. Chunking therefore degenerates exactly as for `jei:information`. Categories
themselves are lightweight/immutable, but there is no M34 workload to parallelize and
the per-call Future overhead is a regression risk. NO-GO.

### 3.4 `pneumaticcraft` — NO-GO

Exact JAR: `pneumaticcraft-repressurized-8.2.24-mc1.21.1.jar`.

`me.desht.pneumaticcraft.common.thirdparty.jei.JEIPlugin` has mutable statics:

```java
static IJeiHelpers jeiHelpers;
static IRecipeManager recipeManager;
static IRecipesGui recipesGui;
```

assigned in `registerCategories` and `onRuntimeAvailable`. `JEISpawnerExtractionCategory`
also holds `private static final List<EntityType<?>> ENTITY_TYPES` (populated in a static
initializer, but a shared mutable `ArrayList`). These are exactly the "shared mutable
state / hidden mutable state" the Wave 14 gate excludes; proving that no worker-reachable
`setRecipe` path reads or races on them was not possible from bytecode alone. NO-GO.

### 3.5 `neovitae` — NO-GO

Exact JAR: `neovitae-1.21.1-1.1.53.jar`.

`NVJeiRecipeIds` is a static `IdentityHashMap<Object, ResourceLocation> IDS` with
`put`/`clear`/`get`. Registration calls `clear()` and many `put()`s; every category's
`getRegistryName` reads it. M34 does not call `getRegistryName`, but the namespace
carries a non-thread-safe static map mutated during the same registration window, and
proving it is never read on a worker path for every category would be required. Fail
closed: NO-GO.

### 3.6 `oritech` / `productivebees` / `minecolonies` — NO ADD

- `oritech` 1.2.13: 22.5 ms measured, category fields are final; no decisive violation
  was found in the quick screen, but no full three-criteria proof was completed and the
  expected gain is small. Not added.
- `productivebees` and `minecolonies`: the exact ATM10 JAR for the pinned version was
  not retrievable from the saved Modrinth hash during this wave (`404` for the hash;
  CurseForge-only snapshot). Without the actual JAR there is no bytecode evidence, so
  they are not added (fail closed).

## 4. `modern_industrialization` — ADD: complete three-criteria proof

Exact JAR: `Modern-Industrialization-2.5.12.jar` (Modrinth hash
`20be5747c0c7f175f691f77de6df055be86d1a7a`), matching `instance-logs/modlist.txt`.
Relevant classes (CFR decompiled under `ref/decomp/mi/`):

- `aztech.modern_industrialization.client.compat.viewer.impl.jei.ViewerPluginJei`
- `…client.compat.viewer.impl.jei.ViewerCategoryJei`
- `…client.compat.viewer.usage.{FluidFuels,ForgeHammer,Multiblock,NeutronInteraction,ThermalInteraction,Machine}Category`
- `…machines.recipe.MachineRecipe`
- `…nuclear.{NuclearComponent,NuclearComponentItem,NuclearFuel,FluidNuclearComponent}`
- `…compat.rei.machines.MachineCategoryParams`

### Criterion 1 — deterministic UID from content: PROVEN

- `ViewerPluginJei.registerRecipes` calls `ViewerCategory.buildRecipes`, which builds a
  full per-category `List` and performs exactly one
  `IRecipeRegistration.addRecipes(recipeType, list)` per category
  (`registerCategoryRecipes` bytecode: build list, then
  `invokeinterface IRecipeRegistration.addRecipes`). This is the batched shape M34
  chunks efficiently.
- The UID values M34 precomputes are the standard `IIngredientHelper#getUid(...)` values
  for `ItemStack` and `FluidStack`; MI does not register a custom JEI ingredient type or
  helper. Every MI `SlotBuilder` ultimately calls
  `addItemStack`/`addItemStacks`/`addFluidStack` with values read from the recipe:
  `MachineRecipe.ItemOutput.getStack()` is
  `return this.variant.toStack(this.amount);` (fresh stack from an immutable
  `ItemVariant`), never a mutable shared field; `FluidVariant` is immutable.
  `MultiblockCategory.Recipe` builds its `materials` list once at registration and only
  reads it in `buildLayout`.
- `ItemInput`/`FluidInput`/`ItemOutput`/`FluidOutput` are Java records; `MachineRecipe`'s
  public lists are populated by the codec/stream codec at load time and are read-only
  during registration/precompute.

### Criterion 2 — no hidden mutable state in `setRecipe` / `isHandled`: PROVEN

Bytecode inspection of every reachable `setRecipe` path:

- `ViewerCategoryJei.setRecipe` is:

  ```text
  getfield wrapped
  new ViewerCategoryJei$1
  invokevirtual ViewerCategory.buildLayout
  return
  ```

  No `putfield`. The anonymous `LayoutBuilder` writes only to the JEI-provided
  `IRecipeLayoutBuilder` (per-recipe, caller-owned).
- All six concrete `buildLayout` implementations were checked:
  - `FluidFuelsCategory`: reads the `Fluid` recipe, calls
    `builder.inputSlot(...).variant(FluidVariant.of(recipe))`.
  - `ForgeHammerCategory`: reads record components, `Ingredient.of(ForgeTool.TAG)`.
  - `MultiblockCategory`: reads final `controller` and the pre-built `materials` list.
  - `NeutronInteractionCategory`: reads `NuclearComponent` values and calls immutable
    `ItemVariant#toStack` / `FluidVariant` accessors.
  - `ThermalInteractionCategory`: reads `NuclearComponent#getVariant()`.
  - `MachineCategory`: reads final `MachineCategoryParams` (`SlotPositions` are
    immutable int arrays) and immutable `MachineRecipe` records/lists; `getOffset()` is
    a pure local computation.
  No `putfield`, `putstatic`, `Map#put`, `List#add/remove/clear`, or `computeIfAbsent`
  occurs in any `buildLayout` body.
- MI's static mutable structures are **registration-path only**:
  `FluidNuclearComponent.registry` (`IdentityHashMap`) is mutated by
  `FluidNuclearComponent.register/remove`; `ReiMachineRecipes.categories` is populated
  before `ViewerSetup.setup()` builds the categories. Neither is touched by
  `setRecipe`/`isHandled`. This was verified by call-graph inspection of the six
  `buildLayout` bodies and their bean accessors.
- `isHandled` is not overridden by any MI category; it is the JEI
  `AbstractRecipeCategory` recipe-class check (no MI state).
- The only lazy cache on the worker path is vanilla
  `Ingredient#getItems()` (non-volatile, idempotent write of a resolved array). It is
  shared by every already-allowlisted namespace (including `minecraft`) and cannot
  change the UID result; it is not MI-introduced.

### Criterion 3 — no registry-order dependence: PROVEN

- `buildLayout` contains no `BuiltInRegistries` access or holder-order iteration.
  MI uses `BuiltInRegistries` in `buildWorkstations`, `buildRecipes`, and
  `getRecipeId`/`getRegistryName`, none of which M34 calls during precompute.
  (The registration-time lists are already in fixed data order.)
- `ForgeHammerCategory.buildLayout` uses `Ingredient.of(ForgeTool.TAG)`. This is a
  static `TagKey`, resolved from the already-loaded tag data; it is the same tag for
  every recipe and does not depend on registry iteration order. Tag-backed
  `Ingredient#getItems()` is the same lazy vanilla path used by the already-allowed
  `minecraft` category.
- Ingredient UIDs are computed from the recipe's item/fluid contents, not from
  registry iteration order. `MachineRecipe` codecs assign recipe contents from the
  datapack; no registry-order-dependent list is exposed to the worker.
- The one registration-time `HashMap` in `MultiblockCategory.Recipe` is local to the
  recipe being built and sorted before `addRecipes`; it does not create worker-visible
  ordering dependence.

### M34 safety machinery still applies

`modern_industrialization` is a plain allowlist addition; no policy code changes. Its
recipes go through the existing:

- chunked precompute (`CHUNK_SIZE = 256`) with results flattened in exact input order;
- sequential merge into `RecipeMap` / `RecipeTypeData` in the original order;
- per-recipe sequential redo and whole-category learned blocklist on any worker failure
  (`noteCategoryFailure`);
- merged-state `counts`/`fingerprint` in `/atmmemopt status` for ON-vs-OFF parity;
- `BUILTIN_BLOCKED` still blocks the 25 previously audited unsafe categories.

Because MI is newly allowlisted, a future worker failure in an MI category is contained
by the same learned blocklist: the rest of the category is redone on the main thread and
the category never takes the parallel path again in that JVM run.

## 5. Tests added / changed

- `AtmMemOptConfigDefaultsTest`
  - default CSV now asserts 14 namespaces;
  - the new `modern_industrialization` entry has its own recorded three-criteria
    justification in the audit map;
  - count assertion changed from 13 to 14 with an explanatory message.
- New `M34ModernIndustrializationParityTest`
  - proves MI is on the default allowlist and not shadowed by `BUILTIN_BLOCKED`;
  - runs 700 MI-shaped recipes through the real `precomputeChunks` (multiple 256-item
    chunks) and proves the ordered parallel result + merge equals a pure sequential
    merge, including skip semantics;
  - injects a worker failure and proves the category-wide sequential fallback reproduces
    the exact sequential state.

## 6. Conclusion

`modern_industrialization` is the only namespace in this wave that passes all three
Wave 14 criteria on actual bytecode. It is added to the default allowlist. The other
screened large groups are either un-batchable (singleton `addRecipes`: `jei`,
`justenoughbreeding`), carry unproven shared static state (`create_dragons_plus`,
`pneumaticcraft`, `neovitae`), or could not be audited from the exact JAR
(`productivebees`, `minecolonies`). They remain sequential; no unsafe namespace was
added, and the 13 previously audited namespaces are unchanged.
