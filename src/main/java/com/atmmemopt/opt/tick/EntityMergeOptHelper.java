package com.atmmemopt.opt.tick;

import com.atmmemopt.config.AtmMemOptConfig;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.VoxelShape;

import java.util.concurrent.atomic.LongAdder;

/**
 * Module 21: Configurable expanded merge search radii for ItemEntity and ExperienceOrb
 * to merge dense drops faster and reduce entity tick/render overhead.
 *
 * M-10: the widened radius must not merge through solid blocks. The veto only applies
 * to pairs beyond vanilla's 0.5-block radius, so vanilla-eligible merges behave exactly
 * as before. The segment test uses the same COLLIDER shape function as Level.clip, but
 * with a reused per-thread probe (ClipContext is immutable in 1.21.1) and no per-call
 * Vec3 / ClipContext / lambda allocation.
 */
public final class EntityMergeOptHelper {
    private static final LongAdder ITEM_SCANS_EXPANDED = new LongAdder();
    private static final LongAdder XP_SCANS_EXPANDED = new LongAdder();
    private static final LongAdder MERGES_VETOED = new LongAdder();

    /** One probe per thread: no Vec3, ClipContext or lambda is allocated on the merge path. */
    private static final ThreadLocal<LevelCollisionProbe> LEVEL_PROBE =
            ThreadLocal.withInitial(LevelCollisionProbe::new);

    /** Minimal block-collision view, isolated so the DDA predicate can be unit-tested. */
    @FunctionalInterface
    public interface BlockCollisionProbe {
        boolean collides(int blockX, int blockY, int blockZ);
    }

    private static volatile double cachedItemRadius = 1.5D;
    private static volatile double cachedXpRadius = 1.5D;
    private static volatile boolean configLoaded = false;

    private EntityMergeOptHelper() {
    }

    public static void refreshConfig() {
        try {
            cachedItemRadius = AtmMemOptConfig.ITEM_MERGE_RADIUS.get();
            cachedXpRadius = AtmMemOptConfig.XP_MERGE_RADIUS.get();
            configLoaded = true;
        } catch (IllegalStateException ignored) {
        }
    }

    private static void ensureConfigLoaded() {
        if (!configLoaded && AtmMemOptConfig.isSpecLoaded()) {
            refreshConfig();
        }
    }

    public static double getItemMergeRadius() {
        ensureConfigLoaded();
        return cachedItemRadius;
    }

    public static double getXpMergeRadius() {
        ensureConfigLoaded();
        return cachedXpRadius;
    }

    /**
     * Vetoes a merge candidate that M21 added beyond the vanilla search radius but that
     * sits behind a solid block. Eligibility is checked with the exact vanilla AABB
     * intersection (ItemEntity inflates only X/Z, ExperienceOrb all three axes), so a pair
     * that vanilla would have merged is never vetoed.
     */
    public static boolean isMergeBlocked(Entity self, Entity other, double vanillaRadius, boolean inflateY) {
        if (self == null || other == null || self.level() != other.level()) {
            return true;
        }
        AABB a = self.getBoundingBox();
        AABB b = other.getBoundingBox();
        boolean vanillaEligible = a.minX - vanillaRadius <= b.maxX && a.maxX + vanillaRadius >= b.minX
                && a.minZ - vanillaRadius <= b.maxZ && a.maxZ + vanillaRadius >= b.minZ
                && (inflateY ? a.minY - vanillaRadius <= b.maxY && a.maxY + vanillaRadius >= b.minY
                             : a.minY <= b.maxY && a.maxY >= b.minY);
        if (vanillaEligible) {
            return false;
        }
        // Sample body centres so the floor block under the entities is not mistaken for a wall.
        return recordIfBlocked(isSegmentBlocked(self.level(),
                (a.minX + a.maxX) * 0.5D, (a.minY + a.maxY) * 0.5D, (a.minZ + a.maxZ) * 0.5D,
                (b.minX + b.maxX) * 0.5D, (b.minY + b.maxY) * 0.5D, (b.minZ + b.maxZ) * 0.5D));
    }

    /** Same check for ExperienceOrb.award()'s spawn-side merge, whose source is a Vec3. */
    public static boolean isSpawnMergeBlocked(Level level, net.minecraft.world.phys.Vec3 pos, Entity candidate) {
        if (level == null || pos == null || candidate == null || level != candidate.level()) {
            return true;
        }
        AABB b = candidate.getBoundingBox();
        boolean vanillaEligible = pos.x() - 0.5D <= b.maxX && pos.x() + 0.5D >= b.minX
                && pos.y() - 0.5D <= b.maxY && pos.y() + 0.5D >= b.minY
                && pos.z() - 0.5D <= b.maxZ && pos.z() + 0.5D >= b.minZ;
        if (vanillaEligible) {
            return false;
        }
        return recordIfBlocked(isSegmentBlocked(level,
                pos.x(), pos.y() + 0.25D, pos.z(),
                (b.minX + b.maxX) * 0.5D, (b.minY + b.maxY) * 0.5D, (b.minZ + b.maxZ) * 0.5D));
    }

