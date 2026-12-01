package com.atmmemopt;

import com.atmmemopt.config.AtmMemOptConfig;
import com.atmmemopt.mixin.jei.JeiRegistrationWindowMixin;
import com.atmmemopt.opt.jei.JeiTypedItemStackOptHelper;
import com.atmmemopt.opt.resloc.ResourceLocationOptHelper;
import com.mojang.serialization.Codec;
import net.minecraft.core.Holder;
import net.minecraft.core.component.DataComponentPatch;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import org.junit.jupiter.api.Test;

import java.lang.ref.Reference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Wave 16 (Priority A-1): the M12/M28 cache trims may only remove entries whose weak
 * referent is already cleared, must run at the intended lifecycle points, and must be a
 * no-op when the corresponding module is disabled.
 */
class CacheTrimLifecycleTest {

    @Test
    void m12TrimRemovesOnlyClearedReferentsAndKeepsLiveEntries() throws Exception {
        ResourceLocationOptHelper.clearWeakCache();

        ResourceLocation live = ResourceLocation.fromNamespaceAndPath("trim_test", "live");
        ResourceLocation deadEnqueued = ResourceLocation.fromNamespaceAndPath("trim_test", "dead_enqueued");
        ResourceLocation deadSwept = ResourceLocation.fromNamespaceAndPath("trim_test", "dead_swept");
        ResourceLocation internedLive = ResourceLocationOptHelper.intern(live);
        ResourceLocation internedDeadEnqueued = ResourceLocationOptHelper.intern(deadEnqueued);
        ResourceLocation internedDeadSwept = ResourceLocationOptHelper.intern(deadSwept);
        assertNotNull(internedLive);
        assertNotNull(internedDeadEnqueued);
        assertNotNull(internedDeadSwept);

        Map<Object, Object> cache = rawMap(ResourceLocationOptHelper.class, "CACHE");
        Object liveRef = refForReferent(cache, internedLive);
        Object clearedEnqueuedRef = refForReferent(cache, internedDeadEnqueued);
        Object clearedSweptRef = refForReferent(cache, internedDeadSwept);
        assertNotNull(liveRef);
        assertNotNull(clearedEnqueuedRef);
        assertNotNull(clearedSweptRef);

        // One dead ref is enqueued normally; the other is only cleared (the sweep gap).
        ((Reference<?>) clearedEnqueuedRef).clear();
        ((Reference<?>) clearedEnqueuedRef).enqueue();
        ((Reference<?>) clearedSweptRef).clear();

        long trimsBefore = ResourceLocationOptHelper.getTrimRuns();
        long purgedBefore = ResourceLocationOptHelper.getTrimPurged();
        int sizeBefore = cache.size();

        int removed = ResourceLocationOptHelper.trimClearedEntries();

        assertEquals(2, removed, "both provably dead entries must be purged");
        assertEquals(trimsBefore + 1, ResourceLocationOptHelper.getTrimRuns());
        assertEquals(purgedBefore + 2, ResourceLocationOptHelper.getTrimPurged());
        assertEquals(sizeBefore - 2, cache.size());
        assertTrue(cache.containsValue(liveRef), "live entry must stay cached");
        assertFalse(cache.containsValue(clearedEnqueuedRef));
        assertFalse(cache.containsValue(clearedSweptRef));
        assertSame(internedLive, ((Reference<?>) liveRef).get());
        assertEquals(sizeBefore - 2, ResourceLocationOptHelper.getLastTrimAfter());
        assertEquals(sizeBefore, ResourceLocationOptHelper.getLastTrimBefore());

        ResourceLocationOptHelper.clearWeakCache();
    }

