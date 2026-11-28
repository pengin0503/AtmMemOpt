package com.atmmemopt.opt.render;

import com.atmmemopt.config.AtmMemOptConfig;
import net.minecraft.client.Camera;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.entity.BeaconBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.ConduitBlockEntity;
import net.minecraft.world.level.block.entity.StructureBlockEntity;
import net.minecraft.world.level.block.entity.TheEndGatewayBlockEntity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.lang.ref.WeakReference;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;

/**
 * Module 9a: distance culling for BlockEntityRenderer dispatch.
 *
 * Phase 5 improvements:
 * - Caches config distance & whitelist patterns and refreshes on ModConfigEvent.Reloading.
 * - Tracks per-BlockEntity-class rendered vs culled counts for /atmmemopt diag ber.
 *
 * The culling arithmetic itself performs no allocations (field reads + primitive math),
 * but the exemption checks below may call renderer-provided methods; whitelisted
 * renderers are therefore skipped first and the bounding-box check runs only for
 * block entities that are actually beyond the culling distance.
 *
 * Exemptions:
 * - vanilla long-range BEs (Beacon, EndGateway, Structure, Conduit) - config independent;
 * - renderers with shouldRenderOffScreen() == true;
 * - renderers declaring getViewDistance() > 64 (the vanilla default);
 * - renderers whose getRenderBoundingBox() is AABB.INFINITE;
 * - BE or renderer class names matching the current berCullingWhitelist patterns.
 */
public final class BerCullingHelper {
    private static final int VANILLA_DEFAULT_VIEW_DISTANCE = 64;

    private static final LongAdder CULLED_COUNT = new LongAdder();
    private static final LongAdder SHADOW_CULLED_COUNT = new LongAdder();
    private static final LongAdder RENDERED_COUNT = new LongAdder();

    private static volatile int cachedMaxDist = 48;
    private static volatile double cachedMaxDistSq = 48.0D * 48.0D;
    private static volatile int cachedShadowMaxDist = 24;
    private static volatile double cachedShadowMaxDistSq = 24.0D * 24.0D;
    private static volatile List<? extends String> cachedWhitelist = List.of();
    private static volatile boolean configLoaded = false;

    /** Sentinel renderer class for BEs whose renderer is null (keeps the composite key semantics). */
    private static final Class<?> NULL_RENDERER_CLASS = Void.class;

    private static final LongAdder WHITELIST_EVALUATIONS = new LongAdder();

    /**
     * Two-level ClassValue: outer key is the BlockEntity class, inner key is the renderer
     * class. This preserves renderer-aware whitelist matching without a strong Class map
     * or a per-call WhitelistKey allocation. Replaced on config reload to invalidate
     * cached classifications.
     */
    private static volatile ClassValue<ClassValue<Boolean>> whitelistCache = createWhitelistCache();

    private static final ConcurrentHashMap<Class<?>, BerStats> CLASS_STATS = new ConcurrentHashMap<>();

    /** Fast O(1) JVM-intrinsic stats lookup replacing per-render ConcurrentHashMap.get(Class). */
    private static volatile ClassValue<BerStats> statsCache = createStatsCache();

    private static ClassValue<BerStats> createStatsCache() {
        return new ClassValue<>() {
            @Override
            protected BerStats computeValue(Class<?> type) {
                return CLASS_STATS.computeIfAbsent(type, k -> new BerStats());
            }
        };
    }

    private static ClassValue<ClassValue<Boolean>> createWhitelistCache() {
        return new ClassValue<>() {
            @Override
            protected ClassValue<Boolean> computeValue(Class<?> blockEntityClass) {
                return new RendererClassValue(blockEntityClass);
            }
        };
    }

    /**
     * Inner ClassValue keyed by renderer class. The BlockEntity class is held weakly:
     * ClassValue values are pinned by the Class that owns the entry, so a strong reference
     * here would form a key -> value -> key cycle that pins the BlockEntity class (and its
     * ClassLoader) forever. A cleared weak reference simply yields a non-whitelisted result.
     */
    private static final class RendererClassValue extends ClassValue<Boolean> {
        private final WeakReference<Class<?>> blockEntityClassRef;

        RendererClassValue(Class<?> blockEntityClass) {
            this.blockEntityClassRef = new WeakReference<>(blockEntityClass);
        }

        @Override
        protected Boolean computeValue(Class<?> rendererClass) {
            Class<?> blockEntityClass = blockEntityClassRef.get();
            if (blockEntityClass == null) {
                return Boolean.FALSE;
            }
            WHITELIST_EVALUATIONS.increment();
            return computeWhitelisted(
                    blockEntityClass,
                    rendererClass == NULL_RENDERER_CLASS ? null : rendererClass
            );
        }
    }

