package com.atmmemopt.opt.tick;

import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;

import java.lang.ref.WeakReference;
import java.util.concurrent.atomic.LongAdder;

/**
 * Module 45 ([CPU]): Exact 16-entry direct-mapped ThreadLocal cache for
 * {@code BiomeManager#getBiome(BlockPos)}, avoiding repeated 8-corner 3D Voronoi
 * {@code getFiddledDistance} calculations for repeated queries at the same block position
 * (e.g., grass/foliage/water tinting, entity spawning, ambient checks, weather).
 *
 * Safety:
 * - 100% mathematically exact: matches on {@code (generation, manager reference, seed, x, y, z)}.
 *   The manager is compared by {@code ==}, so an identity-hash collision cannot return a biome
 *   produced by a different BiomeManager/level (audit M-03).
 * - O(1) cross-thread invalidation on world stop / logout via {@link #invalidateAll()}
 *   (increments {@code generation} so stale {@code Holder<Biome>} references are never
 *   returned and are overwritten on next access).
 */
public final class BiomeLookupOptHelper {
    private static final int SLOTS = 64;
    private static final int MASK = SLOTS - 1;

    private static volatile int generation = 1;

    private static final LongAdder HITS = new LongAdder();
    private static final LongAdder MISSES = new LongAdder();

    private static final ThreadLocal<CacheTable> THREAD_CACHE = ThreadLocal.withInitial(CacheTable::new);

    private BiomeLookupOptHelper() {
    }

    public static void invalidateAll() {
        generation++;
    }

    private static int slotIndex(int x, int y, int z) {
        int h = x * 73428767 ^ y * 912931 ^ z * 42317861;
        return (h ^ (h >>> 16)) & MASK;
    }

    public static Holder<Biome> tryGet(Object manager, long seed, int x, int y, int z) {
        if (manager == null) {
            return null;
        }
        CacheTable table = THREAD_CACHE.get();
        int gen = generation;
        if (table.generation != gen) {
            table.clear(gen);
            return null;
        }
        int idx = slotIndex(x, y, z);
        if (table.valid[idx]
                && table.managers[idx] != null
                && table.managers[idx].get() == manager
                && table.seeds[idx] == seed
                && table.xs[idx] == x
                && table.ys[idx] == y
                && table.zs[idx] == z) {
            Holder<Biome> holder = table.values[idx];
            if (holder != null) {
                HITS.increment();
                return holder;
            }
        }
        return null;
    }

    public static void store(Object manager, long seed, int x, int y, int z, Holder<Biome> value) {
        if (value == null || manager == null) {
            return;
        }
        CacheTable table = THREAD_CACHE.get();
        int gen = generation;
        if (table.generation != gen) {
            table.clear(gen);
        }
        int idx = slotIndex(x, y, z);
        table.valid[idx] = true;
        WeakReference<Object> existingRef = table.managers[idx];
        if (existingRef == null || existingRef.get() != manager) {
            table.managers[idx] = new WeakReference<>(manager);
        }
        table.seeds[idx] = seed;
        table.xs[idx] = x;
        table.ys[idx] = y;
        table.zs[idx] = z;
        table.values[idx] = value;
        MISSES.increment();
    }

    public static long getHits() {
        return HITS.sum();
    }

    public static long getMisses() {
        return MISSES.sum();
    }

    private static final class CacheTable {
        int generation;
        final boolean[] valid = new boolean[SLOTS];
        // Weak manager refs (Gemini triage): a discarded BiomeManager does not keep a
        // world reachable through a thread-local cache; a cleared ref is just a miss.
        @SuppressWarnings("unchecked")
        final WeakReference<Object>[] managers = new WeakReference[SLOTS];
        final long[] seeds = new long[SLOTS];
        final int[] xs = new int[SLOTS];
        final int[] ys = new int[SLOTS];
        final int[] zs = new int[SLOTS];
        @SuppressWarnings("unchecked")
        final Holder<Biome>[] values = new Holder[SLOTS];

        void clear(int newGen) {
            this.generation = newGen;
            for (int i = 0; i < SLOTS; i++) {
                valid[i] = false;
                // Drop strong references to a level's BiomeManager on world change.
                managers[i] = null;
                values[i] = null;
            }
        }
    }
}
