# M34 bytecode audit round 2 — Wave 27 (`jeiParallelCategoryAllowlist` expansion)

Status: **two namespaces added — `ironfurnaces` and `framedblocks`** (allowlist 14 -> 16
namespaces). All other screened candidates are NO-GO (fail closed). No version bump
(`gradle.properties` remains `0.1.2`). Builtin blocklist unchanged (25 categories).

## 1. Scope and evidence base

Wave 20 (`M34_BYTECODE_AUDIT.md`) audited the first wave of unparallelized ATM10 JEI
namespaces, adding `modern_industrialization` (13 -> 14 namespaces) and recording
fail-closed NO-GO verdicts for `jei` (`jei:information`), `justenoughbreeding`,
`create_dragons_plus`, `pneumaticcraft`, `neovitae`, `productivebees`, and `minecolonies`.
Those Wave 20 NO-GOs are cited as-is and not re-audited.

Wave 27 audits the next 6 remaining unparallelized JEI recipe-registration groups from
Wave 20's measured ATM10 v8.6 ranking against the exact same three criteria:

1. **Deterministic content UIDs**: recipe UID/content derivation is a pure function of
   recipe content (no identity hashes, timestamps, randomness, or environment-dependent
   inputs).
2. **No field writes / static state on `setRecipe` / `isHandled`**: code executed per
   recipe during precompute does not mutate shared or static state.
3. **No registry-order dependence**: results do not depend on recipe presentation order or
   mutable/arbitrary registry iteration state.

Evidence used:

| Evidence | Use |
|---|---|
| `M34_BYTECODE_AUDIT.md` §2 | Measured ATM10 v8.6 `Registering recipes` times and Wave 20 NO-GO baseline. |
| `All-the-Mods-10-8.6.zip` `manifest.json` (CurseForge project `925200`, file `9620701`, 498 mods) | Exact pinned CurseForge `projectID` / `fileID` for every candidate in ATM10 v8.6. (`gws` CLI was a 0-byte stub in this sandbox; fell back to the exact pack manifest + CurseMaven as permitted.) |
| CurseMaven exact-file JAR downloads | Exact ATM10 v8.6 mod JARs for all 6 candidates. |
| Bytecode disassembly (`ClassFile` parser over `.class` files) | Exact field flags, method call graphs, `putfield`/`putstatic`, and registry/collection calls on the M34 worker path (`isHandled` -> `setRecipe` -> `IIngredientHelper#getUid`). |

## 2. Candidate ranking and verdicts

| Candidate | Exact ATM10 v8.6 JAR (CurseForge `projectID`/`fileID`) | Measured time (v0.1.2) | Verdict |
|---|---|---:|---|
| `domum_ornamentum` | `domum-ornamentum-1.0.237-snapshot-main.jar` (`527361`/`9394376`) | 280.8 ms | **NO-GO** |
| `sfm` | `Super Factory Manager (SFM)-MC1.21.1-4.34.0.jar` (`306935`/`8370241`) | 245.8 ms | **NO-GO** |
| `jei_mekanism_multiblocks` | `JustEnoughMekanismMultiblocks-1.21.1-7.23.jar` (`898746`/`9068212`) | 189.6 ms | **NO-GO** |
| `ironfurnaces` | `ironfurnaces-neoforge-1.21.1-4.3.2.jar` (`237664`/`7034259`) | **166.7 ms** | **ADD** |
| `framedblocks` | `FramedBlocks-10.6.3.jar` (`441647`/`9137677`) | **165.1 ms** | **ADD** |
| `oritech` | `oritech-neoforge-1.21.1-1.2.13.jar` (`1030830`/`9070323`) | 22.52 ms | **NO-GO** |

## 3. NO-GO verdicts and exact bytecode evidence

### 3.1 `domum_ornamentum` — NO-GO

Exact JAR: `domum-ornamentum-1.0.237-snapshot-main.jar` (`527361`/`9394376`).
Classes inspected: `com.ldtteam.domumornamentum.jei.{JEIPlugin, ArchitectsCutterCategory, MaterialSubtypeInterpreter}`.

- `ArchitectsCutterCategory.lambda$setRecipe$0(ArrayList)` invokes
  `java/util/Collections.shuffle:(Ljava/util/List;)V`, which uses a shared non-deterministic
  PRNG (`Collections.r`). This fails **Criterion 1** (non-deterministic ingredient ordering).