    private BerCullingHelper() {
    }

    /**
     * Refreshes cached distance and clears whitelist classification cache.
     * Called on ModConfigEvent.Loading and ModConfigEvent.Reloading.
     */
    public static void refreshConfig() {
        if (!AtmMemOptConfig.isSpecLoaded()) {
            return;
        }
        try {
            int dist = AtmMemOptConfig.BER_CULLING_DISTANCE.get();
            int shadowDist = AtmMemOptConfig.BER_SHADOW_CULLING_DISTANCE.get();
            cachedMaxDist = dist;
            cachedMaxDistSq = (double) dist * (double) dist;
            cachedShadowMaxDist = shadowDist;
            cachedShadowMaxDistSq = shadowDist > 0 ? (double) shadowDist * (double) shadowDist : 0.0D;
            cachedWhitelist = List.copyOf(AtmMemOptConfig.BER_CULLING_WHITELIST.get());
            whitelistCache = createWhitelistCache();
            configLoaded = true;
        } catch (IllegalStateException ignored) {
            // Config spec not yet loaded
        }
    }

    private static void ensureConfigLoaded() {
        if (!configLoaded && AtmMemOptConfig.isSpecLoaded()) {
            refreshConfig();
        }
    }

    /** Both the block entity class and the renderer class take part in whitelist matching. */
    private static boolean isWhitelisted(Class<?> blockEntityClass, Class<?> rendererClass) {
        ClassValue<Boolean> byRenderer = whitelistCache.get(blockEntityClass);
        return byRenderer.get(rendererClass != null ? rendererClass : NULL_RENDERER_CLASS);
    }

    private static boolean computeWhitelisted(Class<?> blockEntityClass, Class<?> rendererClass) {
        if (BeaconBlockEntity.class.isAssignableFrom(blockEntityClass)
                || TheEndGatewayBlockEntity.class.isAssignableFrom(blockEntityClass)
                || StructureBlockEntity.class.isAssignableFrom(blockEntityClass)
                || ConduitBlockEntity.class.isAssignableFrom(blockEntityClass)) {
            return true;
        }
        String beName = blockEntityClass.getName();
        String rendererName = rendererClass != null ? rendererClass.getName() : null;
        // Use the cached (reload-refreshed) patterns; simple loop, the list is small.
        List<? extends String> patterns = cachedWhitelist;
        for (String pattern : patterns) {
            if (pattern != null && !pattern.isEmpty()
                    && (beName.contains(pattern) || (rendererName != null && rendererName.contains(pattern)))) {
                return true;
            }
        }
        return false;
    }

    private static <E extends BlockEntity> boolean hasInfiniteRenderBox(BlockEntityRenderer<E> renderer, E blockEntity) {
        try {
            return renderer.getRenderBoundingBox(blockEntity) == AABB.INFINITE;
        } catch (Throwable t) {
            // A renderer we cannot query is a renderer we must not cull.
            return true;
        }
    }

    /**
     * Distance-first hot path: ~98.8% of BlockEntities are within range, so checking pure
     * primitive squared distance BEFORE getRenderer() / whitelist / shouldRenderOffScreen()
     * eliminates millions of HashMap and virtual calls on the render thread.
     */
    public static <E extends BlockEntity> boolean shouldCull(
            E blockEntity,
            BlockEntityRenderDispatcher dispatcher,
            Camera camera
    ) {
        if (blockEntity == null || camera == null) {
            return false;
        }
        ensureConfigLoaded();

        BlockPos pos = blockEntity.getBlockPos();
        Vec3 cam = camera.getPosition();
        double dx = (pos.getX() + 0.5D) - cam.x;
        double dy = (pos.getY() + 0.5D) - cam.y;
        double dz = (pos.getZ() + 0.5D) - cam.z;
        double distSq = dx * dx + dy * dy + dz * dz;

        boolean shadowPass = cachedShadowMaxDist > 0 && IrisShadowStateBridge.isShadowPassActive();
        double effectiveMaxDistSq = shadowPass
                ? Math.min(cachedMaxDistSq, cachedShadowMaxDistSq)
                : cachedMaxDistSq;

        Class<?> type = blockEntity.getClass();
        if (distSq <= effectiveMaxDistSq) {
            recordRendered(type);
            return false;
        }

        // Only far BlockEntities (~1.2%) pay for getRenderer() + exemption checks.
        BlockEntityRenderer<E> renderer = dispatcher != null ? dispatcher.getRenderer(blockEntity) : null;
        if (renderer == null) {
            return true;
        }
        if (isWhitelisted(type, renderer.getClass())
                || renderer.shouldRenderOffScreen(blockEntity)
                || renderer.getViewDistance() > VANILLA_DEFAULT_VIEW_DISTANCE
                || hasInfiniteRenderBox(renderer, blockEntity)) {
            recordRendered(type);
            return false;
        }

        CULLED_COUNT.increment();
        if (shadowPass) {
            SHADOW_CULLED_COUNT.increment();
        }
        getOrCreateStats(type).culled.increment();
        return true;
    }

