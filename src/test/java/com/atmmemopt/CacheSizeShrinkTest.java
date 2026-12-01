package com.atmmemopt;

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

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Wave 29 (Priority A-1): verifies the epoch-based cold-entry shrink for M12
 * (ResourceLocation) and M28 (JEI TypedItemStack).
 */
class CacheSizeShrinkTest {

    @Test
    void m12ShrinkEvictsColdOneShotEntriesAndRetainsHotEntriesAcrossEpochs() throws Exception {
        ResourceLocationOptHelper.clearWeakCache();
        try {
            ResourceLocation hot = ResourceLocation.fromNamespaceAndPath("shrink_m12", "hot");
            ResourceLocation warm = ResourceLocation.fromNamespaceAndPath("shrink_m12", "warm");
            ResourceLocation cold = ResourceLocation.fromNamespaceAndPath("shrink_m12", "cold");

            ResourceLocation internedHot = ResourceLocationOptHelper.intern(hot);
            ResourceLocation internedWarm = ResourceLocationOptHelper.intern(warm);
            ResourceLocation internedCold = ResourceLocationOptHelper.intern(cold);

            // Touch hot and warm before the first shrink (boundary: touched just before shrink).
            assertSame(internedHot, ResourceLocationOptHelper.intern(
                    ResourceLocation.fromNamespaceAndPath("shrink_m12", "hot")));
            assertSame(internedWarm, ResourceLocationOptHelper.intern(
                    ResourceLocation.fromNamespaceAndPath("shrink_m12", "warm")));
            // cold is never looked up again (one-shot).

            long runsBefore = ResourceLocationOptHelper.getShrinkRuns();
            long evictedBefore = ResourceLocationOptHelper.getShrinkEvicted();
            long bytesBefore = ResourceLocationOptHelper.getEstimatedShrinkBytesFreed();

            int evicted1 = ResourceLocationOptHelper.shrinkColdEntries();

            assertEquals(1, evicted1, "only the untouched one-shot entry must be evicted");
            assertEquals(runsBefore + 1, ResourceLocationOptHelper.getShrinkRuns());
            assertEquals(evictedBefore + 1, ResourceLocationOptHelper.getShrinkEvicted());
            assertEquals(3, ResourceLocationOptHelper.getLastShrinkBefore());
            assertEquals(2, ResourceLocationOptHelper.getLastShrinkAfter());
            assertTrue(ResourceLocationOptHelper.getEstimatedShrinkBytesFreed() > bytesBefore);

            // Lookup identity for hot entry is preserved; touching it stamps it for the new epoch.
            assertSame(internedHot, ResourceLocationOptHelper.intern(
                    ResourceLocation.fromNamespaceAndPath("shrink_m12", "hot")));

            // Cold entry was evicted: lookup recomputes an equal ResourceLocation and re-interns it.
            ResourceLocation recomputedCold = ResourceLocation.fromNamespaceAndPath("shrink_m12", "cold");
            ResourceLocation afterShrink = ResourceLocationOptHelper.intern(recomputedCold);
            assertEquals(internedCold, afterShrink);
            assertSame(recomputedCold, afterShrink);
            assertNotSame(internedCold, afterShrink);

            // Second shrink: warm was NOT touched in the new epoch -> evicted.
            // recomputedCold was only inserted (never hit) -> evicted.
            // hot WAS touched in the new epoch -> retained.
            int evicted2 = ResourceLocationOptHelper.shrinkColdEntries();
            assertEquals(2, evicted2, "warm (untouched in epoch 2) and newly-inserted cold must be evicted");
            assertEquals(1, rawMap(ResourceLocationOptHelper.class, "CACHE").size());
            assertSame(internedHot, ResourceLocationOptHelper.intern(
                    ResourceLocation.fromNamespaceAndPath("shrink_m12", "hot")));
        } finally {
            ResourceLocationOptHelper.clearWeakCache();
        }
    }

