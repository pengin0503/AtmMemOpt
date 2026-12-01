package com.atmmemopt.mixin.tags;

import com.atmmemopt.AtmMemOpt;
import com.atmmemopt.opt.startup.TagLoaderPreparseHelper;
import com.atmmemopt.opt.startup.TagLoaderPreparseSession;
import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.Dynamic;
import net.minecraft.resources.FileToIdConverter;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.tags.TagFile;
import net.minecraft.tags.TagLoader;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.Reader;
import java.util.List;
import java.util.Map;

/**
 * Module 48 (default ON): parallel <em>file parsing</em> for {@link TagLoader#load}.
 *
 * <p>Only the per-resource JSON/{@link TagFile} parse is moved to the shared bounded worker
 * pool. The vanilla {@code load} loop still runs unmodified and remains the only code that
 * applies {@code replace}, removals, source-pack ids and the map insertion order; the mixin
 * substitutes one call site at a time only when the input identity still matches. Any
 * mismatch, exception or doubt leaves that item to the exact stock body. {@code build},
 * {@code loadAndBuild}, the {@code PreparationBarrier}, {@code apply},
 * {@code updateRegistryTags()} and the {@code CREATE_NEW -> FAIL} flip are untouched.
 *
 * <p>Replay is fail-closed at four layers, each of which can be missing independently:
 * <ol>
 *   <li>{@code listMatchingResourceStacks}: substitute the pre-scanned listing only when the
 *       fresh listing is key-, size-, pack-identity- and order-identical;</li>
 *   <li>{@code Resource.openAsReader}: wrap only resources whose exact file outcome is
 *       replayable; failed/unmatched files keep the plain stock reader;</li>
 *   <li>{@code JsonParser.parseReader}: serve the cached JSON only from a marked reader;</li>
 *   <li>{@code TagFile.CODEC.parse}: serve the cached {@link TagFile} only for the exact codec
 *       and the exact cached JSON instance.</li>
 * </ol>
 *
 * <p>No worker touches {@code TagManager.results}, registries, tags, {@code ConditionContext},
 * the profiler or static caches.
 */
@SuppressWarnings({"rawtypes", "unchecked"})
@Mixin(TagLoader.class)
public abstract class TagLoaderLoadPreparseMixin {
    @Unique
    private static final String ATMMEMOPT$LOAD =
            "load(Lnet/minecraft/server/packs/resources/ResourceManager;)Ljava/util/Map;";

    @Shadow
    @Final
    private String directory;

    /** Per-load session, scoped to the thread running the vanilla sequential load. */
    @Unique
    private static final ThreadLocal<TagLoaderPreparseSession> ATMMEMOPT$ACTIVE_PREPARSE =
            new ThreadLocal<>();

    /** Per-thread "a caller interrupt was cleared and must be restored" flag. */
    @Unique
    private static final ThreadLocal<Boolean> ATMMEMOPT$RESTORE_INTERRUPT =
            ThreadLocal.withInitial(() -> false);

    @Inject(method = ATMMEMOPT$LOAD, at = @At("HEAD"), require = 0)
    private void atmmemopt$preparseBeforeLoad(
            ResourceManager manager, CallbackInfoReturnable<Map> cir) {
        // Clear any stale session left by an uncaught Error in an earlier load.
        ATMMEMOPT$ACTIVE_PREPARSE.remove();
        ATMMEMOPT$RESTORE_INTERRUPT.remove();
        if (!TagLoaderPreparseHelper.isEnabled()) {
            return;
        }
        try {
            TagLoaderPreparseSession.Build build = TagLoaderPreparseSession.build(
                    FileToIdConverter.json(this.directory), manager, true);
            if (build.session != null) {
                ATMMEMOPT$ACTIVE_PREPARSE.set(build.session);
            }
            if (build.restoreInterrupt) {
                ATMMEMOPT$RESTORE_INTERRUPT.set(true);
            }
        } catch (RuntimeException failure) {
            // Any setup doubt: no session, so the exact vanilla load runs with no substitution
            // (the four hooks all call through to the original when the thread-local is absent).
            ATMMEMOPT$ACTIVE_PREPARSE.remove();
            TagLoaderPreparseHelper.debug(
                    "[AtmMemOpt] M48: pre-parse setup failed; using the exact vanilla TagLoader.load.", failure);
            TagLoaderPreparseHelper.recordSessionAborted();
        }
    }

    @WrapMethod(method = ATMMEMOPT$LOAD, require = 0)
    private Map atmmemopt$ensureLoadCleanup(
            ResourceManager manager, Operation<Map> original) {
        try {
            return original.call(manager);
        } finally {
            atmmemopt$cleanupAfterLoad();
        }
    }

