package com.atmmemopt.opt.patch;

import com.mojang.serialization.Codec;
import net.minecraft.core.Holder;
import net.minecraft.core.component.DataComponentPatch;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Unit;
import net.minecraft.world.item.Rarity;
import net.minecraft.world.item.component.CustomModelData;
import net.minecraft.world.item.component.DyedItemColor;
import net.minecraft.world.item.component.Unbreakable;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.lang.ref.WeakReference;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import static org.junit.jupiter.api.Assertions.*;

class DataComponentPatchOptHelperTest {

    @BeforeAll
    static void allowMinecraftComponentTypesWithoutFullBootstrap() throws Exception {
        // intern() checks the vanilla DataComponents blacklist, which initializes
        // BuiltInRegistries; a plain unit-test JVM has no assets for a full Bootstrap.
        Field flag = net.minecraft.server.Bootstrap.class.getDeclaredField("isBootstrapped");
        flag.setAccessible(true);
        flag.set(null, true);
    }

    @Test
    @SuppressWarnings("unchecked")
    void staleRefDrainKeepsLiveReplacementForSameKey() throws Exception {
        DataComponentPatchOptHelper.clearCache();
        Field cacheField = DataComponentPatchOptHelper.class.getDeclaredField("CACHE");
        cacheField.setAccessible(true);
        ConcurrentHashMap<Object, Object> cache = (ConcurrentHashMap<Object, Object>) cacheField.get(null);
        Constructor<?> ctor = Class.forName("com.atmmemopt.opt.patch.DataComponentPatchOptHelper$KeyedPatchRef")
                .getDeclaredConstructor(Object.class, DataComponentPatch.class, java.lang.ref.ReferenceQueue.class, int.class);
        ctor.setAccessible(true);
        Method drain = DataComponentPatchOptHelper.class.getDeclaredMethod("drainQueue");
        drain.setAccessible(true);

        Field queueField = DataComponentPatchOptHelper.class.getDeclaredField("QUEUE");
        queueField.setAccessible(true);
        java.lang.ref.ReferenceQueue<DataComponentPatch> queue = (java.lang.ref.ReferenceQueue<DataComponentPatch>)
                queueField.get(null);
        Object key = new Object();
        DataComponentPatch referent = DataComponentPatch.EMPTY;
        Object stale = ctor.newInstance(key, referent, queue, 64);
        Object replacement = ctor.newInstance(key, referent, queue, 64);
        cache.put(key, stale);
        cache.put(key, replacement);
        ((java.lang.ref.Reference<?>) stale).enqueue();

        drain.invoke(null);
        assertSame(replacement, cache.get(key), "drain must not remove a live replacement ref");
        assertEquals(1, cache.size());
        DataComponentPatchOptHelper.clearCache();
    }

    @Test
    void testClassifyValueAllowsSafeImmutablesAndBlocksUnknownModdedTypes() {
        // MODE_VALUE = 1
        assertEquals(1, DataComponentPatchOptHelper.classifyValue(Optional.empty()));
        assertEquals(1, DataComponentPatchOptHelper.classifyValue(Optional.of(42)));
        assertEquals(1, DataComponentPatchOptHelper.classifyValue(Optional.of(true)));
        assertEquals(1, DataComponentPatchOptHelper.classifyValue(Optional.of("hello")));
        assertEquals(1, DataComponentPatchOptHelper.classifyValue(Optional.of(UUID.randomUUID())));
        assertEquals(1, DataComponentPatchOptHelper.classifyValue(Optional.of(Rarity.EPIC)));
        assertEquals(1, DataComponentPatchOptHelper.classifyValue(Optional.of(Unit.INSTANCE)));
        assertEquals(1, DataComponentPatchOptHelper.classifyValue(Optional.of(ResourceLocation.withDefaultNamespace("stone"))));
        assertEquals(1, DataComponentPatchOptHelper.classifyValue(Optional.of(new CustomModelData(7))));
        assertEquals(1, DataComponentPatchOptHelper.classifyValue(Optional.of(new Unbreakable(true))));
        assertEquals(1, DataComponentPatchOptHelper.classifyValue(Optional.of(new DyedItemColor(0xFF00FF, true))));

        // MODE_IDENTITY = 2 (Holder must never match across registry sets by .equals())
        assertEquals(2, DataComponentPatchOptHelper.classifyValue(Optional.of(Holder.direct("test"))));

        // MODE_UNSAFE = 0 (arbitrary records/objects that could wrap dynamic-registry Holder.Reference)
        record FakeModdedJewelryData(String pattern) {}
        assertEquals(0, DataComponentPatchOptHelper.classifyValue(Optional.of(new FakeModdedJewelryData("ring"))));
        assertEquals(0, DataComponentPatchOptHelper.classifyValue(Optional.of(new Object())));
    }

