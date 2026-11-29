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
    private static final String DEFAULT_ALLOWLIST = "minecraft";
    private static final int MAX_THREADS = 8;
    private static final int MAX_REPORTED_CATEGORIES = 64;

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

    private static final ThreadLocal<IdentityHashMap<Object, Object>> UID_OVERRIDES =
            ThreadLocal.withInitial(IdentityHashMap::new);

    private static final LongAdder BATCHES = new LongAdder();
    private static final LongAdder PRECOMPUTED = new LongAdder();
    private static final LongAdder SKIPPED = new LongAdder();
    private static final LongAdder REDONE = new LongAdder();
    private static final LongAdder FAILED = new LongAdder();
    private static final LongAdder MERGED = new LongAdder();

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

    /** One task per recipe; all tasks finish before the caller starts the sequential merge. */
    public static Batch precompute(ResourceLocation typeUid, IRecipeCategory category, Set hiddenRecipes,
                                   IIngredientManager ingredientManager, Set<RecipeIngredientRole> roles,
                                   List recipes) {
        long start = System.nanoTime();
        List<Precomputed> results = new ArrayList<>(recipes.size());
        int fails = 0;
        int skips = 0;
        if (!recipes.isEmpty()) {
            // Shared across categories: do NOT shut down here - endRegistration() owns the pool.
            ExecutorService executor = pool();
            List<Future<Precomputed>> futures = new ArrayList<>(recipes.size());
            for (Object recipe : recipes) {
                futures.add(executor.submit(() -> computeOne(recipe, category, hiddenRecipes, ingredientManager, roles)));
            }
            for (Future<Precomputed> future : futures) {
                Precomputed result;
                try {
                    result = future.get();
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    result = Precomputed.failed(interrupted);
                } catch (ExecutionException failed) {
                    result = Precomputed.failed(failed.getCause() == null ? failed : failed.getCause());
                }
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
        SKIPPED.add(skips);
        return new Batch(results, fails > 0, fails, skips, (System.nanoTime() - start) / 1_000_000L);
    }

    private static Precomputed computeOne(Object recipe, IRecipeCategory category, Set hiddenRecipes,
                                          IIngredientManager ingredientManager, Set<RecipeIngredientRole> roles) {
        try {
            if (hiddenRecipes.contains(recipe) || !category.isHandled(recipe)) {
                return Precomputed.skipped();
            }
            RecipeIngredientSupplier supplier =
                    IngredientSupplierHelper.getIngredientSupplier(recipe, category, ingredientManager, roles);
            IdentityHashMap<Object, Object> uids = new IdentityHashMap<>();
            for (RecipeIngredientRole role : roles) {
                for (ITypedIngredient<?> typed : supplier.getIngredients(role)) {
                    if (typed == null) {
                        continue;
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

    /** Installs one recipe's precomputed UIDs for the sequential merge of that recipe. */
    public static void installUids(Precomputed precomputed) {
        IdentityHashMap<Object, Object> overrides = UID_OVERRIDES.get();
        overrides.clear();
        if (precomputed.uids != null) {
            overrides.putAll(precomputed.uids);
        }
    }

    /** Removes all UID overrides for the current thread (always called in a finally block). */
    public static void clearUidOverrides() {
        UID_OVERRIDES.get().clear();
    }

    /** Redirect handler for the typed IIngredientHelper#getUid call in RecipeMap.addRecipeIngredient. */
    public static Object getUid(IIngredientHelper helper, ITypedIngredient typed, UidContext context) {
        IdentityHashMap<Object, Object> overrides = UID_OVERRIDES.get();
        if (overrides.containsKey(typed)) {
            return overrides.get(typed);
        }
        return helper.getUid(typed, context);
    }

    /** Defensive redirect handler for the Object overload (require=0 if it never matches). */
    public static Object getUid(IIngredientHelper helper, Object ingredient, UidContext context) {
        IdentityHashMap<Object, Object> overrides = UID_OVERRIDES.get();
        if (overrides.containsKey(ingredient)) {
            return overrides.get(ingredient);
        }
        return helper.getUid(ingredient, context);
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
                "M34 batches=%d precomputed=%d skipped=%d redone=%d failed=%d merged=%d blockedCategories=%d "
                        + "last[cat=%s recipes=%d total=%d categories=%d added=%d redone=%d skipped=%d failed=%d "
                        + "precomputeMs=%d counts=[%s] fingerprint=%016x] (compare ON vs OFF: total/recipes/counts/fp must match)",
                BATCHES.sum(), PRECOMPUTED.sum(), SKIPPED.sum(), REDONE.sum(), FAILED.sum(), MERGED.sum(), BLOCKED.size(),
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
