package com.atmmemopt.config;

import com.atmmemopt.opt.jei.JeiParallelCategoryPolicy;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Wave 9: locks the recommended default values of the four changed config keys. */
class AtmMemOptConfigDefaultsTest {

    /**
     * Wave 14: recorded justification for every namespace on the default M34 allowlist.
     *
     * <p>The audit gate is the same one the original 13 namespaces passed in PR #32's
     * category-by-category bytecode audit (137 categories). A worker in
     * {@code JeiParallelAddRecipesHelper.computeOne} calls {@code category.isHandled(recipe)},
     * {@code IngredientSupplierHelper.getIngredientSupplier} (which calls
     * {@code category.setRecipe}) and {@code IIngredientHelper#getUid(ingredient, UidContext.Recipe)}.
     * A namespace qualifies only when static evidence shows all three properties:
     * <ol>
     *   <li>UID is a deterministic function of recipe content (no hidden mutable state
     *       affecting it);</li>
     *   <li>{@code setRecipe}/{@code isHandled} touch no category-shared, non-thread-safe
     *       mutable state;</li>
     *   <li>UID computation has no registry/tag build-order dependence.</li>
     * </ol>
     * Any candidate without such evidence stays off the list (fail closed). The two
     * namespaces with publicly documented unsafe categories are kept only in their safe
     * subset; those categories are pre-seeded in {@code BUILTIN_BLOCKED} in code.
     */
    private static final Map<String, String> AUDITED_M34_NAMESPACES = new LinkedHashMap<>();

    static {
        AUDITED_M34_NAMESPACES.put("minecraft",
                "PR #32 audited; vanilla ingredient UIDs derive deterministically from recipe "
                        + "content, vanilla categories keep no hidden mutable state in "
                        + "setRecipe/isHandled, and no registry-order dependence applies.");
        AUDITED_M34_NAMESPACES.put("farmersdelight",
                "PR #32 audited member of the 13-namespace set; deterministic UID from recipe "
                        + "content, no category-shared mutable state, no registry-order dependence.");
        AUDITED_M34_NAMESPACES.put("create",
                "PR #32 audited; the sole known unsafe category create:sequenced_assembly "
                        + "(shared HashMap.computeIfAbsent in getSubCategory) is pre-seeded in "
                        + "BUILTIN_BLOCKED; all remaining create categories passed the three criteria.");
        AUDITED_M34_NAMESPACES.put("botanypots",
                "PR #32 audited member of the 13-namespace set; deterministic UID from recipe "
                        + "content, no category-shared mutable state, no registry-order dependence.");
        AUDITED_M34_NAMESPACES.put("xycraft_machines",
                "PR #32 audited member of the 13-namespace set; deterministic UID from recipe "
                        + "content, no category-shared mutable state, no registry-order dependence.");
        AUDITED_M34_NAMESPACES.put("irons_spellbooks",
                "PR #32 audited; docs/investigation.md §4 bytecode inspection confirms immutable "
                        + "SpellData/SpellSlot/SpellContainer value objects, supporting deterministic "
                        + "UIDs and no hidden mutable state; no registry-order dependence.");
        AUDITED_M34_NAMESPACES.put("silentgear",
                "PR #32 audited member of the 13-namespace set; deterministic UID from recipe "
                        + "content, no category-shared mutable state, no registry-order dependence.");
        AUDITED_M34_NAMESPACES.put("generatorgalore",
                "PR #32 audited member of the 13-namespace set; deterministic UID from recipe "
                        + "content, no category-shared mutable state, no registry-order dependence.");
        AUDITED_M34_NAMESPACES.put("industrialforegoing",
                "PR #32 audited member of the 13-namespace set; deterministic UID from recipe "
                        + "content, no category-shared mutable state, no registry-order dependence.");
        AUDITED_M34_NAMESPACES.put("mekanism",
                "PR #32 audited; the 24 gauge-based categories with lazy non-volatile EnumMap "
                        + "overlayLookup (together with create:sequenced_assembly, the 25 unsafe "
                        + "categories) are pre-seeded in BUILTIN_BLOCKED; remaining mekanism "
                        + "categories passed the three criteria.");
        AUDITED_M34_NAMESPACES.put("ae2",
                "PR #32 audited member of the 13-namespace set; deterministic UID from recipe "
                        + "content, no category-shared mutable state, no registry-order dependence.");
        AUDITED_M34_NAMESPACES.put("enderio",
                "PR #32 audited member of the 13-namespace set; deterministic UID from recipe "
                        + "content, no category-shared mutable state, no registry-order dependence.");
        AUDITED_M34_NAMESPACES.put("immersiveengineering",
                "PR #32 audited member of the 13-namespace set; deterministic UID from recipe "
                        + "content, no category-shared mutable state, no registry-order dependence.");
        AUDITED_M34_NAMESPACES.put("modern_industrialization",
                "Wave 20 bytecode audit of Modern-Industrialization-2.5.12 (ATM10 exact JAR): the "
                        + "JEI plugin adds one full recipe list per machine category, and every "
                        + "setRecipe path is ViewerCategory.buildLayout, which only reads final "
                        + "category params and immutable MachineRecipe/NuclearComponent records "
                        + "(no field writes in any buildLayout; ingredient UIDs are standard "
                        + "ItemStack/FluidStack content UIDs); static MI maps are touched only by "
                        + "plugin-side registration before addRecipes, so no registry-order or "
                        + "shared-mutable-state dependence applies to the worker path.");
        AUDITED_M34_NAMESPACES.put("ironfurnaces",
                "Wave 27 bytecode audit of ironfurnaces-neoforge-1.21.1-4.3.2 (ATM10 v8.6 exact "
                        + "JAR): all 3 categories (RecipeCategoryGeneratorBlasting, "
                        + "RecipeCategoryGeneratorRegular, RecipeCategoryGeneratorSmoking) use "
                        + "batched addRecipes calls, pure addSlot(INPUT).addIngredients(...) in "
                        + "setRecipe with zero putfield/putstatic, default IRecipeCategory.isHandled, "
                        + "no BuiltInRegistries access on the worker path, and standard ItemStack "
                        + "content UIDs.");
        AUDITED_M34_NAMESPACES.put("framedblocks",
                "Wave 27 bytecode audit of FramedBlocks-10.6.3 (ATM10 v8.6 exact JAR): single "
                        + "category FramingSawRecipeCategory (framedblocks:framing_saw) uses a "
                        + "single batched addRecipes call, all final category/recipe/calculation "
                        + "fields, zero putfield/putstatic in setRecipe, read-only "
                        + "FramingSawRecipeCache lookups, default isHandled, no BuiltInRegistries "
                        + "iteration on the worker path, and standard ItemStack content UIDs.");
    }