    @Test
    void testSinglePatchKeyIdentityModePreventsCrossRegistryHolderCollision() throws Exception {
        Class<?> keyClass = Class.forName("com.atmmemopt.opt.patch.DataComponentPatchOptHelper$SinglePatchKey");
        Constructor<?> ctor = keyClass.getDeclaredConstructor(
                net.minecraft.core.component.DataComponentType.class,
                Object.class,
                boolean.class
        );
        ctor.setAccessible(true);

        // Two distinct Holder instances that are equal via .equals() (just like NeoForge's
        // Client vs Server Holder.Reference for the same ResourceKey) must NOT collide.
        Holder<String> clientHolder = Holder.direct("tombstone:soulbound");
        Holder<String> serverHolder = Holder.direct("tombstone:soulbound");
        assertEquals(clientHolder, serverHolder);
        assertNotSame(clientHolder, serverHolder);

        Object clientKey = ctor.newInstance(null, clientHolder, true);
        Object serverKey = ctor.newInstance(null, serverHolder, true);
        Object sameClientKey = ctor.newInstance(null, clientHolder, true);

        assertNotEquals(clientKey, serverKey, "Distinct Holder instances must not collide in identity mode");
        assertEquals(clientKey, sameClientKey, "Identical Holder instance must still hit in identity mode");

        // Value mode still matches equal values (e.g., two boxed Integers)
        Object valKey1 = ctor.newInstance(null, Integer.valueOf(1000), false);
        Object valKey2 = ctor.newInstance(null, Integer.valueOf(1000), false);
        assertEquals(valKey1, valKey2);
        assertEquals(valKey1.hashCode(), valKey2.hashCode());

        // Zero-alloc LookupSinglePatchKey must match SinglePatchKey symmetrically
        Class<?> lookupClass = Class.forName("com.atmmemopt.opt.patch.DataComponentPatchOptHelper$LookupSinglePatchKey");
        Constructor<?> lookupCtor = lookupClass.getDeclaredConstructor();
        lookupCtor.setAccessible(true);
        Object lookup = lookupCtor.newInstance();
        java.lang.reflect.Method setMethod = lookupClass.getDeclaredMethod(
                "set",
                net.minecraft.core.component.DataComponentType.class,
                Object.class,
                boolean.class,
                int.class
        );
        setMethod.setAccessible(true);

        setMethod.invoke(lookup, null, clientHolder, true, clientKey.hashCode());
        assertEquals(lookup, clientKey);
        assertEquals(clientKey, lookup);
        assertNotEquals(lookup, serverKey);
        assertNotEquals(serverKey, lookup);

        setMethod.invoke(lookup, null, Integer.valueOf(1000), false, valKey1.hashCode());
        assertEquals(lookup, valKey1);
        assertEquals(valKey1, lookup);
    }

    @Test
    void testInternKeepsEqualButDistinctIdentityHoldersSeparate() {
        DataComponentPatchOptHelper.clearCache();
        DataComponentType<Holder<String>> type = DataComponentType.<Holder<String>>builder()
                .persistent(Codec.STRING.xmap(Holder::direct, Holder::value)).build();
        Holder<String> clientHolder = Holder.direct("tombstone:soulbound");
        Holder<String> serverHolder = Holder.direct("tombstone:soulbound");
        assertEquals(clientHolder, serverHolder);
        assertNotSame(clientHolder, serverHolder);

        DataComponentPatch clientPatch = DataComponentPatch.builder().set(type, clientHolder).build();
        DataComponentPatch serverPatch = DataComponentPatch.builder().set(type, serverHolder).build();
        DataComponentPatch clientInterned = DataComponentPatchOptHelper.intern(clientPatch);
        DataComponentPatch serverInterned = DataComponentPatchOptHelper.intern(serverPatch);

        assertSame(clientPatch, clientInterned);
        assertSame(serverPatch, serverInterned);
        assertNotSame(clientInterned, serverInterned,
                "Equal-but-distinct identity Holders must never share a cached patch");

        // Re-interning a fresh patch with the same Holder identity must hit the cache.
        DataComponentPatch clientAgain = DataComponentPatch.builder().set(type, clientHolder).build();
        assertNotSame(clientPatch, clientAgain);
        assertSame(clientInterned, DataComponentPatchOptHelper.intern(clientAgain),
                "Same Holder identity must hit the cached patch");
        assertEquals(2, DataComponentPatchOptHelper.getCacheSize());
        DataComponentPatchOptHelper.clearCache();
    }

    @Test
    void testMultiPatchKeyIsOrderIndependentAndIdentityFlagSensitive() throws Exception {
        Class<?> keyClass = Class.forName("com.atmmemopt.opt.patch.DataComponentPatchOptHelper$MultiPatchKey");
        Constructor<?> ctor = keyClass.getDeclaredConstructor(
                DataComponentType[].class, Object[].class, boolean[].class, int.class
        );
        ctor.setAccessible(true);

        DataComponentType<Integer> t1 = DataComponentType.<Integer>builder().persistent(Codec.INT).build();
        DataComponentType<Integer> t2 = DataComponentType.<Integer>builder().persistent(Codec.INT).build();
        int hash = System.identityHashCode(t1) * 31 + 7 + System.identityHashCode(t2) * 31 + 42;

        Object forward = ctor.newInstance(
                new DataComponentType[]{t1, t2}, new Object[]{7, "x"}, new boolean[]{false, false}, hash);
        Object reverse = ctor.newInstance(
                new DataComponentType[]{t2, t1}, new Object[]{"x", 7}, new boolean[]{false, false}, hash);
        assertEquals(forward, reverse, "Multi-entry patch keys must ignore entry order");
        assertEquals(reverse, forward);
        assertEquals(forward.hashCode(), reverse.hashCode());

        // Same value, different identity flag: must not match (identity mode uses ==).
        Object mixed = ctor.newInstance(
                new DataComponentType[]{t1, t2}, new Object[]{new WeakReference<>(7), "x"},
                new boolean[]{true, false}, hash);
        assertNotEquals(forward, mixed);
        assertNotEquals(mixed, forward);
    }