    @Test
    void m28TrimRemovesOnlyClearedReferentsAndKeepsLiveEntries() throws Exception {
        JeiTypedItemStackOptHelper.clearCache();

        Holder<Item> livePlainHolder = newIdentityHolder();
        Holder<Item> deadPlainHolder = newIdentityHolder();
        Holder<Item> sweptPlainHolder = newIdentityHolder();
        Object livePlain = new Object();
        Object deadPlain = new Object();
        Object sweptPlain = new Object();
        JeiTypedItemStackOptHelper.internPlain(livePlainHolder, livePlain);
        JeiTypedItemStackOptHelper.internPlain(deadPlainHolder, deadPlain);
        JeiTypedItemStackOptHelper.internPlain(sweptPlainHolder, sweptPlain);

        Map<Object, Object> plainCache = rawMap(JeiTypedItemStackOptHelper.class, "PLAIN_CACHE");
        Object livePlainRef = plainCache.get(livePlainHolder);
        Object deadPlainRef = plainCache.get(deadPlainHolder);
        Object sweptPlainRef = plainCache.get(sweptPlainHolder);
        assertNotNull(livePlainRef);
        assertNotNull(deadPlainRef);
        assertNotNull(sweptPlainRef);

        Holder<Item> livePatchedHolder = newIdentityHolder();
        Holder<Item> deadPatchedHolder = newIdentityHolder();
        DataComponentType<Integer> type = DataComponentType.<Integer>builder().persistent(Codec.INT).build();
        DataComponentPatch livePatch = DataComponentPatch.builder().set(type, 1).build();
        DataComponentPatch deadPatch = DataComponentPatch.builder().set(type, 2).build();
        Object livePatched = new Object();
        Object deadPatched = new Object();
        JeiTypedItemStackOptHelper.intern(livePatchedHolder, livePatch, livePatched);
        JeiTypedItemStackOptHelper.intern(deadPatchedHolder, deadPatch, deadPatched);

        Map<Object, Object> patchedCache = rawMap(JeiTypedItemStackOptHelper.class, "PATCHED_CACHE");
        Object livePatchedRef = refForReferent(patchedCache, livePatched);
        Object deadPatchedRef = refForReferent(patchedCache, deadPatched);
        assertNotNull(livePatchedRef);
        assertNotNull(deadPatchedRef);

        // Clear only after every intern call: intern() opportunistically drains the queue,
        // which would otherwise consume the enqueued ref before the trim under test runs.
        ((Reference<?>) deadPlainRef).clear();
        ((Reference<?>) deadPlainRef).enqueue();
        ((Reference<?>) sweptPlainRef).clear();
        ((Reference<?>) deadPatchedRef).clear();
        ((Reference<?>) deadPatchedRef).enqueue();

        long trimsBefore = JeiTypedItemStackOptHelper.getTrimRuns();
        long purgedBefore = JeiTypedItemStackOptHelper.getTrimPurged();
        int plainBefore = plainCache.size();
        int patchedBefore = patchedCache.size();

        int removed = JeiTypedItemStackOptHelper.trimClearedEntries();

        assertEquals(3, removed, "two cleared plain entries + one cleared patched entry");
        assertEquals(trimsBefore + 1, JeiTypedItemStackOptHelper.getTrimRuns());
        assertEquals(purgedBefore + 3, JeiTypedItemStackOptHelper.getTrimPurged());
        assertSame(livePlain, ((Reference<?>) plainCache.get(livePlainHolder)).get(),
                "live plain entry must stay cached");
        assertSame(livePatched, ((Reference<?>) patchedCache.get(livePatchedRef)).get(),
                "live patched entry must stay cached");
        assertEquals(plainBefore - 2, plainCache.size());
        assertEquals(patchedBefore - 1, patchedCache.size());
        assertEquals(plainBefore + patchedBefore, JeiTypedItemStackOptHelper.getLastTrimBefore());
        assertEquals(plainBefore - 2 + patchedBefore - 1, JeiTypedItemStackOptHelper.getLastTrimAfter());

        JeiTypedItemStackOptHelper.clearCache();
    }

    @Test
    void jeiRegistrationEndHookRunsTheM28Trim() throws Exception {
        JeiTypedItemStackOptHelper.clearCache();
        long trimsBefore = JeiTypedItemStackOptHelper.getTrimRuns();

        JeiRegistrationWindowMixin mixin = new JeiRegistrationWindowMixin();
        Method close = JeiRegistrationWindowMixin.class.getDeclaredMethod("atmmemopt$closeRegistrationWindow");
        close.setAccessible(true);
        close.invoke(mixin);

        assertEquals(trimsBefore + 1, JeiTypedItemStackOptHelper.getTrimRuns(),
                "the existing JEI registration-end lifecycle point must run the M28 trim");
        JeiTypedItemStackOptHelper.clearCache();
    }