    @Unique
    private static void atmmemopt$cleanupAfterLoad() {
        TagLoaderPreparseSession session = ATMMEMOPT$ACTIVE_PREPARSE.get();
        ATMMEMOPT$ACTIVE_PREPARSE.remove();
        if (session != null) {
            // Per-registry detail only in diagnostics mode; otherwise keep the reload log quiet.
            if (TagLoaderPreparseHelper.isDiagnosticsEnabled()) {
                AtmMemOpt.LOGGER.info(
                        "[AtmMemOpt] M48 TagLoader.load pre-parse: files={} preparsed={} replayed={} "
                                + "redone={} failed={} conditionFallbacks={} listingChecks={} listingMismatches={}",
                        session.totalResources(), session.preParsedCount(), session.replayedCount(),
                        session.redoneCount(), session.failedCount(), session.conditionFallbacksCount(),
                        session.listingChecks(), session.listingMismatches());
            } else {
                AtmMemOpt.LOGGER.debug(
                        "[AtmMemOpt] M48 TagLoader.load pre-parse: files={} preparsed={} replayed={} "
                                + "redone={} failed={} conditionFallbacks={} listingChecks={} listingMismatches={}",
                        session.totalResources(), session.preParsedCount(), session.replayedCount(),
                        session.redoneCount(), session.failedCount(), session.conditionFallbacksCount(),
                        session.listingChecks(), session.listingMismatches());
            }
        }
        // Restore the interrupt on exactly the thread whose clear was recorded, and always
        // remove the value so nothing leaks into a later load on the same thread.
        boolean restoreInterrupt = Boolean.TRUE.equals(ATMMEMOPT$RESTORE_INTERRUPT.get());
        ATMMEMOPT$RESTORE_INTERRUPT.remove();
        if (restoreInterrupt) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * The one listing call inside {@code load}. The fresh listing is always produced first by
     * the original; it is replaced by the pre-scanned listing only on exact identity/order
     * match, which is what lets the reader hook match exact {@link Resource} instances.
     */
    @WrapOperation(
            method = ATMMEMOPT$LOAD,
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/resources/FileToIdConverter;"
                            + "listMatchingResourceStacks(Lnet/minecraft/server/packs/resources/ResourceManager;)"
                            + "Ljava/util/Map;"
            ),
            require = 0
    )
    private Map<ResourceLocation, List<Resource>> atmmemopt$replayListing(
            FileToIdConverter converter, ResourceManager manager,
            Operation<Map<ResourceLocation, List<Resource>>> original) {
        Map<ResourceLocation, List<Resource>> fresh = original.call(converter, manager);
        TagLoaderPreparseSession session = ATMMEMOPT$ACTIVE_PREPARSE.get();
        return session == null ? fresh : session.replayListingOr(fresh);
    }

    /**
     * Marks the reader with its exact per-file outcome. Items without a replayable outcome get
     * the plain reader, so the stock JSON parse and codec decode re-run byte-for-byte.
     */
    @WrapOperation(
            method = ATMMEMOPT$LOAD,
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/server/packs/resources/Resource;openAsReader()Ljava/io/BufferedReader;"
            ),
            require = 0
    )
    private BufferedReader atmmemopt$markReader(
            Resource resource, Operation<BufferedReader> original) throws IOException {
        BufferedReader reader = original.call(resource);
        TagLoaderPreparseSession session = ATMMEMOPT$ACTIVE_PREPARSE.get();
        return session == null ? reader : session.markReader(resource, reader);
    }

    /** Serves the cached JSON only for a marked replayable resource. */
    @WrapOperation(
            method = ATMMEMOPT$LOAD,
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/google/gson/JsonParser;"
                            + "parseReader(Ljava/io/Reader;)Lcom/google/gson/JsonElement;"
            ),
            require = 0
    )
    private static JsonElement atmmemopt$replayJson(
            Reader reader, Operation<JsonElement> original) {
        return TagLoaderPreparseSession.replayJson(
                ATMMEMOPT$ACTIVE_PREPARSE.get(), reader, () -> original.call(reader));
    }

    /** Serves the cached immutable TagFile only for the exact codec and cached JSON identity. */
    @WrapOperation(
            method = ATMMEMOPT$LOAD,
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/mojang/serialization/Codec;parse("
                            + "Lcom/mojang/serialization/Dynamic;)"
                            + "Lcom/mojang/serialization/DataResult;"
            ),
            require = 0
    )
    private <T> DataResult<T> atmmemopt$replayTagFile(
            Codec<T> codec, Dynamic<JsonElement> input,
            Operation<DataResult<T>> original) {
        TagFile tagFile = TagLoaderPreparseSession.replayTagFileOrNull(
                ATMMEMOPT$ACTIVE_PREPARSE.get(), codec, input);
        if (tagFile != null) {
            return (DataResult<T>) (DataResult<?>) DataResult.success(tagFile);
        }
        return original.call(codec, input);
    }
}
