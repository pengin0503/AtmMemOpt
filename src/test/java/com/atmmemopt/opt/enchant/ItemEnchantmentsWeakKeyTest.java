package com.atmmemopt.opt.enchant;

import it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap;
import net.minecraft.core.Holder;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.ItemEnchantments;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.lang.ref.Reference;
import java.lang.ref.WeakReference;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.concurrent.ConcurrentHashMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** M-08: a collected Holder in a multi-entry key must evict only that key's cache entry. */
class ItemEnchantmentsWeakKeyTest {

    @BeforeAll
    static void allowMinecraftClassesWithoutFullBootstrap() throws Exception {
        Field flag = net.minecraft.server.Bootstrap.class.getDeclaredField("isBootstrapped");
        flag.setAccessible(true);
        flag.set(null, true);
    }

    @SuppressWarnings("unchecked")
    private static Holder<Enchantment> distinctHolder() {
        // Holder.direct(null) instances are value-equal and collapse into one map entry;
        // distinct non-null payloads keep the multi-entry key path under test.
        return (Holder<Enchantment>) (Holder<?>) Holder.direct(new Object());
    }

    @SuppressWarnings("unchecked")
    private static ConcurrentHashMap<Object, Object> cache() throws Exception {
        Field field = ItemEnchantmentsOptHelper.class.getDeclaredField("CACHE");
        field.setAccessible(true);
        return (ConcurrentHashMap<Object, Object>) field.get(null);
    }

    private static Object multiKey(Holder<Enchantment> a, int aLevel, Holder<Enchantment> b, int bLevel)
            throws Exception {
        Class<?> keyClass = Class.forName("com.atmmemopt.opt.enchant.ItemEnchantmentsOptHelper$MultiEnchantKey");
        Method from = keyClass.getDeclaredMethod("from", Object2IntOpenHashMap.class, boolean.class);
        from.setAccessible(true);
        Object2IntOpenHashMap<Holder<Enchantment>> map = new Object2IntOpenHashMap<>();
        map.put(a, aLevel);
        map.put(b, bLevel);
        return from.invoke(null, map, true);
    }

    private static Object valueRef(Object key) throws Exception {
        Constructor<?> ctor = Class.forName("com.atmmemopt.opt.enchant.ItemEnchantmentsOptHelper$KeyedEnchantRef")
                .getDeclaredConstructor(Object.class, ItemEnchantments.class, java.lang.ref.ReferenceQueue.class);
        ctor.setAccessible(true);
        Field queue = ItemEnchantmentsOptHelper.class.getDeclaredField("QUEUE");
        queue.setAccessible(true);
        return ctor.newInstance(key, ItemEnchantments.EMPTY, queue.get(null));
    }

    @Test
    void multiKeyPartsAreRegisteredAndTheirEntryIsDrained() throws Exception {
        ItemEnchantmentsOptHelper.clearCache();
        ConcurrentHashMap<Object, Object> cache = cache();
        Object key = multiKey(distinctHolder(), 1, distinctHolder(), 2);
        cache.put(key, valueRef(key));
        assertEquals(1, cache.size());

        Field refsField = key.getClass().getDeclaredField("holderRefs");
        refsField.setAccessible(true);
        WeakReference<?>[] parts = (WeakReference<?>[]) refsField.get(key);
        assertTrue(parts[0].enqueue(), "each weak Holder must be registered with the key-part queue");

        Method drain = ItemEnchantmentsOptHelper.class.getDeclaredMethod("drainQueue");
        drain.setAccessible(true);
        drain.invoke(null);
        assertEquals(0, cache.size(), "a dead key part must evict its exact cache entry");
        ItemEnchantmentsOptHelper.clearCache();
    }

    @Test
    void drainKeepsUnrelatedLiveEntryAndEqualityIsUnchanged() throws Exception {
        ItemEnchantmentsOptHelper.clearCache();
        ConcurrentHashMap<Object, Object> cache = cache();
        Holder<Enchantment> a = distinctHolder();
        Holder<Enchantment> b = distinctHolder();
        Object staleKey = multiKey(a, 1, b, 2);
        Object liveKey = multiKey(distinctHolder(), 1, distinctHolder(), 2);
        Object liveValue = valueRef(liveKey);
        cache.put(staleKey, valueRef(staleKey));
        cache.put(liveKey, liveValue);

        Field refsField = staleKey.getClass().getDeclaredField("holderRefs");
        refsField.setAccessible(true);
        ((Reference<?>) ((WeakReference<?>[]) refsField.get(staleKey))[0]).enqueue();
        Method drain = ItemEnchantmentsOptHelper.class.getDeclaredMethod("drainQueue");
        drain.setAccessible(true);
        drain.invoke(null);
        assertEquals(1, cache.size());
        assertSame(liveValue, cache.get(liveKey));

        // Same Holder identities and levels in either insertion order remain an equal key.
        Object reordered = multiKey(b, 2, a, 1);
        Object reordered2 = multiKey(a, 1, b, 2);
        assertEquals(reordered, reordered2);
        assertEquals(reordered.hashCode(), reordered2.hashCode());
        ItemEnchantmentsOptHelper.clearCache();
    }
}