    @Test
    void reloadCompletionHookRunsTheM12Trim() {
        ResourceLocationOptHelper.clearWeakCache();
        long trimsBefore = ResourceLocationOptHelper.getTrimRuns();
        long purgedBefore = ResourceLocationOptHelper.getTrimPurged();

        AtmMemOpt.onReloadCompletion();

        assertEquals(trimsBefore + 1, ResourceLocationOptHelper.getTrimRuns(),
                "the existing reload/startup-completion hook must run the M12 trim");
        assertEquals(purgedBefore, ResourceLocationOptHelper.getTrimPurged());
        ResourceLocationOptHelper.clearWeakCache();
    }

    @Test
    void trimsAreNoOpsWhenTheirModulesAreDisabled() throws Exception {
        ResourceLocationOptHelper.clearWeakCache();
        JeiTypedItemStackOptHelper.clearCache();

        long m12Trims = ResourceLocationOptHelper.getTrimRuns();
        long m12Purged = ResourceLocationOptHelper.getTrimPurged();
        long m28Trims = JeiTypedItemStackOptHelper.getTrimRuns();
        long m28Purged = JeiTypedItemStackOptHelper.getTrimPurged();

        setTrimEnabled(ResourceLocationOptHelper.class, false);
        setTrimEnabled(JeiTypedItemStackOptHelper.class, false);
        try {
            AtmMemOpt.onReloadCompletion();
            JeiRegistrationWindowMixin mixin = new JeiRegistrationWindowMixin();
            Method close = JeiRegistrationWindowMixin.class.getDeclaredMethod("atmmemopt$closeRegistrationWindow");
            close.setAccessible(true);
            close.invoke(mixin);

            assertEquals(m12Trims, ResourceLocationOptHelper.getTrimRuns());
            assertEquals(m12Purged, ResourceLocationOptHelper.getTrimPurged());
            assertEquals(m28Trims, JeiTypedItemStackOptHelper.getTrimRuns());
            assertEquals(m28Purged, JeiTypedItemStackOptHelper.getTrimPurged());
            assertEquals(0, ResourceLocationOptHelper.trimClearedEntries());
            assertEquals(0, JeiTypedItemStackOptHelper.trimClearedEntries());
        } finally {
            setTrimEnabled(ResourceLocationOptHelper.class, true);
            setTrimEnabled(JeiTypedItemStackOptHelper.class, true);
            ResourceLocationOptHelper.clearWeakCache();
            JeiTypedItemStackOptHelper.clearCache();
        }
    }

    @Test
    void m12LookupIdentityAndRecomputeEqualityAcrossTrim() throws Exception {
        ResourceLocationOptHelper.clearWeakCache();

        ResourceLocation live = ResourceLocation.fromNamespaceAndPath("trim_id", "live");
        ResourceLocation dead = ResourceLocation.fromNamespaceAndPath("trim_id", "dead");
        ResourceLocation internedLive = ResourceLocationOptHelper.intern(live);
        ResourceLocation internedDead = ResourceLocationOptHelper.intern(dead);

        assertSame(internedLive, ResourceLocationOptHelper.intern(
                ResourceLocation.fromNamespaceAndPath("trim_id", "live")));

        Map<Object, Object> cache = rawMap(ResourceLocationOptHelper.class, "CACHE");
        Object deadRef = refForReferent(cache, internedDead);
        assertNotNull(deadRef);
        ((Reference<?>) deadRef).clear();

        int removed = ResourceLocationOptHelper.trimClearedEntries();
        assertEquals(1, removed);

        // Live entry keeps exact identity across the trim.
        assertSame(internedLive, ResourceLocationOptHelper.intern(
                ResourceLocation.fromNamespaceAndPath("trim_id", "live")));

        // Trimmed dead key recomputes to an equal ResourceLocation and re-interns cleanly.
        ResourceLocation recomputed = ResourceLocation.fromNamespaceAndPath("trim_id", "dead");
        ResourceLocation afterTrim = ResourceLocationOptHelper.intern(recomputed);
        assertEquals(dead, afterTrim);
        assertSame(recomputed, afterTrim);

        ResourceLocationOptHelper.clearWeakCache();
    }

