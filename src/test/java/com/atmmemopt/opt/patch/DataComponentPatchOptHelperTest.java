package com.atmmemopt.opt.patch;

import net.minecraft.core.Holder;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Unit;
import net.minecraft.world.item.Rarity;
import net.minecraft.world.item.component.CustomModelData;
import net.minecraft.world.item.component.DyedItemColor;
import net.minecraft.world.item.component.Unbreakable;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Constructor;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class DataComponentPatchOptHelperTest {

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
}
