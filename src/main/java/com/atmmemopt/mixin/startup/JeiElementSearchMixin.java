package com.atmmemopt.mixin.startup;

import com.atmmemopt.AtmMemOpt;
import com.atmmemopt.opt.startup.JeiFilterOptHelper;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import mezz.jei.api.runtime.IIngredientManager;
import mezz.jei.common.config.SearchMode;
import mezz.jei.common.search.PrefixInfo;
import mezz.jei.common.search.PrefixedSearchable;
import mezz.jei.gui.ingredients.IListElement;
import mezz.jei.gui.ingredients.IListElementInfo;
import mezz.jei.gui.search.ElementPrefixParser;
import mezz.jei.gui.search.ElementSearch;
import mezz.jei.gui.search.ElementSearchIndex;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Module 8a: Parallelizes ElementSearch constructor index building and lazily builds
 * the TOOLTIPS index only when the user first performs a '$' tooltip search
 * (or a plain search when JEI tooltip search mode is ENABLED).
 */
@Mixin(value = ElementSearch.class, remap = false)
public abstract class JeiElementSearchMixin {
    @Shadow
    @Final
    private Map<PrefixInfo<IListElementInfo<?>, IListElement<?>>, PrefixedSearchable<IListElementInfo<?>, IListElement<?>>> prefixedSearchables;

    @Shadow
    @Final
    private ElementPrefixParser elementPrefixParser;

    @Shadow
    @Final
    private PrefixInfo<IListElementInfo<?>, IListElement<?>> noPrefix;

    @Shadow
    private void updateCombinedSearchables() {
        throw new AssertionError();
    }

    @Shadow
    private static PrefixedSearchable<IListElementInfo<?>, IListElement<?>> createSearchable(
            PrefixInfo<IListElementInfo<?>, IListElement<?>> prefixInfo,
            Collection<IListElementInfo<?>> elements
    ) {
        throw new AssertionError();
    }

    @Unique
    private boolean atmmemopt$parallelBuilt;

    /** Set when the invoker mixin is unavailable; every rebuild must then keep vanilla behaviour. */
    @Unique
    private boolean atmmemopt$vanillaRebuild;

    /* Volatile + guarded by synchronized(this) so concurrent first searches cannot double-build. */
    @Unique
    private volatile List<IListElementInfo<?>> atmmemopt$deferredTooltipElements;

    /**
     * M-04: {@code add()} calls that arrived after the construction-time snapshot was taken.
     * Kept separate from the snapshot so the placeholder-to-built storage swap cannot drop
     * them; merged into the built storage by {@link JeiFilterOptHelper#mergeDeferredSnapshot}.
     * Guarded by synchronized(this), like the snapshot itself.
     */
    @Unique
    private List<IListElementInfo<?>> atmmemopt$deferredPendingAdds;

    @Unique
    private volatile PrefixInfo<IListElementInfo<?>, IListElement<?>> atmmemopt$tooltipPrefix;

    @Unique
    private volatile long atmmemopt$deferredSnapshotNanos;

    /** True after the TTL discarded the snapshot; the next '$' search rebuilds from live elements. */
    @Unique
    private volatile boolean atmmemopt$ttlDiscarded;

    /** Live (non-copied) view of JEI's element infos captured at TTL discard time. */
    @Unique
    private Collection<IListElementInfo<?>> atmmemopt$liveElementInfos;