    @Test
    void m28LookupIdentityAndRecomputeEqualityAcrossTrim() throws Exception {
        JeiTypedItemStackOptHelper.clearCache();

        Holder<Item> livePlainHolder = newIdentityHolder();
        Holder<Item> livePatchedHolder = newIdentityHolder();
        Holder<Item> deadPatchedHolder = newIdentityHolder();
        DataComponentType<Integer> type = DataComponentType.<Integer>builder().persistent(Codec.INT).build();
        DataComponentPatch livePatch = DataComponentPatch.builder().set(type, 10).build();
        DataComponentPatch deadPatch = DataComponentPatch.builder().set(type, 20).build();
        Object livePlain = new Object();
        Object livePatched = new Object();
        Object deadPatched = new Object();

        JeiTypedItemStackOptHelper.internPlain(livePlainHolder, livePlain);
        JeiTypedItemStackOptHelper.intern(livePatchedHolder, livePatch, livePatched);
        JeiTypedItemStackOptHelper.intern(deadPatchedHolder, deadPatch, deadPatched);

        assertSame(livePlain, JeiTypedItemStackOptHelper.internPlain(livePlainHolder, new Object()));
        assertSame(livePatched, JeiTypedItemStackOptHelper.intern(livePatchedHolder, livePatch, new Object()));

        Map<Object, Object> patchedCache = rawMap(JeiTypedItemStackOptHelper.class, "PATCHED_CACHE");
        Object deadPatchedRef = refForReferent(patchedCache, deadPatched);
        assertNotNull(deadPatchedRef);
        ((Reference<?>) deadPatchedRef).clear();

        int removed = JeiTypedItemStackOptHelper.trimClearedEntries();
        assertEquals(1, removed);

        // Live plain & patched entries keep exact identity across the trim.
        assertSame(livePlain, JeiTypedItemStackOptHelper.internPlain(livePlainHolder, new Object()));
        assertSame(livePatched, JeiTypedItemStackOptHelper.intern(livePatchedHolder, livePatch, new Object()));

        // Trimmed dead key re-interns cleanly on recompute.
        Object recomputed = new Object();
        assertSame(recomputed, JeiTypedItemStackOptHelper.intern(deadPatchedHolder, deadPatch, recomputed));

        JeiTypedItemStackOptHelper.clearCache();
    }

    @Test
    void m12TrimIsNoOpDuringActiveReloadBurst() throws Exception {
        ResourceLocationOptHelper.clearWeakCache();

        ResourceLocation dead = ResourceLocation.fromNamespaceAndPath("trim_burst", "dead");
        ResourceLocation internedDead = ResourceLocationOptHelper.intern(dead);
        Map<Object, Object> cache = rawMap(ResourceLocationOptHelper.class, "CACHE");
        Object deadRef = refForReferent(cache, internedDead);
        assertNotNull(deadRef);
        ((Reference<?>) deadRef).clear();

        long trimsBefore = ResourceLocationOptHelper.getTrimRuns();
        long purgedBefore = ResourceLocationOptHelper.getTrimPurged();

        ResourceLocationOptHelper.beginReload();
        try {
            assertTrue(ResourceLocationOptHelper.isReloadActive());
            assertEquals(0, AtmMemOpt.onReloadCompletion());
            assertEquals(0, ResourceLocationOptHelper.trimClearedEntries());
            assertEquals(trimsBefore, ResourceLocationOptHelper.getTrimRuns());
            assertEquals(purgedBefore, ResourceLocationOptHelper.getTrimPurged());
            assertEquals(1, cache.size(), "dead entry must not be trimmed during an active reload burst");
        } finally {
            ResourceLocationOptHelper.endReload();
        }

        assertFalse(ResourceLocationOptHelper.isReloadActive());
        assertEquals(1, AtmMemOpt.onReloadCompletion());
        assertEquals(trimsBefore + 1, ResourceLocationOptHelper.getTrimRuns());
        assertEquals(purgedBefore + 1, ResourceLocationOptHelper.getTrimPurged());
        assertEquals(0, cache.size());

        ResourceLocationOptHelper.clearWeakCache();
    }

