package com.atmmemopt.opt.jei;

import com.atmmemopt.config.AtmMemOptConfig;
import mezz.jei.api.ingredients.IIngredientHelper;
import mezz.jei.api.ingredients.ITypedIngredient;
import mezz.jei.api.ingredients.subtypes.UidContext;
import mezz.jei.api.recipe.RecipeIngredientRole;
import mezz.jei.api.recipe.category.IRecipeCategory;
import mezz.jei.api.runtime.IIngredientManager;
import mezz.jei.library.ingredients.RecipeIngredientSupplier;
import mezz.jei.library.util.IngredientSupplierHelper;
import net.minecraft.resources.ResourceLocation;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.LongAdder;

/**
 * Module 34 (Client, JEI): parallel pre-computation for {@code addRecipes}.
 *
 * Workers perform ONLY the read-mostly work (hidden check, isHandled, supplier
 * construction and UID computation into a per-recipe identity map). The caller then
 * merges into JEI's shared maps sequentially, in the original recipe order. If any
 * worker throws, that recipe is redone sequentially and its whole category is blocked
 * for the rest of the JVM run.
 *
 * The UID identity maps are exposed to the scoped {@code RecipeMap.addRecipeIngredient}
 * redirect through a thread-local, so the sequential merge reuses the values computed
 * in parallel without changing the resulting JEI state.
 */
@SuppressWarnings({"rawtypes", "unchecked"})
public final class JeiParallelAddRecipesHelper {
    private static final Logger LOGGER = LogManager.getLogger();
    /**
     * Early-read fallback and pre-spec state, kept in sync with the 16-namespace
     * jeiParallelCategoryAllowlist spec default (13 from PR #32 + Wave 20's
     * modern_industrialization + Wave 27's ironfurnaces and framedblocks bytecode audits).
     */
    private static final String DEFAULT_ALLOWLIST =
            "minecraft,farmersdelight,create,botanypots,xycraft_machines,irons_spellbooks,"
                    + "silentgear,generatorgalore,industrialforegoing,mekanism,ae2,enderio,"
                    + "immersiveengineering,modern_industrialization,ironfurnaces,framedblocks";
    private static final int MAX_THREADS = 8;
    private static final int MAX_REPORTED_CATEGORIES = 64;

    /**
     * Recipes per worker task. ATM10 submits ~342,579 allowlisted recipes across ~410
     * batches; submitting 1 Future per recipe allocated 342k FutureTasks/lambdas and
     * saturated the single LinkedBlockingQueue of the 8-thread pool. Chunking at 256
     * cuts task submissions by ~220x (~1.5k tasks total) while keeping enough chunks for
     * work-sharing across up to 8 workers on medium/large categories (e.g. 2,048 recipes
     * -> 8 chunks; 40,000 recipes -> 157 chunks).
     */
    static final int CHUNK_SIZE = 256;

    /**
     * Categories verified by bytecode audit to mutate category-shared non-thread-safe state
     * inside {@code setRecipe()} (invoked via {@code IngredientSupplierHelper.getIngredientSupplier}):
     * <ul>
     *   <li>{@code create:sequenced_assembly}: {@code SequencedAssemblyCategory#getSubCategory}
     *       calls {@code HashMap#computeIfAbsent} on its shared {@code subCategories} map;
     *       concurrent calls throw {@code ConcurrentModificationException}, which JEI's
     *       {@code IngredientSupplierHelper} catches and swallows, silently dropping recipes.</li>
     *   <li>Mekanism gauge-based categories ({@code BaseRecipeCategory} subclasses calling
     *       {@code initFluid}/{@code initChemical}/{@code initTank} -&gt; {@code BaseRecipeCategory#init}
     *       -&gt; {@code getOverlay}): lazily initialize a non-volatile {@code EnumMap} field
     *       {@code overlayLookup} and mutate it via {@code Map#put} without synchronization.</li>
     * </ul>
     * Pre-seeded into {@link #BLOCKED} so they take the exact stock JEI sequential path and
     * are counted in {@code blockedCategories}.
     */
    static final Set<String> BUILTIN_BLOCKED = Set.of(
            "create:sequenced_assembly",
            "mekanism:activating",
            "mekanism:boiler_casing",
            "mekanism:centrifuging",
            "mekanism:chemical_conversion",
            "mekanism:chemical_infusing",
            "mekanism:compressing",
            "mekanism:condensentrating",
            "mekanism:crystallizing",
            "mekanism:decondensentrating",
            "mekanism:dissolution",
            "mekanism:evaporating",
            "mekanism:injecting",
            "mekanism:metallurgic_infusing",
            "mekanism:nucleosynthesizing",
            "mekanism:nutritional_liquifier",
            "mekanism:oxidizing",
            "mekanism:painting",
            "mekanism:pigment_extracting",
            "mekanism:pigment_mixing",
            "mekanism:purifying",
            "mekanism:reaction",
            "mekanism:separating",
            "mekanism:sps_casing",
            "mekanism:washing"
    );

