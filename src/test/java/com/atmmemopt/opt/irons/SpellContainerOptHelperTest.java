package com.atmmemopt.opt.irons;

import io.redspace.ironsspellbooks.api.spells.SpellSlot;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

/** M-02 (M3 part): the interned empty slot array must never escape to callers. */
class SpellContainerOptHelperTest {

    @AfterEach
    void clearCaches() {
        SpellContainerOptHelper.clearWeakCache();
    }

    @Test
    void mutatingReturnedEmptySlotArrayDoesNotAffectNextCaller() {
        SpellSlot[] first = SpellContainerOptHelper.getEmptySlotArray(4);
        assertEquals(4, first.length);
        assertNull(first[0]);

        SpellSlot injected = new SpellSlot(null, 7);
        first[0] = injected;

        SpellSlot[] second = SpellContainerOptHelper.getEmptySlotArray(4);
        assertNotSame(first, second, "caller must never receive the interned array itself");
        assertEquals(4, second.length);
        assertNull(second[0], "a write through one caller's array must not poison the cache");

        // Subsequent callers keep getting pristine arrays, and the sentinel stays private.
        SpellSlot[] third = SpellContainerOptHelper.getEmptySlotArray(4);
        assertNotSame(first, third);
        assertNull(third[0]);
        assertSame(injected, first[0]);
    }

    @Test
    void emptyAndOversizedArraysAreCallerOwnedToo() {
        SpellSlot[] zero = SpellContainerOptHelper.getEmptySlotArray(0);
        assertEquals(0, zero.length);
        SpellSlot[] oversized = SpellContainerOptHelper.getEmptySlotArray(10_000);
        assertEquals(10_000, oversized.length);
        oversized[0] = new SpellSlot(null, 1);
        assertNull(SpellContainerOptHelper.getEmptySlotArray(10_000)[0]);
    }
}