    @Test
    void m28ShrinkEvictsColdEntriesAndRetainsHotEntriesAcrossEpochs() throws Exception {
        JeiTypedItemStackOptHelper.clearCache();
        try {
            Holder<Item> hotPlainHolder = newIdentityHolder();
            Holder<Item> coldPlainHolder = newIdentityHolder();
            Holder<Item> hotPatchedHolder = newIdentityHolder();
            Holder<Item> warmPatchedHolder = newIdentityHolder();
            Holder<Item> coldPatchedHolder = newIdentityHolder();

            DataComponentType<Integer> type = DataComponentType.<Integer>builder().persistent(Codec.INT).build();
            DataComponentPatch hotPatch = DataComponentPatch.builder().set(type, 1).build();
            DataComponentPatch warmPatch = DataComponentPatch.builder().set(type, 2).build();
            DataComponentPatch coldPatch = DataComponentPatch.builder().set(type, 3).build();

            Object hotPlain = new Object();
            Object coldPlain = new Object();
            Object hotPatched = new Object();
            Object warmPatched = new Object();
            Object coldPatched = new Object();

            JeiTypedItemStackOptHelper.internPlain(hotPlainHolder, hotPlain);
            JeiTypedItemStackOptHelper.internPlain(coldPlainHolder, coldPlain);
            JeiTypedItemStackOptHelper.intern(hotPatchedHolder, hotPatch, hotPatched);
            JeiTypedItemStackOptHelper.intern(warmPatchedHolder, warmPatch, warmPatched);
            JeiTypedItemStackOptHelper.intern(coldPatchedHolder, coldPatch, coldPatched);

            // Touch hotPlain, hotPatched, warmPatched just before shrink 1.
            assertSame(hotPlain, JeiTypedItemStackOptHelper.internPlain(hotPlainHolder, new Object()));
            assertSame(hotPatched, JeiTypedItemStackOptHelper.intern(hotPatchedHolder, hotPatch, new Object()));
            assertSame(warmPatched, JeiTypedItemStackOptHelper.intern(warmPatchedHolder, warmPatch, new Object()));

            long runsBefore = JeiTypedItemStackOptHelper.getShrinkRuns();
            long evictedBefore = JeiTypedItemStackOptHelper.getShrinkEvicted();
            long bytesBefore = JeiTypedItemStackOptHelper.getEstimatedShrinkBytesFreed();

            int evicted1 = JeiTypedItemStackOptHelper.shrinkColdEntries();

            assertEquals(2, evicted1, "coldPlain and coldPatched must be evicted");
            assertEquals(runsBefore + 1, JeiTypedItemStackOptHelper.getShrinkRuns());
            assertEquals(evictedBefore + 2, JeiTypedItemStackOptHelper.getShrinkEvicted());
            assertEquals(5, JeiTypedItemStackOptHelper.getLastShrinkBefore());
            assertEquals(3, JeiTypedItemStackOptHelper.getLastShrinkAfter());
            assertTrue(JeiTypedItemStackOptHelper.getEstimatedShrinkBytesFreed() > bytesBefore);

            // Retained hot entries keep exact identity and get stamped for epoch 2.
            assertSame(hotPlain, JeiTypedItemStackOptHelper.internPlain(hotPlainHolder, new Object()));
            assertSame(hotPatched, JeiTypedItemStackOptHelper.intern(hotPatchedHolder, hotPatch, new Object()));

            // Evicted cold entry re-interns cleanly on recompute.
            Object recomputedCold = new Object();
            assertSame(recomputedCold, JeiTypedItemStackOptHelper.intern(coldPatchedHolder, coldPatch, recomputedCold));

            // Second shrink: warmPatched (untouched in epoch 2) + recomputedCold (0 hits) evicted.
            int evicted2 = JeiTypedItemStackOptHelper.shrinkColdEntries();
            assertEquals(2, evicted2);
            assertEquals(1, rawMap(JeiTypedItemStackOptHelper.class, "PLAIN_CACHE").size());
            assertEquals(1, rawMap(JeiTypedItemStackOptHelper.class, "PATCHED_CACHE").size());
            assertSame(hotPlain, JeiTypedItemStackOptHelper.internPlain(hotPlainHolder, new Object()));
            assertSame(hotPatched, JeiTypedItemStackOptHelper.intern(hotPatchedHolder, hotPatch, new Object()));
        } finally {
            JeiTypedItemStackOptHelper.clearCache();
        }
    }