    public static <E extends BlockEntity> boolean shouldCull(
            E blockEntity,
            BlockEntityRenderer<E> renderer,
            Camera camera
    ) {
        if (blockEntity == null || camera == null) {
            return false;
        }
        ensureConfigLoaded();

        BlockPos pos = blockEntity.getBlockPos();
        Vec3 cam = camera.getPosition();
        double dx = (pos.getX() + 0.5D) - cam.x;
        double dy = (pos.getY() + 0.5D) - cam.y;
        double dz = (pos.getZ() + 0.5D) - cam.z;
        double distSq = dx * dx + dy * dy + dz * dz;

        boolean shadowPass = cachedShadowMaxDist > 0 && IrisShadowStateBridge.isShadowPassActive();
        double effectiveMaxDistSq = shadowPass
                ? Math.min(cachedMaxDistSq, cachedShadowMaxDistSq)
                : cachedMaxDistSq;

        Class<?> type = blockEntity.getClass();
        if (distSq <= effectiveMaxDistSq) {
            recordRendered(type);
            return false;
        }

        if (isWhitelisted(type, renderer != null ? renderer.getClass() : null)
                || (renderer != null && renderer.shouldRenderOffScreen(blockEntity))
                || (renderer != null && renderer.getViewDistance() > VANILLA_DEFAULT_VIEW_DISTANCE)
                || (renderer != null && hasInfiniteRenderBox(renderer, blockEntity))) {
            recordRendered(type);
            return false;
        }

        CULLED_COUNT.increment();
        if (shadowPass) {
            SHADOW_CULLED_COUNT.increment();
        }
        getOrCreateStats(type).culled.increment();
        return true;
    }

    private static void recordRendered(Class<?> type) {
        RENDERED_COUNT.increment();
        statsCache.get(type).rendered.increment();
    }

    private static BerStats getOrCreateStats(Class<?> type) {
        return statsCache.get(type);
    }

    public static int getCachedMaxDist() {
        ensureConfigLoaded();
        return cachedMaxDist;
    }

    public static long getCulledCount() {
        return CULLED_COUNT.sum();
    }

    public static long getShadowCulledCount() {
        return SHADOW_CULLED_COUNT.sum();
    }

    public static int getCachedShadowMaxDist() {
        ensureConfigLoaded();
        return cachedShadowMaxDist;
    }

    public static long getRenderedCount() {
        return RENDERED_COUNT.sum();
    }

    /** Drops strong Class keys from diagnostic stats (e.g. on logout/world stop) without resetting totals. */
    public static void clearClassStats() {
        CLASS_STATS.clear();
        statsCache = createStatsCache();
    }

    public static int getClassStatsSize() {
        return CLASS_STATS.size();
    }

    /**
     * Number of whitelist classifications actually computed. ClassValue does not expose its
     * entry count; each computation corresponds to one newly cached (BE, renderer) pair.
     */
    public static long getWhitelistCacheEvaluations() {
        return WHITELIST_EVALUATIONS.sum();
    }

    public static void resetDiag() {
        clearClassStats();
        CULLED_COUNT.reset();
        SHADOW_CULLED_COUNT.reset();
        RENDERED_COUNT.reset();
    }

    public static List<BerDiagSnapshot> getTopBerStats(int limit) {
        ensureConfigLoaded();
        return CLASS_STATS.entrySet().stream()
                .map(e -> {
                    Class<?> cls = e.getKey();
                    long rendered = e.getValue().rendered.sum();
                    long culled = e.getValue().culled.sum();
                    return new BerDiagSnapshot(
                            cls.getName(),
                            rendered,
                            culled,
                            isWhitelisted(cls, null)
                    );
                })
                .sorted(Comparator.comparingLong((BerDiagSnapshot s) -> s.rendered() + s.culled()).reversed())
                .limit(limit)
                .toList();
    }

    private static final class BerStats {
        final LongAdder rendered = new LongAdder();
        final LongAdder culled = new LongAdder();
    }

    public record BerDiagSnapshot(String className, long rendered, long culled, boolean whitelisted) {
    }
}