    @Test
    void m28TrimIsNoOpDuringActiveRegistrationBurst() throws Exception {
        JeiTypedItemStackOptHelper.clearCache();

        Holder<Item> deadHolder = newIdentityHolder();
        Object deadPlain = new Object();
        JeiTypedItemStackOptHelper.internPlain(deadHolder, deadPlain);
        Map<Object, Object> plainCache = rawMap(JeiTypedItemStackOptHelper.class, "PLAIN_CACHE");
        Object deadRef = plainCache.get(deadHolder);
        assertNotNull(deadRef);
        ((Reference<?>) deadRef).clear();

        long trimsBefore = JeiTypedItemStackOptHelper.getTrimRuns();
        long purgedBefore = JeiTypedItemStackOptHelper.getTrimPurged();

        JeiTypedItemStackOptHelper.beginRegistration();
        try {
            assertTrue(JeiTypedItemStackOptHelper.isRegistrationActive());
            assertEquals(0, JeiTypedItemStackOptHelper.trimClearedEntries());
            assertEquals(trimsBefore, JeiTypedItemStackOptHelper.getTrimRuns());
            assertEquals(purgedBefore, JeiTypedItemStackOptHelper.getTrimPurged());
            assertEquals(1, plainCache.size(), "dead entry must not be trimmed during an active JEI registration burst");
        } finally {
            JeiTypedItemStackOptHelper.endRegistration();
        }

        assertFalse(JeiTypedItemStackOptHelper.isRegistrationActive());
        assertEquals(1, JeiTypedItemStackOptHelper.trimClearedEntries());
        assertEquals(trimsBefore + 1, JeiTypedItemStackOptHelper.getTrimRuns());
        assertEquals(purgedBefore + 1, JeiTypedItemStackOptHelper.getTrimPurged());
        assertEquals(0, plainCache.size());

        JeiTypedItemStackOptHelper.clearCache();
    }

    @Test
    void postLoadCacheTrimOffSkipsTrimWhileInterningStaysActive() throws Exception {
        assertTrue(AtmMemOptConfig.ENABLE_POST_LOAD_CACHE_TRIM.getDefault());
        ResourceLocationOptHelper.clearWeakCache();
        JeiTypedItemStackOptHelper.clearCache();

        long m12Trims = ResourceLocationOptHelper.getTrimRuns();
        long m12Purged = ResourceLocationOptHelper.getTrimPurged();
        long m28Trims = JeiTypedItemStackOptHelper.getTrimRuns();
        long m28Purged = JeiTypedItemStackOptHelper.getTrimPurged();

        setTrimEnabled(ResourceLocationOptHelper.class, false);
        setTrimEnabled(JeiTypedItemStackOptHelper.class, false);
        try {
            ResourceLocation rl = ResourceLocation.fromNamespaceAndPath("trim_off", "kept");
            ResourceLocation internedRl = ResourceLocationOptHelper.intern(rl);
            assertSame(internedRl, ResourceLocationOptHelper.intern(
                    ResourceLocation.fromNamespaceAndPath("trim_off", "kept")),
                    "M12 interning must remain active when post-load trim is OFF");

            Holder<Item> holder = newIdentityHolder();
            Object plain = new Object();
            JeiTypedItemStackOptHelper.internPlain(holder, plain);
            assertSame(plain, JeiTypedItemStackOptHelper.internPlain(holder, new Object()),
                    "M28 interning must remain active when post-load trim is OFF");

            assertEquals(0, AtmMemOpt.onReloadCompletion());
            assertEquals(0, JeiTypedItemStackOptHelper.trimClearedEntries());
            assertEquals(m12Trims, ResourceLocationOptHelper.getTrimRuns());
            assertEquals(m12Purged, ResourceLocationOptHelper.getTrimPurged());
            assertEquals(m28Trims, JeiTypedItemStackOptHelper.getTrimRuns());
            assertEquals(m28Purged, JeiTypedItemStackOptHelper.getTrimPurged());
        } finally {
            setTrimEnabled(ResourceLocationOptHelper.class, true);
            setTrimEnabled(JeiTypedItemStackOptHelper.class, true);
            ResourceLocationOptHelper.clearWeakCache();
            JeiTypedItemStackOptHelper.clearCache();
        }
    }