    private static volatile Set<String> allowed = JeiParallelCategoryPolicy.parseNamespaces(DEFAULT_ALLOWLIST);

    /**
     * One pool for the whole JEI registration window, created on first use and closed by
     * {@link #endRegistration()} (invoked from the same JeiStarter.inject lifecycle as M33).
     * A per-category pool was created/shutdown hundreds of times during registration.
     */
    private static volatile ExecutorService pool;
    private static final AtomicInteger POOL_THREAD_SEQ = new AtomicInteger();

    /** Safety state: never cleared by purge/reset - an unsafe category stays sequential. */
    private static final Set<String> BLOCKED = ConcurrentHashMap.newKeySet();

    static {
        BLOCKED.addAll(BUILTIN_BLOCKED);
    }

    private static final ThreadLocal<IdentityHashMap<Object, Object>> UID_OVERRIDES = new ThreadLocal<>();

    private static final LongAdder BATCHES = new LongAdder();
    private static final LongAdder PRECOMPUTED = new LongAdder();
    private static final LongAdder SKIPPED = new LongAdder();
    private static final LongAdder REDONE = new LongAdder();
    private static final LongAdder FAILED = new LongAdder();
    private static final LongAdder MERGED = new LongAdder();
    /** Recipes skipped by addRecipe() throwing during the sequential merge (audit M-05). */
    private static final LongAdder DROPPED_MERGE = new LongAdder();

    private static volatile String lastCategory = "none";
    private static volatile int lastCategoryRecipes;
    private static volatile int lastTotalRecipes;
    private static volatile int lastAdded;
    private static volatile int lastRedone;
    private static volatile int lastSkipped;
    private static volatile int lastFailed;
    private static volatile long lastFingerprint;
    private static volatile long lastElapsedMs;
    private static volatile int[] lastCounts = new int[0];

    private JeiParallelAddRecipesHelper() {
    }

    /** Lazily creates the bounded daemon pool used by all categories in one registration. */
    private static synchronized ExecutorService pool() {
        ExecutorService current = pool;
        if (current == null || current.isShutdown()) {
            int threads = Math.max(1, Math.min(Runtime.getRuntime().availableProcessors(), MAX_THREADS));
            current = Executors.newFixedThreadPool(threads, runnable -> {
                Thread thread = new Thread(runnable,
                        "atmmemopt-jei-addrecipes-" + POOL_THREAD_SEQ.incrementAndGet());
                thread.setDaemon(true);
                return thread;
            });
            pool = current;
        }
        return current;
    }

    /** Closes the registration-scoped pool; safe to call more than once. */
    public static synchronized void endRegistration() {
        ExecutorService current = pool;
        pool = null;
        if (current != null) {
            current.shutdownNow();
        }
    }

    /** Applies the allowlist on config load/reload; an empty value disables the parallel path. */
    public static void refreshConfig() {
        String csv;
        try {
            csv = AtmMemOptConfig.JEI_PARALLEL_CATEGORY_ALLOWLIST.get();
        } catch (IllegalStateException notLoaded) {
            csv = AtmMemOptConfig.getEarlyString("jeiParallelCategoryAllowlist", DEFAULT_ALLOWLIST);
        }
        allowed = JeiParallelCategoryPolicy.parseNamespaces(csv);
    }

    /** Only allowlisted, not-yet-blocked namespaces take the parallel path. */
    public static boolean shouldParallelize(ResourceLocation typeUid) {
        if (typeUid == null) {
            return false;
        }
        Set<String> current = allowed;
        return JeiParallelCategoryPolicy.isAllowed(typeUid.getNamespace(), current)
                && !BLOCKED.contains(typeUid.toString());
    }