    @WrapOperation(
            method = "<init>(Lmezz/jei/gui/search/ElementPrefixParser;Ljava/util/Collection;Lmezz/jei/api/runtime/IIngredientManager;)V",
            at = @At(
                    value = "INVOKE",
                    target = "Lmezz/jei/gui/search/ElementSearch;rebuildSearchIndex(Lmezz/jei/gui/search/ElementSearchIndex;Ljava/util/Collection;)V"
            )
    )
    private void atmmemopt$parallelRebuildIndexes(
            ElementSearch instance,
            ElementSearchIndex index,
            Collection<IListElementInfo<?>> elements,
            Operation<Void> original
    ) {
        if (this.atmmemopt$vanillaRebuild) {
            original.call(instance, index, elements);
            return;
        }
        if (!this.atmmemopt$parallelBuilt) {
            this.atmmemopt$parallelBuilt = true;
            // instanceof guard: on JEI version drift the invoker mixin may be absent.
            // Fall back to vanilla index building for *every* rebuild call (the wrapper
            // otherwise suppresses all seven constructor-time rebuilds).
            if (!(this.elementPrefixParser instanceof JeiElementPrefixParserInvoker invoker)) {
                this.atmmemopt$vanillaRebuild = true;
                AtmMemOpt.LOGGER.warn("[AtmMemOpt] JEI ElementPrefixParser invoker unavailable; using vanilla search index building.");
                original.call(instance, index, elements);
                return;
            }
            try {
                this.atmmemopt$deferredTooltipElements = JeiFilterOptHelper.buildAllIndexesParallel(
                        invoker,
                        elements,
                        this.prefixedSearchables,
                        JeiElementSearchMixin::createSearchable
                );
                if (this.atmmemopt$deferredTooltipElements != null) {
                    this.atmmemopt$tooltipPrefix = invoker.atmmemopt$getPrefixInfo(ElementSearchIndex.TOOLTIPS);
                    this.atmmemopt$deferredSnapshotNanos = System.nanoTime();
                    this.atmmemopt$deferredPendingAdds = new ArrayList<>();
                    JeiFilterOptHelper.recordDeferredSnapshot(this.atmmemopt$deferredTooltipElements.size());
                }
            } catch (Throwable t) {
                this.atmmemopt$deferredTooltipElements = null;
                this.atmmemopt$deferredPendingAdds = null;
                JeiFilterOptHelper.recordDeferredConsumed();
                this.atmmemopt$vanillaRebuild = true;
                AtmMemOpt.LOGGER.error("[AtmMemOpt] Parallel JEI index building failed; using vanilla rebuilding.", t);
                original.call(instance, index, elements);
            }
        }
    }

    /** Lazy, main-thread-only TTL check (also called from add() so a stale snapshot stops growing). */
    @Unique
    private void atmmemopt$expireDeferredSnapshotIfTimedOut() {
        if (this.atmmemopt$deferredTooltipElements == null || this.atmmemopt$ttlDiscarded) {
            return;
        }
        if (!JeiFilterOptHelper.isDeferredSnapshotExpired(this.atmmemopt$deferredSnapshotNanos)) {
            return;
        }
        synchronized (this) {
            List<IListElementInfo<?>> deferred = this.atmmemopt$deferredTooltipElements;
            if (deferred == null
                    || !JeiFilterOptHelper.isDeferredSnapshotExpired(this.atmmemopt$deferredSnapshotNanos)) {
                return;
            }
            // Do not discard unless a live rebuild source exists, otherwise '$' search would
            // permanently lose tooltip search functionality.
            Collection<IListElementInfo<?>> live = JeiFilterOptHelper.getLiveElementInfos();
            if (live == null) {
                return;
            }
            this.atmmemopt$deferredTooltipElements = null;
            // TTL path is unchanged: the live JEI view already contains these entries.
            this.atmmemopt$deferredPendingAdds = null;
            this.atmmemopt$deferredSnapshotNanos = 0L;
            this.atmmemopt$ttlDiscarded = true;
            this.atmmemopt$liveElementInfos = live;
            JeiFilterOptHelper.recordDeferredDiscarded(deferred.size());
        }
    }

