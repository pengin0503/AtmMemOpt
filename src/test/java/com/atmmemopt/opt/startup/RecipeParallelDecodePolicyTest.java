package com.atmmemopt.opt.startup;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RecipeParallelDecodePolicyTest {

    @Test
    void fingerprintIsOrderSensitiveAndLengthDelimited() {
        List<String> a = List.of("minecraft:stone", "create:shaped", "kubejs:shaped");
        List<String> reordered = List.of("minecraft:stone", "kubejs:shaped", "create:shaped");
        List<String> ambiguous = List.of("minec", "raft:stone", "create:shaped", "kubejs:shaped");

        assertNotEquals(RecipeParallelDecodePolicy.fingerprint(a),
                RecipeParallelDecodePolicy.fingerprint(reordered));
        assertNotEquals(RecipeParallelDecodePolicy.fingerprint(a),
                RecipeParallelDecodePolicy.fingerprint(ambiguous));
        assertEquals(RecipeParallelDecodePolicy.fingerprint(a),
                RecipeParallelDecodePolicy.fingerprint(new ArrayList<>(a)));
        assertEquals(Long.toUnsignedString(RecipeParallelDecodePolicy.fingerprint(a), 16),
                RecipeParallelDecodePolicy.fingerprintHex(a));
        assertEquals(RecipeParallelDecodePolicy.fingerprintHex(List.of()),
                RecipeParallelDecodePolicy.fingerprintHex(new ArrayList<>()));
    }

    @Test
    void smallRecipeSetsUseTheVanillaPath() {
        assertFalse(RecipeParallelDecodePolicy.shouldParallelize(1999, 2000));
        assertTrue(RecipeParallelDecodePolicy.shouldParallelize(2000, 2000));
        assertTrue(RecipeParallelDecodePolicy.shouldParallelize(99474, 2000));
        // A zero threshold means "always parallel" (never negative).
        assertTrue(RecipeParallelDecodePolicy.shouldParallelize(1, 0));
        assertTrue(RecipeParallelDecodePolicy.shouldParallelize(1, -5));
    }

    @Test
    void blocklistParsingTrimsAndDropsEmptyEntries() {
        Set<String> parsed = RecipeParallelDecodePolicy.parseBlocklist(
                " kubejs:shaped , ,create:sequenced_assembly , , ");
        assertEquals(Set.of("kubejs:shaped", "create:sequenced_assembly"), parsed);
        assertTrue(RecipeParallelDecodePolicy.parseBlocklist(null).isEmpty());
        assertTrue(RecipeParallelDecodePolicy.parseBlocklist("   ").isEmpty());
    }

    @Test
    void blocklistMatchingHonoursConfiguredAndLearnedTypes() {
        Set<String> configured = Set.of("kubejs:shaped");
        Set<String> learned = Set.of("mekanism:reaction");

        assertTrue(RecipeParallelDecodePolicy.isBlocklisted("kubejs:shaped", configured, learned));
        assertTrue(RecipeParallelDecodePolicy.isBlocklisted("mekanism:reaction", configured, learned));
        assertFalse(RecipeParallelDecodePolicy.isBlocklisted("minecraft:shaped", configured, learned));
        assertFalse(RecipeParallelDecodePolicy.isBlocklisted(null, configured, learned));
        assertFalse(RecipeParallelDecodePolicy.isBlocklisted("kubejs:shaped", null, null));
    }

    @Test
    void workerCountIsBounded() {
        assertEquals(8, RecipeParallelDecodePolicy.workerCount(16));
        assertEquals(4, RecipeParallelDecodePolicy.workerCount(4));
        assertEquals(1, RecipeParallelDecodePolicy.workerCount(1));
        assertEquals(1, RecipeParallelDecodePolicy.workerCount(0));
    }
}