- `ArchitectsCutterCategory.lambda$setRecipe$1(IMateriallyTexturedBlockComponent)` reads
  `BuiltInRegistries.BLOCK.getTag(component.getValidSkins())` inside `setRecipe`.
- Fail closed: **NO-GO**.

### 3.2 `sfm` — NO-GO

Exact JAR: `Super Factory Manager (SFM)-MC1.21.1-4.34.0.jar` (`306935`/`8370241`).
Classes inspected: `ca.teamdman.sfm.client.jei.{SFMJEIPlugin, FallingAnvilJEICategory, PrintingPressJEICategory}`.

- `FallingAnvilJEICategory.setRecipeForFallingAnvilFormRecipe` iterates
  `SFMWellKnownRegistries.BLOCKS.stream()` inside `setRecipe`, and
  `setRecipeForFallingAnvilDisenchantRecipe` iterates `streamEnchantments()` inside
  `setRecipe`. Both depend directly on registry iteration order (**Criterion 3**).
- Furthermore, `SFMJEIPlugin.registerRecipes` registers only a handful of recipes; the
  measured 245.8 ms is dominated by the single `FallingAnvilDisenchantRecipe` looping over
  all enchantments x tools inside one `setRecipe` call, which cannot be parallelized across
  recipes.
- Fail closed: **NO-GO**.

### 3.3 `jei_mekanism_multiblocks` — NO-GO

Exact JAR: `JustEnoughMekanismMultiblocks-1.21.1-7.23.jar` (`898746`/`9068212`).
Classes inspected: `giselle.jei_mekanism_multiblocks.client.jei.{JEI_MekanismMultiblocks_JeiPlugin, MultiblockCategory}`.

- `MultiblockCategory.setRecipe` mutates the recipe object directly:
  `MultiblockWidget.initialize()`, `MultiblockWidget.setWidth(int)`, and
  `MultiblockWidget.setHeight(int)`. This violates **Criterion 2** (field writes / mutable
  state on the `setRecipe` path).
- `JEI_MekanismMultiblocks_JeiPlugin.registerRecipes` also passes a 1-element list
  (`Arrays.asList(createWidget(category))`) per category, so there is no batching benefit.
- Fail closed: **NO-GO**.

### 3.4 `oritech` — NO-GO

Exact JAR: `oritech-neoforge-1.21.1-1.2.13.jar` (`1030830`/`9070323`).
Classes inspected: `rearth.oritech.init.compat.jei.{OritechJeiPlugin, OritechJeiRecipeCategory, OritechJeiLaserRecipe, OritechJeiParticleCollisionRecipe, OritechJeiTaintedRefineryBonuses, OritechJeiTaintedRefineryCreation}`,
`rearth.oritech.util.FluidIngredient`.

- Although all five category classes keep only `final` fields and perform no `putfield` /
  `putstatic` in `setRecipe`, `OritechJeiRecipeCategory.setRecipe` calls
  `FluidIngredient.getFluidStacks()`, whose tag branch (`lambda$getFluidStacks$13`)
  iterates `BuiltInRegistries.FLUID.holders()` on the worker path.
- Under the fail-closed **Criterion 3** standard (no `BuiltInRegistries` holder-order
  iteration on the worker path), and given the small measured time (22.52 ms), `oritech`
  remains sequential: **NO-GO**.

## 4. `ironfurnaces` — ADD: complete three-criteria proof

Exact JAR: `ironfurnaces-neoforge-1.21.1-4.3.2.jar` (`237664`/`7034259`).
Classes inspected:
- `ironfurnaces.jei.IronFurnacesJEIPlugin`
- `ironfurnaces.jei.RecipeCategoryGeneratorBlasting`
- `ironfurnaces.jei.RecipeCategoryGeneratorRegular`
- `ironfurnaces.jei.RecipeCategoryGeneratorSmoking`
- `ironfurnaces.recipes.GeneratorRecipe`
- `ironfurnaces.recipes.SimpleGeneratorRecipe`

### Criterion 1 — deterministic content UIDs: PROVEN
- `IronFurnacesJEIPlugin` does not override `registerItemSubtypes` or register any custom
  JEI ingredient type/helper. All UIDs are standard vanilla `ItemStack` content UIDs.
- `IronFurnacesJEIPlugin.registerRecipes` builds a full `List` per category
  (`GENERATOR_REGULAR`, `GENERATOR_SMOKING`, `GENERATOR_BLASTING`) and invokes
  `IRecipeRegistration.addRecipes(type, list)` once per category (batched shape).