    @Inject(method = "getSearchResults", at = @At("HEAD"))
    private void atmmemopt$buildTooltipIndexOnDemand(
            ElementPrefixParser.TokenInfo tokenInfo,
            CallbackInfoReturnable<Set<IListElement<?>>> cir
    ) {
        atmmemopt$expireDeferredSnapshotIfTimedOut();
        if ((this.atmmemopt$deferredTooltipElements == null && !this.atmmemopt$ttlDiscarded)
                || tokenInfo == null || this.atmmemopt$tooltipPrefix == null) {
            return;
        }
        PrefixInfo<IListElementInfo<?>, IListElement<?>> tooltipPrefix = this.atmmemopt$tooltipPrefix;
        PrefixInfo<IListElementInfo<?>, IListElement<?>> prefix = tokenInfo.prefixInfo();
        boolean needsTooltips = prefix == tooltipPrefix
                || (prefix == this.noPrefix && tooltipPrefix.getMode() == SearchMode.ENABLED);
        if (!needsTooltips) {
            return;
        }
        // Atomic test-and-set: only one caller may build; concurrent searches wait here
        // and then observe the cleared deferred snapshot once the winner published the index.
        synchronized (this) {
            List<IListElementInfo<?>> snapshot = this.atmmemopt$deferredTooltipElements;
            Collection<IListElementInfo<?>> source;
            if (snapshot != null) {
                // M-04: include every add() seen since the snapshot was taken. Identity
                // dedupe prevents a duplicate entry when JEI also handed us the same info.
                source = JeiFilterOptHelper.mergeDeferredSnapshot(snapshot, this.atmmemopt$deferredPendingAdds);
            } else if (this.atmmemopt$ttlDiscarded && this.atmmemopt$liveElementInfos != null) {
                // TTL path: rebuild from JEI's live view, i.e. vanilla-equivalent behaviour.
                source = this.atmmemopt$liveElementInfos;
            } else {
                return;
            }
            long start = System.nanoTime();
            try {
                // Build into a local first: only publish a fully built index, and only
                // then clear the source so a failure can be retried later.
                PrefixedSearchable<IListElementInfo<?>, IListElement<?>> built = createSearchable(tooltipPrefix, source);
                this.prefixedSearchables.put(tooltipPrefix, built);
                this.updateCombinedSearchables();
                JeiFilterOptHelper.recordLazyTooltipBuild((System.nanoTime() - start) / 1_000_000L, source.size());
                JeiFilterOptHelper.recordDeferredConsumed();
                if (snapshot != null) {
                    this.atmmemopt$deferredTooltipElements = null;
                    this.atmmemopt$deferredPendingAdds = null;
                    this.atmmemopt$deferredSnapshotNanos = 0L;
                } else {
                    this.atmmemopt$ttlDiscarded = false;
                    this.atmmemopt$liveElementInfos = null;
                }
            } catch (Throwable t) {
                // Never propagate into JEI's ingredient-filter path. Keep the source
                // so the next '$' search retries the build.
                AtmMemOpt.LOGGER.warn("[AtmMemOpt] Failed to lazily build JEI TOOLTIPS index; will retry on next search.", t);
            }
        }
        /*
         * Former LIMITATION (A3): the deferred build used only the construction-time
         * snapshot, so add() calls made after the snapshot was taken were dropped when
         * the placeholder storage was replaced. Instead of merging opaque JEI search
         * storages (JEI's ISearchStorage has no copy-all API), those calls are tracked in
         * atmmemopt$deferredPendingAdds and rebuilt together with the snapshot above.
         * The TTL path still rebuilds from JEI's live view and is unaffected.
         */
    }

    // Must inject at HEAD, not TAIL: some JEI builds are R8-compiled and reuse parameter
    // local slots before return, which can cause a JVM VerifyError for a TAIL callback.
    @Inject(method = "add", at = @At("HEAD"), require = 0)
    private void atmmemopt$syncDeferredAdd(
            IListElementInfo<?> info,
            IIngredientManager ingredientManager,
            CallbackInfo ci
    ) {
        atmmemopt$expireDeferredSnapshotIfTimedOut();
        synchronized (this) {
            List<IListElementInfo<?>> deferred = this.atmmemopt$deferredTooltipElements;
            List<IListElementInfo<?>> pending = this.atmmemopt$deferredPendingAdds;
            if (deferred != null && pending != null && info != null) {
                // Do not mutate the snapshot: the deferred build reads it while holding
                // this lock, and the placeholder storage would not see later edits anyway.
                pending.add(info);
                JeiFilterOptHelper.recordDeferredSnapshotAdd(deferred.size() + pending.size());
            }
        }
    }

    // Clear only AFTER a successful TOOLTIPS rebuild. Clearing at HEAD of rebuildSearchIndexes
    // removed the snapshot / live-view fallback when JEI's rebuild threw, and '$' tooltip search
    // then stayed empty for the session. WrapOperation calls the original first (so a failed
    // rebuild keeps the fallback) and captures arguments at the call site instead of reading
    // possibly reused locals at RETURN (the R8 concern described above).
    @WrapOperation(
            method = "rebuildSearchIndexes",
            at = @At(
                    value = "INVOKE",
                    target = "Lmezz/jei/gui/search/ElementSearch;rebuildSearchIndex(Lmezz/jei/gui/search/ElementSearchIndex;Ljava/util/Collection;)V"
            ),
            require = 0
    )
    private void atmmemopt$clearDeferredOnSuccessfulRebuild(
            ElementSearch instance,
            ElementSearchIndex index,
            Collection<IListElementInfo<?>> elements,
            Operation<Void> original
    ) {
        original.call(instance, index, elements);
        if (index == ElementSearchIndex.TOOLTIPS) {
            synchronized (this) {
                this.atmmemopt$deferredTooltipElements = null;
                this.atmmemopt$deferredPendingAdds = null;
                this.atmmemopt$deferredSnapshotNanos = 0L;
                this.atmmemopt$ttlDiscarded = false;
                this.atmmemopt$liveElementInfos = null;
                JeiFilterOptHelper.recordDeferredConsumed();
            }
        }
    }
}