    /**
     * Chunked pre-computation: splits {@code recipes} into chunks of {@link #CHUNK_SIZE}
     * (1 chunk = 1 task) and flattens results back in exact original recipe order before
     * the caller starts the sequential merge.
     */
    public static Batch precompute(ResourceLocation typeUid, IRecipeCategory category, Set hiddenRecipes,
                                   IIngredientManager ingredientManager, Set<RecipeIngredientRole> roles,
                                   List recipes) {
        return precomputeChunks(
                recipes,
                CHUNK_SIZE,
                recipe -> computeOne(recipe, category, hiddenRecipes, ingredientManager, roles),
                recipes.isEmpty() ? null : pool()
        );
    }

    /**
     * Pure chunked execution helper (package-private for unit tests): submits one task per
     * chunk of {@code chunkSize} items, preserves exact input order, and aggregates failure
     * / skip / precomputed counts identically to per-item submission.
     */
    static <T> Batch precomputeChunks(List<T> items, int chunkSize,
                                      java.util.function.Function<T, Precomputed> worker,
                                      ExecutorService executor) {
        long start = System.nanoTime();
        int total = items.size();
        List<Precomputed> results = new ArrayList<>(total);
        int fails = 0;
        int skips = 0;
        if (total > 0) {
            int step = Math.max(1, chunkSize);
            int chunkCount = (total + step - 1) / step;
            List<Future<List<Precomputed>>> futures = new ArrayList<>(chunkCount);
            List<Integer> chunkSizes = new ArrayList<>(chunkCount);
            for (int from = 0; from < total; from += step) {
                int startIdx = from;
                int endIdx = Math.min(total, from + step);
                chunkSizes.add(endIdx - startIdx);
                futures.add(executor.submit(() -> {
                    List<Precomputed> chunkOut = new ArrayList<>(endIdx - startIdx);
                    for (int i = startIdx; i < endIdx; i++) {
                        chunkOut.add(worker.apply(items.get(i)));
                    }
                    return chunkOut;
                }));
            }
            for (int c = 0; c < chunkCount; c++) {
                Future<List<Precomputed>> future = futures.get(c);
                int expected = chunkSizes.get(c);
                List<Precomputed> chunkOut;
                try {
                    chunkOut = future.get();
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    chunkOut = failedChunk(expected, interrupted);
                } catch (ExecutionException failed) {
                    Throwable cause = failed.getCause() == null ? failed : failed.getCause();
                    chunkOut = failedChunk(expected, cause);
                }
                for (Precomputed result : chunkOut) {
                    results.add(result);
                    if (result.failure != null) {
                        fails++;
                    } else if (result.skipped) {
                        skips++;
                    } else {
                        PRECOMPUTED.increment();
                    }
                }
            }
        }
        SKIPPED.add(skips);
        return new Batch(results, fails > 0, fails, skips, (System.nanoTime() - start) / 1_000_000L);
    }

    private static List<Precomputed> failedChunk(int size, Throwable failure) {
        List<Precomputed> out = new ArrayList<>(size);
        Precomputed marker = Precomputed.failed(failure);
        for (int i = 0; i < size; i++) {
            out.add(marker);
        }
        return out;
    }

    private static Precomputed computeOne(Object recipe, IRecipeCategory category, Set hiddenRecipes,
                                          IIngredientManager ingredientManager, Set<RecipeIngredientRole> roles) {
        try {
            if (hiddenRecipes.contains(recipe) || !category.isHandled(recipe)) {
                return Precomputed.skipped();
            }
            RecipeIngredientSupplier supplier =
                    IngredientSupplierHelper.getIngredientSupplier(recipe, category, ingredientManager, roles);
            IdentityHashMap<Object, Object> uids = null;
            for (RecipeIngredientRole role : roles) {
                for (ITypedIngredient<?> typed : supplier.getIngredients(role)) {
                    if (typed == null) {
                        continue;
                    }
                    if (uids == null) {
                        // Most recipes have <= 8 distinct ingredients; avoids default 64-slot array churn.
                        uids = new IdentityHashMap<>(8);
                    }
                    IIngredientHelper helper = ingredientManager.getIngredientHelper(typed.getType());
                    // Typed overload (the exact one RecipeMap.addRecipeIngredient calls).
                    uids.put(typed, helper.getUid(typed, UidContext.Recipe));
                }
            }
            return Precomputed.ok(supplier, uids);
        } catch (Throwable failure) {
            return Precomputed.failed(failure);
        }
    }

