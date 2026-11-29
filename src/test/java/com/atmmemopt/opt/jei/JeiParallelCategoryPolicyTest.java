package com.atmmemopt.opt.jei;

import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Module 34: pure tests for the addRecipes parallelization policy (no JEI/game
 * classes are loaded here; the policy class is intentionally environment-free).
 */
class JeiParallelCategoryPolicyTest {

    @Test
    void parseNamespacesNormalizesAndDeduplicates() {
        Set<String> parsed = JeiParallelCategoryPolicy.parseNamespaces(" minecraft , Mineral , ,minecraft,  jei  ");
        assertEquals(Set.of("minecraft", "mineral", "jei"), parsed);
    }

    @Test
    void parseNamespacesHandlesNullOrBlank() {
        assertTrue(JeiParallelCategoryPolicy.parseNamespaces(null).isEmpty());
        assertTrue(JeiParallelCategoryPolicy.parseNamespaces("  , , ").isEmpty());
    }

    @Test
    void allowlistIsExactNamespaceMatch() {
        Set<String> allowed = JeiParallelCategoryPolicy.parseNamespaces("minecraft");
        assertTrue(JeiParallelCategoryPolicy.isAllowed("minecraft", allowed));
        assertTrue(JeiParallelCategoryPolicy.isAllowed("MINECRAFT", allowed));
        assertFalse(JeiParallelCategoryPolicy.isAllowed("minecraft:crafting", allowed));
        assertFalse(JeiParallelCategoryPolicy.isAllowed("create", allowed));
        assertFalse(JeiParallelCategoryPolicy.isAllowed(null, allowed));
        assertFalse(JeiParallelCategoryPolicy.isAllowed("minecraft", Set.of()));
        assertFalse(JeiParallelCategoryPolicy.isAllowed("minecraft", null));
    }

    @Test
    void fingerprintIsDeterministicAndOrderSensitive() {
        int[] counts = {10, 20, 0, 5};
        long first = JeiParallelCategoryPolicy.fingerprint(counts);
        assertEquals(first, JeiParallelCategoryPolicy.fingerprint(new int[]{10, 20, 0, 5}));
        assertNotEquals(first, JeiParallelCategoryPolicy.fingerprint(new int[]{20, 10, 0, 5}));
        assertNotEquals(first, JeiParallelCategoryPolicy.fingerprint(new int[]{10, 21, 0, 5}));
    }

    @Test
    void fingerprintIncludesEveryCount() {
        long a = JeiParallelCategoryPolicy.fingerprint(new int[]{1, 2});
        long b = JeiParallelCategoryPolicy.fingerprint(new int[]{1, 2, 0});
        assertNotEquals(a, b);
        assertEquals(JeiParallelCategoryPolicy.fingerprint(null),
                JeiParallelCategoryPolicy.fingerprint(new int[0]));
    }
}