    private static boolean recordIfBlocked(boolean blocked) {
        if (blocked) {
            MERGES_VETOED.increment();
        }
        return blocked;
    }

    /** Level-backed probe: Level.clip's COLLIDER shape function, without its allocations. */
    public static boolean isSegmentBlocked(Level level,
                                           double x0, double y0, double z0,
                                           double x1, double y1, double z1) {
        if (level == null) {
            return false;
        }
        LevelCollisionProbe probe = LEVEL_PROBE.get();
        probe.level = level;
        try {
            return isSegmentBlocked(probe, x0, y0, z0, x1, y1, z1);
        } finally {
            // PR#34 HIGH follow-up: never let a pooled thread pin an unloaded Level
            // between server stop and the next merge check.
            probe.level = null;
        }
    }

    /**
     * 3D DDA over the block grid between two points. Package-visible-style isolated API
     * for tests: callers can supply a fake {@link BlockCollisionProbe} with no Level.
     */
    public static boolean isSegmentBlocked(BlockCollisionProbe probe,
                                           double x0, double y0, double z0,
                                           double x1, double y1, double z1) {
        if (probe == null) {
            return false;
        }
        int bx = (int) Math.floor(x0);
        int by = (int) Math.floor(y0);
        int bz = (int) Math.floor(z0);
        int ex = (int) Math.floor(x1);
        int ey = (int) Math.floor(y1);
        int ez = (int) Math.floor(z1);
        if (probe.collides(bx, by, bz)) {
            return true;
        }
        double dx = x1 - x0;
        double dy = y1 - y0;
        double dz = z1 - z0;
        int sx = dx > 0.0D ? 1 : dx < 0.0D ? -1 : 0;
        int sy = dy > 0.0D ? 1 : dy < 0.0D ? -1 : 0;
        int sz = dz > 0.0D ? 1 : dz < 0.0D ? -1 : 0;
        double inf = Double.POSITIVE_INFINITY;
        double tMaxX = sx == 0 ? inf : (sx > 0 ? bx + 1.0D - x0 : x0 - bx) / Math.abs(dx);
        double tMaxY = sy == 0 ? inf : (sy > 0 ? by + 1.0D - y0 : y0 - by) / Math.abs(dy);
        double tMaxZ = sz == 0 ? inf : (sz > 0 ? bz + 1.0D - z0 : z0 - bz) / Math.abs(dz);
        double tDeltaX = sx == 0 ? inf : 1.0D / Math.abs(dx);
        double tDeltaY = sy == 0 ? inf : 1.0D / Math.abs(dy);
        double tDeltaZ = sz == 0 ? inf : 1.0D / Math.abs(dz);

        // Merge radii are <= 3 blocks apart; the guard only protects against bad inputs.
        for (int guard = 0; guard < 32; guard++) {
            if (bx == ex && by == ey && bz == ez) {
                return false;
            }
            if (tMaxX <= tMaxY && tMaxX <= tMaxZ) {
                bx += sx;
                tMaxX += tDeltaX;
            } else if (tMaxY <= tMaxZ) {
                by += sy;
                tMaxY += tDeltaY;
            } else {
                bz += sz;
                tMaxZ += tDeltaZ;
            }
            if (probe.collides(bx, by, bz)) {
                return true;
            }
        }
        return false;
    }

    public static long getMergesVetoed() {
        return MERGES_VETOED.sum();
    }

    public static void recordItemScanExpanded() {
        ITEM_SCANS_EXPANDED.increment();
    }

    public static void recordXpScanExpanded() {
        XP_SCANS_EXPANDED.increment();
    }

    public static double getCachedItemRadius() {
        ensureConfigLoaded();
        return cachedItemRadius;
    }

    public static double getCachedXpRadius() {
        ensureConfigLoaded();
        return cachedXpRadius;
    }

    public static long getItemScansExpanded() {
        return ITEM_SCANS_EXPANDED.sum();
    }

    public static long getXpScansExpanded() {
        return XP_SCANS_EXPANDED.sum();
    }

    /** Reused per thread; MutableBlockPos.set() keeps the hot path free of block-pos allocations. */
    private static final class LevelCollisionProbe implements BlockCollisionProbe {
        private Level level;
        private final BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();

        @Override
        public boolean collides(int blockX, int blockY, int blockZ) {
            BlockState state = level.getBlockState(pos.set(blockX, blockY, blockZ));
            // Lazy: CollisionContext.empty() bootstraps MC's ItemStack class, which must
            // not happen for callers that only use the pure DDA predicate (e.g. tests).
            VoxelShape shape = ClipContext.Block.COLLIDER.get(state, level, pos, EmptyCollisionContext.EMPTY);
            return !shape.isEmpty();
        }
    }

    private static final class EmptyCollisionContext {
        static final CollisionContext EMPTY = CollisionContext.empty();
    }
}