    /**
     * Fail-closed merge decision: returns {@code true} whenever a recipe must be recomputed
     * sequentially on the caller thread rather than trusting the worker's {@link Precomputed}
     * result. Any doubt (category-wide {@code forcedSequential}, {@code null} result, non-null
     * {@code failure}, or non-skipped entry with {@code supplier == null}, including
     * {@code Precomputed.failed(null)}) forces sequential redo — never a silent skip.
     */
    public static boolean needsSequentialRedo(boolean forcedSequential, Precomputed precomputed) {
        return forcedSequential
                || precomputed == null
                || precomputed.failure != null
                || (!precomputed.skipped && precomputed.supplier == null);
    }

    /**
     * Exact sequential re-computation for a recipe whose worker failed. Called on the
     * main thread without a catch so exceptions propagate exactly as stock JEI does.
     * Returns null for hidden/unhandled recipes.
     */
    public static RecipeIngredientSupplier sequentialSupplier(Object recipe, IRecipeCategory category,
                                                              Set hiddenRecipes, IIngredientManager ingredientManager,
                                                              Set<RecipeIngredientRole> roles) {
        if (hiddenRecipes.contains(recipe) || !category.isHandled(recipe)) {
            return null;
        }
        return IngredientSupplierHelper.getIngredientSupplier(recipe, category, ingredientManager, roles);
    }

    /** Installs one recipe's precomputed UIDs for the sequential merge of that recipe (zero-copy). */
    public static void installUids(Precomputed precomputed) {
        IdentityHashMap<Object, Object> uids = precomputed != null ? precomputed.uids : null;
        if (uids == null || uids.isEmpty()) {
            UID_OVERRIDES.remove();
        } else {
            UID_OVERRIDES.set(uids);
        }
    }

    /** Removes all UID overrides for the current thread (always called in a finally block). */
    public static void clearUidOverrides() {
        UID_OVERRIDES.remove();
    }

    /** Redirect handler for the typed IIngredientHelper#getUid call in RecipeMap.addRecipeIngredient. */
    public static Object getUid(IIngredientHelper helper, ITypedIngredient typed, UidContext context) {
        IdentityHashMap<Object, Object> overrides = UID_OVERRIDES.get();
        if (overrides != null) {
            Object cached = overrides.get(typed);
            if (cached != null) {
                return cached;
            }
            if (overrides.containsKey(typed)) {
                return null;
            }
        }
        return helper.getUid(typed, context);
    }

    /** Defensive redirect handler for the Object overload (require=0 if it never matches). */
    public static Object getUid(IIngredientHelper helper, Object ingredient, UidContext context) {
        IdentityHashMap<Object, Object> overrides = UID_OVERRIDES.get();
        if (overrides != null) {
            Object cached = overrides.get(ingredient);
            if (cached != null) {
                return cached;
            }
            if (overrides.containsKey(ingredient)) {
                return null;
            }
        }
        return helper.getUid(ingredient, context);
    }

    /** One recipe was silently skipped by a throwing recipeMap.addRecipe() in the merge loop. */
    public static void recordDroppedMerge() {
        DROPPED_MERGE.increment();
    }

    /** Learned blocklist entry: this category never uses the parallel path again. */
    public static void noteCategoryFailure(String categoryId) {
        if (BLOCKED.add(categoryId)) {
            LOGGER.warn("[AtmMemOpt] M34: category '{}' failed in a parallel worker; "
                    + "using the exact JEI sequential path for it from now on.", categoryId);
        }
        FAILED.increment();
    }

    /** Records counts computed from the MERGED result (never from worker-local structures). */
    public static synchronized void recordResult(String categoryId, int categoryRecipes, int totalRecipes,
                                                 int[] categoryCounts, int added, int redone) {
        BATCHES.increment();
        MERGED.add(added);
        REDONE.add(redone);
        lastCategory = categoryId;
        lastCategoryRecipes = categoryRecipes;
        lastTotalRecipes = totalRecipes;
        lastAdded = added;
        lastRedone = redone;
        lastSkipped = 0;
        lastFailed = 0;
        lastCounts = categoryCounts == null ? new int[0] : categoryCounts.clone();
        lastFingerprint = JeiParallelCategoryPolicy.fingerprint(lastCounts);
        lastElapsedMs = 0;
    }

