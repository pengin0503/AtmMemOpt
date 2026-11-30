package com.atmmemopt.opt.jei;

import com.atmmemopt.config.AtmMemOptConfig;
import mezz.jei.api.ingredients.subtypes.UidContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Wave 13 / M33: the distinct-UID sets are diagnostics-only and therefore opt-in.
 * OFF must do zero tracking work while returning exactly the same JEI values; ON must
 * reproduce the previous counting semantics bit-for-bit.
 */
class JeiDistinctTrackingDiagnosticsTest {

    @AfterEach
    void restoreDefaults() {
        JeiUidMemoizationHelper.endRegistration();
        JeiUidMemoizationHelper.resetDiag();
        JeiUidMemoizationHelper.applyDiagnosticsFlag(false);
    }

    @Test
    void diagnosticsFlagDefaultsOff() {
        assertFalse(AtmMemOptConfig.JEI_DISTINCT_TRACKING_DIAGNOSTICS.getDefault());
    }

    @Test
    @SuppressWarnings("unchecked")
    void flagOffRecordsNothingAndTouchesNoTrackingStructures() throws Exception {
        JeiUidMemoizationHelper.applyDiagnosticsFlag(false);
        JeiUidMemoizationHelper.resetDiag();
        JeiUidMemoizationHelper.beginRegistration();
        for (int i = 0; i < 50; i++) {
            JeiUidMemoizationHelper.recordDirect(UidContext.Ingredient, "uid-a");
            JeiUidMemoizationHelper.recordDirect(UidContext.Ingredient, "uid-b");
            JeiUidMemoizationHelper.recordDirect(UidContext.Recipe, "uid-a");
        }

        assertEquals(0, JeiUidMemoizationHelper.getDistinctIngredientUids());
        assertEquals(0, JeiUidMemoizationHelper.getDistinctRecipeUids());
        assertEquals(0, JeiUidMemoizationHelper.getUidComputations(), "no diagnostic counting when OFF");
        assertFalse(JeiUidMemoizationHelper.isTruncated());
        assertTrue(trackerSet("DISTINCT_INGREDIENT").isEmpty());
        assertTrue(trackerSet("DISTINCT_RECIPE").isEmpty());
        assertTrue(((Map<?, ?>) field("DISTINCT_OTHER")).isEmpty(), "no computeIfAbsent map writes when OFF");
        assertTrue(JeiUidMemoizationHelper.status().contains("distinctDiag=off"));

        JeiUidMemoizationHelper.endRegistration();
        assertEquals(0, JeiUidMemoizationHelper.getDistinctIngredientUids());
        assertEquals(0, JeiUidMemoizationHelper.getDistinctRecipeUids());
    }

    @Test
    @SuppressWarnings("unchecked")
    void flagOnRecordsDistinctUidsAsBefore() throws Exception {
        JeiUidMemoizationHelper.applyDiagnosticsFlag(true);
        JeiUidMemoizationHelper.resetDiag();
        JeiUidMemoizationHelper.beginRegistration();
        for (int i = 0; i < 50; i++) {
            JeiUidMemoizationHelper.recordDirect(UidContext.Ingredient, "uid-a");
            JeiUidMemoizationHelper.recordDirect(UidContext.Ingredient, "uid-b");
            JeiUidMemoizationHelper.recordDirect(UidContext.Recipe, "uid-a");
        }

        assertEquals(2, JeiUidMemoizationHelper.getDistinctIngredientUids());
        assertEquals(1, JeiUidMemoizationHelper.getDistinctRecipeUids());
        assertEquals(150, JeiUidMemoizationHelper.getUidComputations());
        assertEquals(2, trackerSet("DISTINCT_INGREDIENT").size());
        assertEquals(1, trackerSet("DISTINCT_RECIPE").size());
        assertTrue(JeiUidMemoizationHelper.status().contains("distinctDiag=on"));

        JeiUidMemoizationHelper.endRegistration();
        // Snapshots survive the registration window's cache clear, as before.
        assertEquals(2, JeiUidMemoizationHelper.getDistinctIngredientUids());
        assertEquals(1, JeiUidMemoizationHelper.getDistinctRecipeUids());
    }

    @Test
    void gatingDoesNotChangeComputedUidOrBypassSemantics() {
        Object uid = new String("diagnostic-gating-uid");
        for (boolean diagnostics : new boolean[]{false, true}) {
            JeiUidMemoizationHelper.applyDiagnosticsFlag(diagnostics);
            JeiUidMemoizationHelper.resetDiag();
            JeiUidMemoizationHelper.beginRegistration();
            try {
                // Null stacks always bypass memoization; the supplied (original JEI) value must
                // be returned identically, regardless of the diagnostic setting.
                assertSame(uid, JeiUidMemoizationHelper.memoize(
                        null, UidContext.Ingredient, JeiUidMemoizationHelper.PATH_STACK, () -> uid));
                assertSame(uid, JeiUidMemoizationHelper.memoize(
                        null, UidContext.Ingredient, JeiUidMemoizationHelper.PATH_TYPED, () -> uid));
                assertEquals(0, JeiUidMemoizationHelper.getCacheSize());
            } finally {
                JeiUidMemoizationHelper.endRegistration();
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static Set<Object> trackerSet(String trackerField) throws Exception {
        Field field = JeiUidMemoizationHelper.class.getDeclaredField(trackerField);
        field.setAccessible(true);
        Object tracker = field.get(null);
        Field set = tracker.getClass().getDeclaredField("set");
        set.setAccessible(true);
        return (Set<Object>) set.get(tracker);
    }

    private static Object field(String name) throws Exception {
        Field field = JeiUidMemoizationHelper.class.getDeclaredField(name);
        field.setAccessible(true);
        return field.get(null);
    }
}
