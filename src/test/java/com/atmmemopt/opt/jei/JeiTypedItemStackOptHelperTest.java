package com.atmmemopt.opt.jei;

import net.minecraft.core.Holder;
import net.minecraft.world.item.Item;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;

import static org.junit.jupiter.api.Assertions.*;

class JeiTypedItemStackOptHelperTest {

    @Test
    void testPlainInterningAndClear() {
        JeiTypedItemStackOptHelper.clearCache();

        Holder<Item> holder1 = Holder.direct(null);
        Holder<Item> holder2 = Holder.direct(null);
        // Holder.Direct equals() compares value, so use distinct holders via anonymous impl for identity check
        assertNotNull(holder1);
        assertNotNull(holder2);

        Object inst1 = new Object();
        Object inst2 = new Object();

        Object a = JeiTypedItemStackOptHelper.internPlain(holder1, inst1);
        Object b = JeiTypedItemStackOptHelper.internPlain(holder1, inst2);

        assertSame(inst1, a);
        assertSame(inst1, b, "Same Holder<Item> must return cached plain instance");
        assertEquals(1, JeiTypedItemStackOptHelper.getPlainCacheSize());
        assertTrue(JeiTypedItemStackOptHelper.getPlainHits() >= 1);

        assertEquals(1, JeiTypedItemStackOptHelper.clearCache());
        assertEquals(0, JeiTypedItemStackOptHelper.getPlainCacheSize());
    }

    @Test
    void testCapRejectionStillAllowsExistingHits() throws Exception {
        JeiTypedItemStackOptHelper.clearCache();
        Field maxField = JeiTypedItemStackOptHelper.class.getDeclaredField("cachedMaxEntries");
        Field loadedField = JeiTypedItemStackOptHelper.class.getDeclaredField("configLoaded");
        maxField.setAccessible(true);
        loadedField.setAccessible(true);
        int prevMax = (int) maxField.get(null);
        boolean prevLoaded = (boolean) loadedField.get(null);
        try {
            maxField.set(null, 1);
            loadedField.set(null, true);
            long beforeRej = JeiTypedItemStackOptHelper.getCapRejections();

            Holder<Item> h1 = Holder.direct(null);
            Object o1 = new Object();
            Object o1Dup = new Object();
            assertSame(o1, JeiTypedItemStackOptHelper.internPlain(h1, o1));
            assertSame(o1, JeiTypedItemStackOptHelper.internPlain(h1, o1Dup));
            assertEquals(beforeRej, JeiTypedItemStackOptHelper.getCapRejections());

            assertEquals(1, JeiTypedItemStackOptHelper.getPlainCacheSize());
        } finally {
            maxField.set(null, prevMax);
            loadedField.set(null, prevLoaded);
            JeiTypedItemStackOptHelper.clearCache();
        }
    }
}