- `SimpleGeneratorRecipe` stores `(int energy, ItemStack stack)` set once in `<init>`;
  `GeneratorRecipe` stores `(int energy, Ingredient ingredient)` decoded at load time.

### Criterion 2 — no field writes / static state on `setRecipe` / `isHandled`: PROVEN
- All three `setRecipe` methods perform zero `putfield` and zero `putstatic` instructions,
  and do not even read any category instance fields:
  - `RecipeCategoryGeneratorBlasting.setRecipe`:
    `builder.addSlot(INPUT, ...).addIngredients(recipe.ingredient)`.
  - `RecipeCategoryGeneratorRegular.setRecipe`:
    `builder.addSlot(INPUT, ...).addIngredients(Ingredient.of(recipe.getIngredient().getItem()))`.
  - `RecipeCategoryGeneratorSmoking.setRecipe`:
    `builder.addSlot(INPUT, ...).addIngredients(Ingredient.of(recipe.getIngredient().getItem()))`.
- `isHandled` in all three categories delegates directly to
  `IRecipeCategory.super.isHandled(recipe)` (no mod state).

### Criterion 3 — no registry-order dependence: PROVEN
- None of the three `setRecipe` / `isHandled` methods access `BuiltInRegistries` or
  iterate any registry. (`BuiltInRegistries.ITEM.stream()` is used only in
  `registerRecipes` on the main thread before `addRecipes` is called.)
- Ingredient UIDs depend solely on the recipe's `Item` / `Ingredient` content.

## 5. `framedblocks` — ADD: complete three-criteria proof

Exact JAR: `FramedBlocks-10.6.3.jar` (`441647`/`9137677`).
Classes inspected:
- `xfacthd.framedblocks.common.compat.jei.FramedJeiPlugin`
- `xfacthd.framedblocks.common.compat.jei.FramingSawRecipeCategory`
- `xfacthd.framedblocks.common.crafting.FramingSawRecipe`
- `xfacthd.framedblocks.common.crafting.FramingSawRecipeCalculation`
- `xfacthd.framedblocks.common.crafting.FramingSawRecipeCache`

### Criterion 1 — deterministic content UIDs: PROVEN
- `FramedJeiPlugin` registers a single category (`framedblocks:framing_saw`,
  `FramingSawRecipeCategory`) and calls `addRecipes(FRAMING_SAW_RECIPE_TYPE, list)` in a
  single batch.
- `FramedJeiPlugin` does not override `registerItemSubtypes` or register any custom JEI
  ingredient type/helper. All slots receive standard `ItemStack` instances (fresh copies
  from `new ItemStack(item, count)` / `recipe.getResult().copy()` /
  `additive.ingredient().getItems()`).

### Criterion 2 — no field writes / static state on `setRecipe` / `isHandled`: PROVEN
- `FramingSawRecipeCategory` has only `final` fields (`background`, `icon`, `warning`) and
  does not override `isHandled`.
- `FramingSawRecipeCategory.setRecipe` performs zero `putfield` and zero `putstatic`
  instructions.
- `FramingSawRecipe` has all `final` fields (`materialAmount`, `additives`, `result`,
  `resultType`, `disabled`).
- `FramingSawRecipe.makeCraftingCalculation` allocates a short-lived per-call
  `FramingSawRecipeCalculation` (all `final` fields, pure arithmetic via `Utils.lcm`).
- `FramingSawRecipeCache.get(true)` is populated once during recipe reload (`update`)
  before JEI registration and is strictly read-only during `setRecipe` (`getKnownItems()`
  and `getMaterialValue(Item)` perform no writes or lazy initialization).

### Criterion 3 — no registry-order dependence: PROVEN
- `FramingSawRecipeCategory.setRecipe` contains no `BuiltInRegistries` access or
  holder-order iteration.
- `FramingSawRecipeCache.getKnownItems()` is a pre-populated `Set<Item>` fixed before
  `addRecipes` begins; every recipe's `setRecipe` produces deterministic `ItemStack`
  ingredients independent of recipe presentation order.

## 6. Conclusion

`ironfurnaces` (166.7 ms) and `framedblocks` (165.1 ms) pass all three criteria from exact
ATM10 v8.6 JAR bytecode and are added to the default M34 allowlist (14 -> 16 namespaces).
`domum_ornamentum`, `sfm`, `jei_mekanism_multiblocks`, and `oritech` fail closed and
remain sequential. The 14 previously audited namespaces and the 25-category
`BUILTIN_BLOCKED` set are unchanged.
