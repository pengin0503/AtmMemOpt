package com.atmmemopt.opt.startup;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RecipeMemoizationPolicyTest {

    @Test
    void fingerprintIsStableOrderSensitiveAndLengthDelimited() {
        List<String> a = List.of("minecraft:oak_planks", "{\"type\":\"minecraft:shaped\"}");
        assertEquals(RecipeMemoizationPolicy.sha256Hex(a),
                RecipeMemoizationPolicy.sha256Hex(List.copyOf(a)));
        assertNotEquals(RecipeMemoizationPolicy.sha256Hex(a),
                RecipeMemoizationPolicy.sha256Hex(List.of(a.get(1), a.get(0))));
        assertNotEquals(RecipeMemoizationPolicy.sha256Hex(List.of("ab", "c")),
                RecipeMemoizationPolicy.sha256Hex(List.of("a", "bc")));
        assertEquals(64, RecipeMemoizationPolicy.sha256Hex(a).length());
    }

    @Test
    void fingerprintDistinguishesRecipeContentAndCount() {
        String base = RecipeMemoizationPolicy.sha256Hex(List.of("ns:r", "{\"type\":\"a\"}"));
        assertNotEquals(base, RecipeMemoizationPolicy.sha256Hex(List.of("ns:r", "{\"type\":\"b\"}")));
        assertNotEquals(base, RecipeMemoizationPolicy.sha256Hex(List.of("ns:r2", "{\"type\":\"a\"}")));
        assertNotEquals(base, RecipeMemoizationPolicy.sha256Hex(List.of("ns:r", "{\"type\":\"a\"}", "x")));
    }

    @Test
    void capacityAndGlobalKeyGatesFailClosed() {
        assertEquals(RecipeMemoizationPolicy.MAX_CONFIG_ENTRIES, RecipeMemoizationPolicy.clampMaxEntries(999999999));
        assertEquals(0, RecipeMemoizationPolicy.clampMaxEntries(-5));
        assertEquals(7, RecipeMemoizationPolicy.clampMaxEntries(7));

        assertTrue(RecipeMemoizationPolicy.canMemoize(100, 200, true));
        assertFalse(RecipeMemoizationPolicy.canMemoize(100, 200, false));
        assertFalse(RecipeMemoizationPolicy.canMemoize(0, 200, true));
        assertFalse(RecipeMemoizationPolicy.canMemoize(300, 200, true));
        assertFalse(RecipeMemoizationPolicy.canMemoize(100, 0, true));

        assertTrue(RecipeMemoizationPolicy.shouldClearForCapacity(199, 2, 200));
        assertFalse(RecipeMemoizationPolicy.shouldClearForCapacity(198, 2, 200));
        assertTrue(RecipeMemoizationPolicy.shouldClearForCapacity(0, 1, 0));
    }

    @Test
    void conditionalRecipesAreNeverMemoized() {
        assertTrue(RecipeMemoizationPolicy.hasConditionalContent("{\"conditions\":[{\"type\":\"minecraft:true\"}]}"));
        assertTrue(RecipeMemoizationPolicy.hasConditionalContent("{\"recipes\":[{\"neoforge:conditions\":[]}]}"));
        assertFalse(RecipeMemoizationPolicy.hasConditionalContent("{\"type\":\"minecraft:shaped\"}"));
        assertFalse(RecipeMemoizationPolicy.hasConditionalContent(null));
    }

    @Test
    void globalKeyComparisonRequiresBothValues() {
        assertTrue(RecipeMemoizationPolicy.sameGlobalKey("abc", "abc"));
        assertFalse(RecipeMemoizationPolicy.sameGlobalKey(null, "abc"));
        assertFalse(RecipeMemoizationPolicy.sameGlobalKey("abc", null));
        assertFalse(RecipeMemoizationPolicy.sameGlobalKey("abc", "def"));
    }

    @Test
    void recipeKeyIncludesGlobalKeyIndexIdAndJsonHash() {
        String key = RecipeMemoizationPolicy.recipeKey("global", 3, "ns:r", "hash");
        assertEquals(key, RecipeMemoizationPolicy.recipeKey("global", 3, "ns:r", "hash"));
        assertNotEquals(key, RecipeMemoizationPolicy.recipeKey("other", 3, "ns:r", "hash"));
        assertNotEquals(key, RecipeMemoizationPolicy.recipeKey("global", 4, "ns:r", "hash"));
        assertNotEquals(key, RecipeMemoizationPolicy.recipeKey("global", 3, "ns:r2", "hash"));
        assertNotEquals(key, RecipeMemoizationPolicy.recipeKey("global", 3, "ns:r", "hash2"));
    }
}
