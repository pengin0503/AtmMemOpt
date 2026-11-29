package com.atmmemopt.opt.render;

import com.atmmemopt.config.AtmMemOptConfig;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.entity.boss.enderdragon.EnderDragon;
import net.minecraft.world.entity.boss.wither.WitherBoss;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;

import java.util.Comparator;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;

/**
 * Module 9d: Zero-allocation distance culling for EntityRenderDispatcher#shouldRender,
 * with separate tighter limits for ItemEntity and ExperienceOrb and automatic exclusion
 * of players, bosses, noCulling entities, and configurable class whitelist patterns.
 */
public final class EntityCullingHelper {
    private static final LongAdder CULLED_COUNT = new LongAdder();
    private static final LongAdder SHADOW_PASS_CULLED_COUNT = new LongAdder();
    private static final LongAdder BLOB_SHADOWS_CULLED = new LongAdder();
    private static final LongAdder NAME_TAGS_CULLED = new LongAdder();
    private static final LongAdder RENDERED_COUNT = new LongAdder();

    private static volatile int cachedGeneralDist = 64;
    private static volatile double cachedGeneralDistSq = 64.0D * 64.0D;
    private static volatile int cachedItemDist = 32;
    private static volatile double cachedItemDistSq = 32.0D * 32.0D;
    private static volatile int cachedXpDist = 24;
    private static volatile double cachedXpDistSq = 24.0D * 24.0D;
    private static volatile int cachedShadowPassDist = 32;
    private static volatile double cachedShadowPassDistSq = 32.0D * 32.0D;
    private static volatile int cachedBlobShadowDist = 24;
    private static volatile double cachedBlobShadowDistSq = 24.0D * 24.0D;
    private static volatile double cachedSmallBlobShadowDistSq = 12.0D * 12.0D;
    private static volatile boolean cachedIrisBlobShadowSkip = true;
    private static volatile List<? extends String> cachedWhitelist = List.of();
    private static volatile boolean configLoaded = false;

    private static final LongAdder WHITELIST_EVALUATIONS = new LongAdder();

    /** Class-keyed whitelist cache with weak class keys, replaced on config reload. */
    private static volatile ClassValue<Boolean> whitelistCache = createWhitelistCache();

    private static final ConcurrentHashMap<Class<?>, EntityStats> CLASS_STATS = new ConcurrentHashMap<>();

    /** Fast O(1) JVM-intrinsic stats lookup replacing per-render ConcurrentHashMap.get(Class). */
    private static volatile ClassValue<EntityStats> statsCache = createStatsCache();

    private static ClassValue<EntityStats> createStatsCache() {
        return new ClassValue<>() {
            @Override
            protected EntityStats computeValue(Class<?> type) {
                return CLASS_STATS.computeIfAbsent(type, k -> new EntityStats());
            }
        };
    }

    private static ClassValue<Boolean> createWhitelistCache() {
        return new ClassValue<>() {
            @Override
            protected Boolean computeValue(Class<?> type) {
                WHITELIST_EVALUATIONS.increment();
                return computeWhitelisted(type);
            }
        };
    }

    private EntityCullingHelper() {
    }