    @Test
    void m12ShrinkIsNoOpDuringActiveReloadBurstAndRunsOnReloadCompletion() throws Exception {
        ResourceLocationOptHelper.clearWeakCache();
        try {
            ResourceLocationOptHelper.intern(ResourceLocation.fromNamespaceAndPath("shrink_burst", "cold"));
            long runsBefore = ResourceLocationOptHelper.getShrinkRuns();
            long evictedBefore = ResourceLocationOptHelper.getShrinkEvicted();

            ResourceLocationOptHelper.beginReload();
            try {
                assertEquals(0, ResourceLocationOptHelper.shrinkColdEntries());
                assertEquals(0, AtmMemOpt.onReloadCompletion());
                assertEquals(runsBefore, ResourceLocationOptHelper.getShrinkRuns());
                assertEquals(evictedBefore, ResourceLocationOptHelper.getShrinkEvicted());
                assertEquals(1, rawMap(ResourceLocationOptHelper.class, "CACHE").size());
            } finally {
                ResourceLocationOptHelper.endReload();
            }

            assertEquals(1, AtmMemOpt.onReloadCompletion());
            assertEquals(runsBefore + 1, ResourceLocationOptHelper.getShrinkRuns());
            assertEquals(evictedBefore + 1, ResourceLocationOptHelper.getShrinkEvicted());
            assertEquals(0, rawMap(ResourceLocationOptHelper.class, "CACHE").size());
        } finally {
            ResourceLocationOptHelper.clearWeakCache();
        }
    }

    @Test
    void m28ShrinkIsNoOpDuringActiveRegistrationBurstAndRunsOnRegistrationEnd() throws Exception {
        JeiTypedItemStackOptHelper.clearCache();
        try {
            Holder<Item> holder = newIdentityHolder();
            JeiTypedItemStackOptHelper.internPlain(holder, new Object());
            long runsBefore = JeiTypedItemStackOptHelper.getShrinkRuns();
            long evictedBefore = JeiTypedItemStackOptHelper.getShrinkEvicted();

            JeiTypedItemStackOptHelper.beginRegistration();
            try {
                assertEquals(0, JeiTypedItemStackOptHelper.shrinkColdEntries());
                assertEquals(runsBefore, JeiTypedItemStackOptHelper.getShrinkRuns());
                assertEquals(evictedBefore, JeiTypedItemStackOptHelper.getShrinkEvicted());
                assertEquals(1, rawMap(JeiTypedItemStackOptHelper.class, "PLAIN_CACHE").size());
            } finally {
                JeiTypedItemStackOptHelper.endRegistration();
            }

            JeiRegistrationWindowMixin mixin = new JeiRegistrationWindowMixin();
            Method close = JeiRegistrationWindowMixin.class.getDeclaredMethod("atmmemopt$closeRegistrationWindow");
            close.setAccessible(true);
            close.invoke(mixin);

            assertEquals(runsBefore + 1, JeiTypedItemStackOptHelper.getShrinkRuns());
            assertEquals(evictedBefore + 1, JeiTypedItemStackOptHelper.getShrinkEvicted());
            assertEquals(0, rawMap(JeiTypedItemStackOptHelper.class, "PLAIN_CACHE").size());
        } finally {
            JeiTypedItemStackOptHelper.clearCache();
        }
    }

    @Test
    void shrinkIsNoOpWhenPostLoadCacheTrimIsOff() throws Exception {
        ResourceLocationOptHelper.clearWeakCache();
        JeiTypedItemStackOptHelper.clearCache();

        long m12Runs = ResourceLocationOptHelper.getShrinkRuns();
        long m12Evicted = ResourceLocationOptHelper.getShrinkEvicted();
        long m28Runs = JeiTypedItemStackOptHelper.getShrinkRuns();
        long m28Evicted = JeiTypedItemStackOptHelper.getShrinkEvicted();

        setTrimEnabled(ResourceLocationOptHelper.class, false);
        setTrimEnabled(JeiTypedItemStackOptHelper.class, false);
        try {
            ResourceLocation rl = ResourceLocation.fromNamespaceAndPath("shrink_off", "cold");
            ResourceLocationOptHelper.intern(rl);
            Holder<Item> holder = newIdentityHolder();
            JeiTypedItemStackOptHelper.internPlain(holder, new Object());

            assertFalse(ResourceLocationOptHelper.isTrimEnabled());
            assertFalse(JeiTypedItemStackOptHelper.isTrimEnabled());
            assertEquals(0, ResourceLocationOptHelper.shrinkColdEntries());
            assertEquals(0, AtmMemOpt.onReloadCompletion());
            assertEquals(0, JeiTypedItemStackOptHelper.shrinkColdEntries());

            assertEquals(m12Runs, ResourceLocationOptHelper.getShrinkRuns());
            assertEquals(m12Evicted, ResourceLocationOptHelper.getShrinkEvicted());
            assertEquals(m28Runs, JeiTypedItemStackOptHelper.getShrinkRuns());
            assertEquals(m28Evicted, JeiTypedItemStackOptHelper.getShrinkEvicted());
            assertEquals(1, rawMap(ResourceLocationOptHelper.class, "CACHE").size());
            assertEquals(1, rawMap(JeiTypedItemStackOptHelper.class, "PLAIN_CACHE").size());
        } finally {
            setTrimEnabled(ResourceLocationOptHelper.class, true);
            setTrimEnabled(JeiTypedItemStackOptHelper.class, true);
            ResourceLocationOptHelper.clearWeakCache();
            JeiTypedItemStackOptHelper.clearCache();
        }
    }

