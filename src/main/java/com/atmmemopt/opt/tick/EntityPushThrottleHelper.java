package com.atmmemopt.opt.tick;

import com.atmmemopt.config.AtmMemOptConfig;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.boss.enderdragon.EnderDragon;
import net.minecraft.world.entity.boss.wither.WitherBoss;
import net.minecraft.world.entity.npc.AbstractVillager;
import net.minecraft.world.entity.player.Player;

import java.util.List;
import java.util.concurrent.atomic.LongAdder;

/**
 * Module 41 (Server TPS): Throttles {@code LivingEntity#pushEntities()} (per-tick AABB entity
 * collision scan) to 1 in 4 ticks for distant non-critical entities (> {@code entityPushThrottleDistance}
 * blocks from the nearest non-spectator player).
 *
 * Safety guarantees:
 * - Never throttles players, bosses, villagers, vehicles, passengers, or recently-hurt entities.
 * - Uses phase staggering {@code (tickCount + entityId) & 3} to prevent synchronized spikes.
 * - Entity cramming still triggers naturally on active ticks.
 */
public final class EntityPushThrottleHelper {
    private static final LongAdder SKIPPED_TICKS = new LongAdder();

    private static volatile int cachedDist = 32;
    private static volatile double cachedDistSq = 32.0D * 32.0D;
    private static volatile boolean configLoaded = false;

    private EntityPushThrottleHelper() {
    }

    public static void refreshConfig() {
        if (!AtmMemOptConfig.isSpecLoaded()) {
            return;
        }
        try {
            int dist = AtmMemOptConfig.ENTITY_PUSH_THROTTLE_DISTANCE.get();
            cachedDist = dist;
            cachedDistSq = (double) dist * (double) dist;
            configLoaded = true;
        } catch (IllegalStateException ignored) {
        }
    }

    private static void ensureConfigLoaded() {
        if (!configLoaded && AtmMemOptConfig.isSpecLoaded()) {
            refreshConfig();
        }
    }

    public static boolean shouldThrottle(LivingEntity entity) {
        if (entity == null || !(entity.level() instanceof ServerLevel serverLevel)) {
            return false;
        }
        // Fast path: 25% of ticks always run entity push / cramming.
        int phase = entity.tickCount + entity.getId();
        if ((phase & 3) == 0) {
            return false;
        }
        if (entity instanceof Player
                || entity instanceof EnderDragon
                || entity instanceof WitherBoss
                || entity instanceof AbstractVillager
                || entity.hurtTime > 0
                || entity.hasCustomName()
                || entity.isVehicle()
                || entity.isPassenger()) {
            return false;
        }

        ensureConfigLoaded();
        double distSq = cachedDistSq;
        List<ServerPlayer> players = serverLevel.players();
        double ex = entity.getX();
        double ey = entity.getY();
        double ez = entity.getZ();
        for (int i = 0, n = players.size(); i < n; i++) {
            ServerPlayer p = players.get(i);
            if (p.isSpectator()) {
                continue;
            }
            double dx = p.getX() - ex;
            double dy = p.getY() - ey;
            double dz = p.getZ() - ez;
            if ((dx * dx + dy * dy + dz * dz) <= distSq) {
                return false;
            }
        }

        SKIPPED_TICKS.increment();
        return true;
    }

    public static int getCachedDist() {
        return cachedDist;
    }

    public static long getSkippedTicks() {
        return SKIPPED_TICKS.sum();
    }
}