    @Test
    @SuppressWarnings("unchecked")
    void deadIdentityPartInMultiPatchKeyIsDrained() throws Exception {
        DataComponentPatchOptHelper.clearCache();
        Field cacheField = DataComponentPatchOptHelper.class.getDeclaredField("CACHE");
        cacheField.setAccessible(true);
        ConcurrentHashMap<Object, Object> cache = (ConcurrentHashMap<Object, Object>) cacheField.get(null);
        long bytesBefore = DataComponentPatchOptHelper.getEstimatedKeyBytes();

        DataComponentType<Holder<String>> t1 = DataComponentType.<Holder<String>>builder()
                .persistent(Codec.STRING.xmap(Holder::direct, Holder::value)).build();
        DataComponentType<Holder<String>> t2 = DataComponentType.<Holder<String>>builder()
                .persistent(Codec.STRING.xmap(Holder::direct, Holder::value)).build();
        DataComponentPatch patch = DataComponentPatch.builder()
                .set(t1, Holder.direct("first"))
                .set(t2, Holder.direct("second"))
                .build();
        DataComponentPatchOptHelper.intern(patch);
        assertEquals(1, cache.size());
        Object key = cache.keySet().iterator().next();
        assertEquals("MultiPatchKey", key.getClass().getSimpleName());

        Field valuesField = key.getClass().getDeclaredField("values");
        valuesField.setAccessible(true);
        Object[] values = (Object[]) valuesField.get(key);
        WeakReference<?> part = (WeakReference<?>) values[0];
        assertTrue(part.enqueue(), "identity-mode parts must be registered with the key-part queue");

        Method drain = DataComponentPatchOptHelper.class.getDeclaredMethod("drainQueue");
        drain.setAccessible(true);
        drain.invoke(null);
        assertEquals(0, cache.size(), "a dead key part must evict its exact patch entry");
        assertEquals(bytesBefore, DataComponentPatchOptHelper.getEstimatedKeyBytes());
        DataComponentPatchOptHelper.clearCache();
    }

    @Test
    void testUnsafeAndOverBudgetPatchesAreNotInterned() throws Exception {
        DataComponentPatchOptHelper.clearCache();
        int sizeBefore = DataComponentPatchOptHelper.getCacheSize();
        long skippedBefore = DataComponentPatchOptHelper.getSkippedHeavyKeys();

        // MODE_UNSAFE values are skipped outright, never retained in the cache.
        record FakeModdedValue(String text) {}
        DataComponentType<FakeModdedValue> unsafeType = DataComponentType.<FakeModdedValue>builder()
                .persistent(Codec.STRING.xmap(FakeModdedValue::new, FakeModdedValue::text)).build();
        DataComponentPatch unsafePatch = DataComponentPatch.builder().set(unsafeType, new FakeModdedValue("ring")).build();
        assertSame(unsafePatch, DataComponentPatchOptHelper.intern(unsafePatch));
        assertEquals(sizeBefore, DataComponentPatchOptHelper.getCacheSize());

        // A value-mode patch over the configured payload budget is also rejected.
        Field maxBytes = DataComponentPatchOptHelper.class.getDeclaredField("cachedMaxKeyPayloadBytes");
        Field loaded = DataComponentPatchOptHelper.class.getDeclaredField("configLoaded");
        maxBytes.setAccessible(true);
        loaded.setAccessible(true);
        int prevMax = (int) maxBytes.get(null);
        boolean prevLoaded = (boolean) loaded.get(null);
        try {
            maxBytes.set(null, 1);
            loaded.set(null, true);
            DataComponentType<String> safeType = DataComponentType.<String>builder().persistent(Codec.STRING).build();
            DataComponentPatch bigPatch = DataComponentPatch.builder().set(safeType, "too-long-for-budget").build();
            assertSame(bigPatch, DataComponentPatchOptHelper.intern(bigPatch));
            assertEquals(sizeBefore, DataComponentPatchOptHelper.getCacheSize());
            assertEquals(skippedBefore + 1, DataComponentPatchOptHelper.getSkippedHeavyKeys());
        } finally {
            maxBytes.set(null, prevMax);
            loaded.set(null, prevLoaded);
            DataComponentPatchOptHelper.clearCache();
        }
    }
}