    @Test
    void m28DoubleCloseWindowOnNormalJeiStartShrinksOnlyOnceAndRetainsHotEntries() throws Exception {
        JeiTypedItemStackOptHelper.clearCache();
        try {
            Holder<Item> hotPlainHolder = newIdentityHolder();
            Holder<Item> coldPlainHolder = newIdentityHolder();
            Holder<Item> hotPatchedHolder = newIdentityHolder();
            Holder<Item> coldPatchedHolder = newIdentityHolder();

            DataComponentType<Integer> type = DataComponentType.<Integer>builder().persistent(Codec.INT).build();
            DataComponentPatch hotPatch = DataComponentPatch.builder().set(type, 10).build();
            DataComponentPatch coldPatch = DataComponentPatch.builder().set(type, 20).build();

            Object hotPlain = new Object();
            Object coldPlain = new Object();
            Object hotPatched = new Object();
            Object coldPatched = new Object();

            long runsBefore = JeiTypedItemStackOptHelper.getShrinkRuns();
            long evictedBefore = JeiTypedItemStackOptHelper.getShrinkEvicted();

            // 1. JEI start HEAD opens the registration window.
            JeiTypedItemStackOptHelper.beginRegistration();
            JeiTypedItemStackOptHelper.internPlain(hotPlainHolder, hotPlain);
            JeiTypedItemStackOptHelper.internPlain(coldPlainHolder, coldPlain);
            JeiTypedItemStackOptHelper.intern(hotPatchedHolder, hotPatch, hotPatched);
            JeiTypedItemStackOptHelper.intern(coldPatchedHolder, coldPatch, coldPatched);

            // Hot entries are looked up during registration; cold entries are one-shot.
            assertSame(hotPlain, JeiTypedItemStackOptHelper.internPlain(hotPlainHolder, new Object()));
            assertSame(hotPatched, JeiTypedItemStackOptHelper.intern(hotPatchedHolder, hotPatch, new Object()));

            // 2. JeiStarter.start() RETURN closes the window (first close).
            JeiRegistrationWindowMixin mixin = new JeiRegistrationWindowMixin();
            Method close = JeiRegistrationWindowMixin.class.getDeclaredMethod("atmmemopt$closeRegistrationWindow");
            close.setAccessible(true);
            close.invoke(mixin);

            // 3. StartEventObserver.transitionState finally closes the window immediately after (second close).
            JeiTypedItemStackOptHelper.closeRegistrationWindow();

            // Must shrink exactly once for the window, evicting only the 2 cold entries and retaining both hot entries.
            assertEquals(runsBefore + 1, JeiTypedItemStackOptHelper.getShrinkRuns(),
                    "paired RETURN + finally close must shrink at most once per JEI start window");
            assertEquals(evictedBefore + 2, JeiTypedItemStackOptHelper.getShrinkEvicted(),
                    "only cold one-shot entries should be evicted");
            assertEquals(1, rawMap(JeiTypedItemStackOptHelper.class, "PLAIN_CACHE").size());
            assertEquals(1, rawMap(JeiTypedItemStackOptHelper.class, "PATCHED_CACHE").size());
            assertSame(hotPlain, JeiTypedItemStackOptHelper.internPlain(hotPlainHolder, new Object()),
                    "hot plain entry must survive normal JEI start");
            assertSame(hotPatched, JeiTypedItemStackOptHelper.intern(hotPatchedHolder, hotPatch, new Object()),
                    "hot patched entry must survive normal JEI start");

            // 4. A subsequent JEI start window gets its own single shrink.
            JeiTypedItemStackOptHelper.beginRegistration();
            JeiTypedItemStackOptHelper.closeRegistrationWindow();
            assertEquals(runsBefore + 2, JeiTypedItemStackOptHelper.getShrinkRuns(),
                    "a new registration window must allow one new shrink");
        } finally {
            JeiTypedItemStackOptHelper.endRegistration();
            JeiTypedItemStackOptHelper.clearCache();
        }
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

    @SuppressWarnings("unchecked")
    private static Holder<Item> newIdentityHolder() {
        return (Holder<Item>) (Holder<?>) Holder.direct(new Object());
    }
}