    @Test
    void m28TrimEvictsPatchedEntriesWithDeadPatchRef() throws Exception {
        JeiTypedItemStackOptHelper.clearCache();

        Holder<Item> liveHolder = newIdentityHolder();
        Holder<Item> deadPatchHolder = newIdentityHolder();
        DataComponentType<Integer> type = DataComponentType.<Integer>builder().persistent(Codec.INT).build();
        DataComponentPatch livePatch = DataComponentPatch.builder().set(type, 100).build();
        DataComponentPatch deadPatch = DataComponentPatch.builder().set(type, 200).build();
        Object livePatched = new Object();
        Object deadPatchValue = new Object();

        JeiTypedItemStackOptHelper.intern(liveHolder, livePatch, livePatched);
        JeiTypedItemStackOptHelper.intern(deadPatchHolder, deadPatch, deadPatchValue);

        Map<Object, Object> patchedCache = rawMap(JeiTypedItemStackOptHelper.class, "PATCHED_CACHE");
        Object livePatchedRef = refForReferent(patchedCache, livePatched);
        Object deadPatchKeyRef = refForReferent(patchedCache, deadPatchValue);
        assertNotNull(livePatchedRef);
        assertNotNull(deadPatchKeyRef);

        // Clear only KeyedPatchedRef.patchRef while keeping the value referent strongly alive.
        Field patchRefField = deadPatchKeyRef.getClass().getDeclaredField("patchRef");
        patchRefField.setAccessible(true);
        ((Reference<?>) patchRefField.get(deadPatchKeyRef)).clear();
        assertSame(deadPatchValue, ((Reference<?>) deadPatchKeyRef).get(),
                "value referent stays live; only patchRef is cleared");

        long trimsBefore = JeiTypedItemStackOptHelper.getTrimRuns();
        long purgedBefore = JeiTypedItemStackOptHelper.getTrimPurged();

        int removed = JeiTypedItemStackOptHelper.trimClearedEntries();

        assertEquals(1, removed, "entry with dead patchRef can never match again and must be evicted");
        assertEquals(trimsBefore + 1, JeiTypedItemStackOptHelper.getTrimRuns());
        assertEquals(purgedBefore + 1, JeiTypedItemStackOptHelper.getTrimPurged());
        assertEquals(2, JeiTypedItemStackOptHelper.getLastTrimBefore());
        assertEquals(1, JeiTypedItemStackOptHelper.getLastTrimAfter());
        assertEquals(1, patchedCache.size());
        assertTrue(patchedCache.containsValue(livePatchedRef), "live patched entry must remain");
        assertFalse(patchedCache.containsValue(deadPatchKeyRef), "dead patchRef entry must be removed");

        JeiTypedItemStackOptHelper.clearCache();
    }

    private static Object refForReferent(Map<Object, Object> cache, Object referent) {
        for (Object value : cache.values()) {
            if (value instanceof Reference<?> ref && ref.get() == referent) {
                return value;
            }
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    private static Map<Object, Object> rawMap(Class<?> owner, String fieldName) throws Exception {
        Field field = owner.getDeclaredField(fieldName);
        field.setAccessible(true);
        return (Map<Object, Object>) field.get(null);
    }

    private static void setTrimEnabled(Class<?> owner, boolean enabled) throws Exception {
        Field field = owner.getDeclaredField("trimEnabled");
        field.setAccessible(true);
        field.setBoolean(null, enabled);
    }

    /**
     * Holder.Direct equality compares its value, so a fresh value object gives a stable
     * identity key without needing a live Item registry.
     */
    @SuppressWarnings("unchecked")
    private static Holder<Item> newIdentityHolder() {
        return (Holder<Item>) (Holder<?>) Holder.direct(new Object());
    }
}
