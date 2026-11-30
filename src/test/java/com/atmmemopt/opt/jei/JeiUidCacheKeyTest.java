package com.atmmemopt.opt.jei;

import mezz.jei.api.ingredients.subtypes.UidContext;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Module 33: pure tests for the UID cache key. No game/JEI environment is needed here:
 * the key deliberately stores plain objects so equality can be checked in isolation.
 */
class JeiUidCacheKeyTest {

    private static final int STACK = JeiUidMemoizationHelper.PATH_STACK;
    private static final int TYPED = JeiUidMemoizationHelper.PATH_TYPED;

    @Test
    void equalFieldsProduceEqualKeyAndHash() {
        Object item = new Object();
        Object components = new Object();
        Object context = "Ingredient";
        JeiUidCacheKey a = new JeiUidCacheKey(STACK, item, components, 3, context);
        JeiUidCacheKey b = new JeiUidCacheKey(STACK, item, components, 3, context);

        assertEquals(a, b);
        assertEquals(a.hashCode(), b.hashCode());
        assertEquals(a, a);
        assertNotEquals(a, null);
        assertNotEquals(a, "not a key");
    }

    @Test
    void itemUsesIdentityNotEquals() {
        // Registry items are singletons; identity avoids a third-party equals() conflating items.
        // Two distinct String instances are equals() but not identical, so value equality
        // must NOT merge keys. (Plain `new Object()` pairs are already unequal by identity,
        // so they cannot express this premise.)
        Object item = new String("item");
        Object equalButDistinct = new String("item");
        assertEquals(item, equalButDistinct); // value-equal...
        assertNotSame(item, equalButDistinct); // ...but distinct instances
        JeiUidCacheKey a = new JeiUidCacheKey(STACK, item, "components", 1, "ctx");
        JeiUidCacheKey b = new JeiUidCacheKey(STACK, equalButDistinct, "components", 1, "ctx");
        assertNotEquals(a, b);
    }

    @Test
    void eachDiscriminatingFieldChangesKey() {
        Object item = new Object();
        Object ctx = "ctx";
        JeiUidCacheKey base = new JeiUidCacheKey(STACK, item, "components", 1, ctx);

        assertNotEquals(base, new JeiUidCacheKey(TYPED, item, "components", 1, ctx));
        assertNotEquals(base, new JeiUidCacheKey(STACK, item, "other components", 1, ctx));
        assertNotEquals(base, new JeiUidCacheKey(STACK, item, null, 1, ctx));
        assertNotEquals(base, new JeiUidCacheKey(STACK, item, "components", 2, ctx));
        assertNotEquals(base, new JeiUidCacheKey(STACK, item, "components", 1, "other ctx"));
        assertNotEquals(base, new JeiUidCacheKey(STACK, item, "components", 1, null));
    }

    @Test
    void nullStackIsNotMemoized() {
        assertNull(JeiUidCacheKey.fromStack(null, STACK, "ctx"));
    }

    @Test
    void hashCodeIsStableForImmutableFields() {
        Object item = new Object();
        JeiUidCacheKey key = new JeiUidCacheKey(STACK, item, "components", 5, "ctx");
        int before = key.hashCode();
        assertEquals(before, key.hashCode());
    }

    @Test
    void stagedDistinctUidCapKeepsExactCountingBelowTheCap() throws Exception {
        Field cap = JeiUidMemoizationHelper.class.getDeclaredField("MAX_DISTINCT_UIDS");
        cap.setAccessible(true);
        assertEquals(262_144, cap.getInt(null), "C-05 staged cap must be 262,144 strong UIDs");

        // Distinct tracking is diagnostic opt-in (default OFF); enable it for this ON-path test.
        JeiUidMemoizationHelper.applyDiagnosticsFlag(true);
        JeiUidMemoizationHelper.resetDiag();
        try {
            JeiUidMemoizationHelper.beginRegistration();
            for (int i = 0; i < 100; i++) {
                JeiUidMemoizationHelper.recordDirect(UidContext.Ingredient, new Object());
            }
            assertEquals(100, JeiUidMemoizationHelper.getDistinctIngredientUids());
            assertFalse(JeiUidMemoizationHelper.isTruncated(), "no truncation below the cap");
        } finally {
            JeiUidMemoizationHelper.endRegistration();
            JeiUidMemoizationHelper.resetDiag();
            JeiUidMemoizationHelper.applyDiagnosticsFlag(false);
        }
    }
}