    public static void refreshConfig() {
        if (!AtmMemOptConfig.isSpecLoaded()) {
            return;
        }
        try {
            int general = AtmMemOptConfig.ENTITY_CULLING_DISTANCE.get();
            int item = AtmMemOptConfig.ITEM_ENTITY_CULLING_DISTANCE.get();
            int xp = AtmMemOptConfig.XP_ORB_CULLING_DISTANCE.get();
            int shadowPass = AtmMemOptConfig.ENTITY_SHADOW_PASS_CULLING_DISTANCE.get();
            int blobShadow = AtmMemOptConfig.ENTITY_BLOB_SHADOW_DISTANCE.get();
            cachedGeneralDist = general;
            cachedGeneralDistSq = (double) general * (double) general;
            cachedItemDist = item;
            cachedItemDistSq = (double) item * (double) item;
            cachedXpDist = xp;
            cachedXpDistSq = (double) xp * (double) xp;
            cachedShadowPassDist = shadowPass;
            cachedShadowPassDistSq = shadowPass > 0 ? (double) shadowPass * (double) shadowPass : 0.0D;
            cachedBlobShadowDist = blobShadow;
            cachedBlobShadowDistSq = blobShadow > 0 ? (double) blobShadow * (double) blobShadow : 0.0D;
            double smallBlob = blobShadow * 0.5D;
            cachedSmallBlobShadowDistSq = blobShadow > 0 ? smallBlob * smallBlob : 0.0D;
            cachedIrisBlobShadowSkip = AtmMemOptConfig.ENABLE_IRIS_BLOB_SHADOW_SKIP.get();
            cachedWhitelist = List.copyOf(AtmMemOptConfig.ENTITY_CULLING_WHITELIST.get());
            whitelistCache = createWhitelistCache();
            configLoaded = true;
        } catch (IllegalStateException ignored) {
        }
    }

    private static void ensureConfigLoaded() {
        if (!configLoaded && AtmMemOptConfig.isSpecLoaded()) {
            refreshConfig();
        }
    }

    private static boolean isWhitelisted(Class<?> type) {
        return whitelistCache.get(type);
    }

    private static boolean computeWhitelisted(Class<?> type) {
        if (Player.class.isAssignableFrom(type)
                || EnderDragon.class.isAssignableFrom(type)
                || WitherBoss.class.isAssignableFrom(type)) {
            return true;
        }
        String className = type.getName();
        List<? extends String> patterns = cachedWhitelist;
        for (String pattern : patterns) {
            if (pattern != null && !pattern.isEmpty() && className.contains(pattern)) {
                return true;
            }
        }
        return false;
    }

    public static boolean shouldCull(Entity entity, double camX, double camY, double camZ) {
        if (entity == null) {
            return false;
        }
        ensureConfigLoaded();

        Class<?> type = entity.getClass();
        boolean shadowPass = cachedShadowPassDist > 0 && IrisShadowStateBridge.isShadowPassActive();
        double maxDistSq;
        if (entity instanceof ItemEntity) {
            maxDistSq = shadowPass ? Math.min(cachedItemDistSq, 144.0D) : cachedItemDistSq;
        } else if (entity instanceof ExperienceOrb) {
            maxDistSq = shadowPass ? Math.min(cachedXpDistSq, 144.0D) : cachedXpDistSq;
        } else {
            maxDistSq = shadowPass ? Math.min(cachedGeneralDistSq, cachedShadowPassDistSq) : cachedGeneralDistSq;
        }

        // Distance-first fast path: skip whitelist check for the majority of nearby entities.
        double dx = entity.getX() - camX;
        double dy = entity.getY() - camY;
        double dz = entity.getZ() - camZ;
        if ((dx * dx + dy * dy + dz * dz) <= maxDistSq) {
            recordRendered(type);
            return false;
        }

        if (entity.noCulling || isWhitelisted(type)) {
            recordRendered(type);
            return false;
        }

        CULLED_COUNT.increment();
        if (shadowPass) {
            SHADOW_PASS_CULLED_COUNT.increment();
        }
        statsCache.get(type).culled.increment();
        return true;
    }

    /** Fast check when Iris shaders are active: avoids Minecraft/Camera lookup per entity. */
    public static boolean shouldSkipAllBlobShadows() {
        ensureConfigLoaded();
        if (cachedIrisBlobShadowSkip && IrisShadowStateBridge.isShaderPackInUse()) {
            BLOB_SHADOWS_CULLED.increment();
            return true;
        }
        return false;
    }

