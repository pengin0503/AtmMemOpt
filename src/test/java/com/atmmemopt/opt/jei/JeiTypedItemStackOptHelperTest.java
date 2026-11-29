package com.atmmemopt.opt.jei;

import com.mojang.serialization.Codec;
import net.minecraft.core.Holder;
import net.minecraft.core.component.DataComponentPatch;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.world.item.Item;
import org.junit.jupiter.api.Test;

import java.lang.ref.Reference;
import java.lang.ref.ReferenceQueue;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.concurrent.ConcurrentHashMap;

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

    @Test
    void stalePatchedRefDrainKeepsLiveReplacement() throws Exception {
        JeiTypedItemStackOptHelper.clearCache();
        Field cacheField = JeiTypedItemStackOptHelper.class.getDeclaredField("PATCHED_CACHE");
        cacheField.setAccessible(true);
        @SuppressWarnings("unchecked")
        ConcurrentHashMap<Object, Object> cache = (ConcurrentHashMap<Object, Object>) cacheField.get(null);
        Constructor<?> ctor = Class.forName("com.atmmemopt.opt.jei.JeiTypedItemStackOptHelper$KeyedPatchedRef")
                .getDeclaredConstructor(Holder.class, DataComponentPatch.class, Object.class, ReferenceQueue.class);
        ctor.setAccessible(true);
        Method drain = JeiTypedItemStackOptHelper.class.getDeclaredMethod("drainQueue");
        drain.setAccessible(true);

        Field queueField = JeiTypedItemStackOptHelper.class.getDeclaredField("QUEUE");
        queueField.setAccessible(true);
        @SuppressWarnings("unchecked")
        ReferenceQueue<Object> queue = (ReferenceQueue<Object>) queueField.get(null);
        Holder<Item> holder = Holder.direct(null);
        DataComponentType<Integer> type = DataComponentType.<Integer>builder().persistent(Codec.INT).build();
        DataComponentPatch patch = DataComponentPatch.builder().set(type, 1).build();
        Object stale = ctor.newInstance(holder, patch, new Object(), queue);
        Object replacement = ctor.newInstance(holder, patch, new Object(), queue);
        cache.put(stale, stale);
        cache.put(replacement, replacement); // equal holder+patch key, new value
        ((Reference<?>) stale).enqueue();

        drain.invoke(null);
        assertSame(replacement, cache.get(stale), "drain must not remove a live replacement ref");
        assertEquals(1, cache.size());
        JeiTypedItemStackOptHelper.clearCache();
    }

    @Test
    void testPatchedInterningUsesPatchIdentityAndRejectsAtCap() throws Exception {
        JeiTypedItemStackOptHelper.clearCache();
        long hitsBefore = JeiTypedItemStackOptHelper.getPatchedHits();
        Holder<Item> holder = Holder.direct(null);
        DataComponentType<Integer> type = DataComponentType.<Integer>builder().persistent(Codec.INT).build();
        DataComponentPatch patch1 = DataComponentPatch.builder().set(type, 1).build();
        DataComponentPatch patch2 = DataComponentPatch.builder().set(type, 2).build();

        Object inst1 = new Object();
        Object inst2 = new Object();
        assertSame(inst1, JeiTypedItemStackOptHelper.intern(holder, patch1, inst1));
        assertSame(inst1, JeiTypedItemStackOptHelper.intern(holder, patch1, inst2),
                "Same holder + patch instance must hit the patched cache");
        assertTrue(JeiTypedItemStackOptHelper.getPatchedHits() > hitsBefore);
        assertEquals(1, JeiTypedItemStackOptHelper.getPatchedCacheSize());

        // A distinct patch instance (even with equal content) is a distinct identity key.
        DataComponentPatch patch1Copy = DataComponentPatch.builder().set(type, 1).build();
        Object inst3 = new Object();
        assertSame(inst3, JeiTypedItemStackOptHelper.intern(holder, patch1Copy, inst3));
        assertEquals(2, JeiTypedItemStackOptHelper.getPatchedCacheSize());
        assertSame(inst3, JeiTypedItemStackOptHelper.intern(holder, patch2, inst3));

        Field maxField = JeiTypedItemStackOptHelper.class.getDeclaredField("cachedMaxEntries");
        Field loadedField = JeiTypedItemStackOptHelper.class.getDeclaredField("configLoaded");
        maxField.setAccessible(true);
        loadedField.setAccessible(true);
        int prevMax = (int) maxField.get(null);
        boolean prevLoaded = (boolean) loadedField.get(null);
        try {
            JeiTypedItemStackOptHelper.clearCache();
            maxField.set(null, 1);
            loadedField.set(null, true);
            long beforeRej = JeiTypedItemStackOptHelper.getCapRejections();
            Holder<Item> otherHolder = Holder.direct(null);
            Object o1 = new Object();
            Object o2 = new Object();
            assertSame(o1, JeiTypedItemStackOptHelper.intern(holder, patch1, o1));
            assertSame(o2, JeiTypedItemStackOptHelper.intern(otherHolder, patch1, o2));
            assertEquals(beforeRej + 1, JeiTypedItemStackOptHelper.getCapRejections());
            assertEquals(1, JeiTypedItemStackOptHelper.getPatchedCacheSize());
        } finally {
            maxField.set(null, prevMax);
            loadedField.set(null, prevLoaded);
            JeiTypedItemStackOptHelper.clearCache();
        }
    }
}