    /** Merges batch-local stats into the last-result snapshot for the status line. */
    public static synchronized void recordBatchStats(Batch batch) {
        if (batch == null) {
            return;
        }
        lastSkipped = batch.skipped;
        lastFailed = batch.failures;
        lastElapsedMs = batch.elapsedMs;
    }

    /** Counters only. BLOCKED is safety state and intentionally survives reset. */
    public static synchronized void resetDiag() {
        BATCHES.reset();
        PRECOMPUTED.reset();
        SKIPPED.reset();
        REDONE.reset();
        FAILED.reset();
        MERGED.reset();
        DROPPED_MERGE.reset();
        lastCategory = "none";
        lastCategoryRecipes = 0;
        lastTotalRecipes = 0;
        lastAdded = 0;
        lastRedone = 0;
        lastSkipped = 0;
        lastFailed = 0;
        lastFingerprint = 0;
        lastElapsedMs = 0;
        lastCounts = new int[0];
    }

    public static synchronized int blockedCategoryCount() {
        return BLOCKED.size();
    }

    /** Compare totalRecipes/categoryRecipes/counts/fingerprint with M34 disabled: must match exactly. */
    public static synchronized String status() {
        StringBuilder counts = new StringBuilder();
        int shown = Math.min(lastCounts.length, MAX_REPORTED_CATEGORIES);
        for (int i = 0; i < shown; i++) {
            if (i > 0) {
                counts.append(',');
            }
            counts.append(lastCounts[i]);
        }
        if (shown < lastCounts.length) {
            counts.append(",...(").append(lastCounts.length).append(" total)");
        }
        return String.format(
                "M34 batches=%d precomputed=%d skipped=%d redone=%d failed=%d merged=%d droppedMerge=%d blockedCategories=%d "
                        + "last[cat=%s recipes=%d total=%d categories=%d added=%d redone=%d skipped=%d failed=%d "
                        + "precomputeMs=%d counts=[%s] fingerprint=%016x] (compare ON vs OFF: total/recipes/counts/fp must match)",
                BATCHES.sum(), PRECOMPUTED.sum(), SKIPPED.sum(), REDONE.sum(), FAILED.sum(), MERGED.sum(),
                DROPPED_MERGE.sum(), BLOCKED.size(),
                lastCategory, lastCategoryRecipes, lastTotalRecipes, lastCounts.length, lastAdded, lastRedone,
                lastSkipped, lastFailed, lastElapsedMs, counts, lastFingerprint
        );
    }

    /** The result of one worker; failure is caught inside the worker and re-run sequentially. */
    public static final class Precomputed {
        public final RecipeIngredientSupplier supplier;
        public final IdentityHashMap<Object, Object> uids;
        public final boolean skipped;
        public final Throwable failure;

        private Precomputed(RecipeIngredientSupplier supplier, IdentityHashMap<Object, Object> uids,
                            boolean skipped, Throwable failure) {
            this.supplier = supplier;
            this.uids = uids;
            this.skipped = skipped;
            this.failure = failure;
        }

        static Precomputed ok(RecipeIngredientSupplier supplier, IdentityHashMap<Object, Object> uids) {
            return new Precomputed(supplier, uids, false, null);
        }

        static Precomputed skipped() {
            return new Precomputed(null, null, true, null);
        }

        public static Precomputed failed(Throwable failure) {
            return new Precomputed(null, null, false, failure);
        }
    }

    /** All worker results for one category, ready for the sequential merge. */
    public static final class Batch {
        public final List<Precomputed> results;
        public final boolean anyFailure;
        public final int failures;
        public final int skipped;
        public final long elapsedMs;

        private Batch(List<Precomputed> results, boolean anyFailure, int failures, int skipped, long elapsedMs) {
            this.results = results;
            this.anyFailure = anyFailure;
            this.failures = failures;
            this.skipped = skipped;
            this.elapsedMs = elapsedMs;
        }
    }
}