    /**
     * Skips vanilla EntityRenderDispatcher#renderShadow (3x3 block shape lookups + quad emission)
     * for distant entities and tiny drops, saving both Render-thread CPU and GPU bandwidth.
     */
    public static boolean shouldCullBlobShadow(Entity entity, double camX, double camY, double camZ) {
        if (entity == null) {
            return false;
        }
        ensureConfigLoaded();
        if (cachedIrisBlobShadowSkip && IrisShadowStateBridge.isShaderPackInUse()) {
            BLOB_SHADOWS_CULLED.increment();
            return true;
        }
        if (cachedBlobShadowDist <= 0) {
            return false;
        }
        double limitSq = (entity instanceof ItemEntity || entity instanceof ExperienceOrb)
                ? cachedSmallBlobShadowDistSq
                : cachedBlobShadowDistSq;
        double dx = entity.getX() - camX;
        double dy = entity.getY() - camY;
        double dz = entity.getZ() - camZ;
        if ((dx * dx + dy * dy + dz * dz) > limitSq) {
            BLOB_SHADOWS_CULLED.increment();
            return true;
        }
        return false;
    }

    public static long getShadowPassCulledCount() {
        return SHADOW_PASS_CULLED_COUNT.sum();
    }

    public static long getBlobShadowsCulledCount() {
        return BLOB_SHADOWS_CULLED.sum();
    }

    /**
     * Nameplate culling keeps its historical 32-block radius by default, but honours a
     * tighter general entityCullingDistance. A non-positive general distance is not a
     * valid spec value (min 16), so it falls back to 32 rather than culling everything.
     */
    public static double getNameTagMaxDistSq() {
        ensureConfigLoaded();
        double limit = cachedGeneralDist > 0 ? Math.min(32.0D, (double) cachedGeneralDist) : 32.0D;
        return limit * limit;
    }

    public static void recordNameTagCulled() {
        NAME_TAGS_CULLED.increment();
    }

    public static long getNameTagsCulledCount() {
        return NAME_TAGS_CULLED.sum();
    }

    private static void recordRendered(Class<?> type) {
        RENDERED_COUNT.increment();
        statsCache.get(type).rendered.increment();
    }

    /** Drops strong Class keys from diagnostic stats (e.g. on logout/world stop) without resetting totals. */
    public static void clearClassStats() {
        CLASS_STATS.clear();
        statsCache = createStatsCache();
    }

    public static int getCachedGeneralDist() {
        ensureConfigLoaded();
        return cachedGeneralDist;
    }

    public static int getCachedItemDist() {
        ensureConfigLoaded();
        return cachedItemDist;
    }

    public static int getCachedXpDist() {
        ensureConfigLoaded();
        return cachedXpDist;
    }

    public static long getCulledCount() {
        return CULLED_COUNT.sum();
    }

    public static long getRenderedCount() {
        return RENDERED_COUNT.sum();
    }

    public static int getClassStatsSize() {
        return CLASS_STATS.size();
    }

    /** Number of whitelist classifications actually computed (one per newly cached class). */
    public static long getWhitelistCacheEvaluations() {
        return WHITELIST_EVALUATIONS.sum();
    }

    public static void resetDiag() {
        clearClassStats();
        CULLED_COUNT.reset();
        SHADOW_PASS_CULLED_COUNT.reset();
        BLOB_SHADOWS_CULLED.reset();
        NAME_TAGS_CULLED.reset();
        RENDERED_COUNT.reset();
    }

    public static List<EntityDiagSnapshot> getTopEntityStats(int limit) {
        ensureConfigLoaded();
        return CLASS_STATS.entrySet().stream()
                .map(e -> {
                    Class<?> cls = e.getKey();
                    long rendered = e.getValue().rendered.sum();
                    long culled = e.getValue().culled.sum();
                    return new EntityDiagSnapshot(cls.getName(), rendered, culled, isWhitelisted(cls));
                })
                .sorted(Comparator.comparingLong((EntityDiagSnapshot s) -> s.rendered() + s.culled()).reversed())
                .limit(limit)
                .toList();
    }

    private static final class EntityStats {
        final LongAdder rendered = new LongAdder();
        final LongAdder culled = new LongAdder();
    }

    public record EntityDiagSnapshot(String className, long rendered, long culled, boolean whitelisted) {
    }
}