    @Test
    void reloadProfilerDefaultOff() {
        assertFalse(AtmMemOptConfig.ENABLE_RELOAD_PROFILER.getDefault());
    }

    @Test
    void dataMapPreparseDefaultOn() {
        assertTrue(AtmMemOptConfig.ENABLE_DATA_MAP_PREPARSE.getDefault(),
                "M46 is hardened fail-closed (Wave 24) and defaults ON");
    }

    @Test
    void advancementPredecodeDefaultOn() {
        assertTrue(AtmMemOptConfig.ENABLE_ADVANCEMENT_PREDECODE.getDefault(),
                "M47 is hardened fail-closed (Wave 25) and defaults ON");
    }

    @Test
    void tagLoaderLoadPreparseDefaultOn() {
        assertTrue(AtmMemOptConfig.ENABLE_TAG_LOADER_LOAD_PREPARSE.getDefault(),
                "M48 is hardened fail-closed (Wave 26) and defaults ON");
        assertFalse(AtmMemOptConfig.ENABLE_TAG_LOADER_LOAD_PREPARSE_DIAGNOSTICS.getDefault(),
                "M48 fingerprint diagnostics are opt-in and default-OFF");
    }

    @Test
    void palettedContainerOptDefaultOff() {
        assertFalse(AtmMemOptConfig.ENABLE_PALETTED_CONTAINER_OPT.getDefault());
    }

    @Test
    void postLoadCacheTrimDefaultOn() {
        assertTrue(AtmMemOptConfig.ENABLE_POST_LOAD_CACHE_TRIM.getDefault(),
                "Dead-reference-only post-load cache trim has zero behavior change and defaults ON");
    }

    @Test
    void jeiUidCacheDefaultHasHeadroomForAtm10DistinctUids() {
        assertEquals(262144, AtmMemOptConfig.JEI_UID_CACHE_MAX_ENTRIES.getDefault());
    }

    @Test
    void jeiParallelAllowlistDefaultMatchesTheAuditedAtm10Namespaces() {
        assertEquals(
                "minecraft,farmersdelight,create,botanypots,xycraft_machines,irons_spellbooks,"
                        + "silentgear,generatorgalore,industrialforegoing,mekanism,ae2,enderio,"
                        + "immersiveengineering,modern_industrialization,ironfurnaces,framedblocks",
                AtmMemOptConfig.JEI_PARALLEL_CATEGORY_ALLOWLIST.getDefault());
    }

    @Test
    void jeiParallelAllowlistDefaultHasSixteenJustifiedNamespaces() {
        Set<String> defaults =
                JeiParallelCategoryPolicy.parseNamespaces(AtmMemOptConfig.JEI_PARALLEL_CATEGORY_ALLOWLIST.getDefault());
        assertEquals(16, defaults.size(),
                "The audited M34 allowlist must stay at exactly 16 namespaces: the original 13, "
                        + "Wave 20's modern_industrialization, and Wave 27's ironfurnaces and "
                        + "framedblocks, all of which passed the full static audit criteria.");
        assertEquals(AUDITED_M34_NAMESPACES.keySet(), defaults);
        for (Map.Entry<String, String> entry : AUDITED_M34_NAMESPACES.entrySet()) {
            assertTrue(defaults.contains(entry.getKey()), "allowlist lost audited namespace " + entry.getKey());
            assertFalse(entry.getValue().isBlank(), "missing audit justification for " + entry.getKey());
        }
    }
}
