package com.atmmemopt.opt.jei;

import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Module 34 (Client, JEI): pure, environment-free policy helpers for the
 * {@code addRecipes} parallelization. This class deliberately has no Minecraft
 * or JEI imports so it can be unit-tested without a game environment.
 */
public final class JeiParallelCategoryPolicy {
    private JeiParallelCategoryPolicy() {
    }

    /** Parse the comma-separated allowlist config value into normalized namespaces. */
    public static Set<String> parseNamespaces(String csv) {
        Set<String> result = new LinkedHashSet<>();
        if (csv == null || csv.isBlank()) {
            return result;
        }
        for (String part : csv.split(",")) {
            String namespace = part.trim().toLowerCase(java.util.Locale.ROOT);
            if (!namespace.isEmpty()) {
                result.add(namespace);
            }
        }
        return result;
    }

    /** Exact namespace match; the empty allowlist enables the parallel path for nobody. */
    public static boolean isAllowed(String namespace, Set<String> allowedNamespaces) {
        if (namespace == null || allowedNamespaces == null || allowedNamespaces.isEmpty()) {
            return false;
        }
        return allowedNamespaces.contains(namespace.toLowerCase(java.util.Locale.ROOT));
    }

    /**
     * Order-sensitive hash of the per-category merged recipe counts. Used only for the
     * ON-vs-OFF self-check in diagnostics; it is never used to drive game behavior.
     */
    public static long fingerprint(int[] counts) {
        long hash = 1469598103934665603L; // FNV-1a 64-bit offset basis
        if (counts == null) {
            return hash;
        }
        for (int count : counts) {
            hash ^= (count & 0xffffffffL);
            hash *= 1099511628211L;
        }
        return hash;
    }
}
