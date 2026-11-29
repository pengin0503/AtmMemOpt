package com.atmmemopt.opt.startup;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Module 32: pure, side-effect-free decision helpers for parallel recipe decoding.
 *
 * Kept free of Minecraft/DFU types so the order fingerprint, the small-input threshold
 * and the serializer blocklist matching can be unit-tested without a game environment.
 */
public final class RecipeParallelDecodePolicy {
    /** Default minimum recipe count for the parallel path (small packs use exact vanilla code). */
    public static final int DEFAULT_MIN_RECIPES = 2000;
    /** Upper bound on worker threads; never uses ForkJoinPool.commonPool. */
    public static final int MAX_WORKERS = 8;

    private static final long FNV_OFFSET = 0xcbf29ce484222325L;
    private static final long FNV_PRIME = 0x100000001b3L;

    private RecipeParallelDecodePolicy() {
    }

    /**
     * Order-sensitive 64-bit FNV-1a hash of a recipe-id sequence. The length of each id is
     * mixed in before its characters, so ["ab","c"] and ["a","bc"] hash differently.
     * Used only for diagnostics (comparing vanilla vs optimized runs), never for logic.
     */
    public static long fingerprint(Iterable<String> ids) {
        long hash = FNV_OFFSET;
        if (ids == null) {
            return hash;
        }
        for (String id : ids) {
            if (id == null) {
                hash = mix(hash, 0xFF);
                continue;
            }
            hash = mix(hash, id.length());
            for (int i = 0; i < id.length(); i++) {
                hash = mix(hash, id.charAt(i));
            }
        }
        return hash;
    }

    private static long mix(long hash, int value) {
        return (hash ^ value) * FNV_PRIME;
    }

    /** Human-readable, order-sensitive fingerprint (unsigned hex, no sign ambiguity). */
    public static String fingerprintHex(Iterable<String> ids) {
        return Long.toUnsignedString(fingerprint(ids), 16);
    }

    /**
     * True only when the recipe count reaches the threshold. At or above it the parallel
     * decode path is allowed; below it the caller must run the exact vanilla loop.
     */
    public static boolean shouldParallelize(int recipeCount, int threshold) {
        return recipeCount >= Math.max(0, threshold);
    }

    /** Parses the comma-separated config blocklist into a trimmed, empty-free set. */
    public static Set<String> parseBlocklist(String raw) {
        if (raw == null || raw.isBlank()) {
            return Collections.emptySet();
        }
        Set<String> result = new LinkedHashSet<>();
        for (String part : raw.split(",")) {
            String id = part.trim();
            if (!id.isEmpty()) {
                result.add(id);
            }
        }
        return result;
    }

    /** True when a serializer type is blocked by config or was learned as unsafe this JVM. */
    public static boolean isBlocklisted(String serializerType, Set<String> configured, Set<String> learned) {
        if (serializerType == null) {
            return false;
        }
        return (configured != null && configured.contains(serializerType))
                || (learned != null && learned.contains(serializerType));
    }

    /** Bounded worker count: min(availableProcessors, MAX_WORKERS), at least one. */
    public static int workerCount(int availableProcessors) {
        return Math.max(1, Math.min(availableProcessors, MAX_WORKERS));
    }
}
