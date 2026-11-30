package com.atmmemopt.opt.startup;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Wave 13 / M35: retention and clear attribution.
 *
 * Every recipe key is derived from SHA-256 fingerprints of the global inputs and of the
 * individual recipe JSON, so a mismatched fingerprint can never resolve to a memoized value.
 * A changed global key therefore makes old entries unreachable rather than unsafe; they are
 * retained. Clears that are still required are attributed to distinct reason counters.
 */
class RecipeMemoizationClearTest {

    private static final String JSON = "{\"type\":\"minecraft:shaped\"}";
    private static final String CHANGED_JSON = "{\"type\":\"minecraft:shaped\",\"changed\":true}";

    @BeforeAll
    static void allowMinecraftClassesWithoutFullBootstrap() throws Exception {
        Field flag = net.minecraft.server.Bootstrap.class.getDeclaredField("isBootstrapped");
        flag.setAccessible(true);
        flag.set(null, true);
    }

    @BeforeEach
    @AfterEach
    void cleanState() {
        RecipeMemoizationHelper.clearCache();
        RecipeMemoizationHelper.resetDiag();
        RecipeMemoizationHelper.applyEnabled(true);
    }

    @Test
    void fingerprintMismatchNeverReturnsMemoizedResult() {
        String jsonHash = RecipeMemoizationPolicy.sha256Hex(List.of(JSON));
        String key = RecipeMemoizationPolicy.recipeKey("global-A", 0, "ns:r", jsonHash);
        RecipeMemoizationHelper.store(key, Optional.empty());
        assertTrue(RecipeMemoizationHelper.lookup(key).isPresent(), "matching fingerprint must hit");

        // The streaming collection fingerprint is equivalent to hashing id<NUL>json lines and
        // changes whenever any recipe input changes; it is diagnostic-only, while per-recipe
        // JSON hashes and the global key are embedded in the lookup key itself.
        RecipeMemoizationPolicy.IncrementalFingerprint fp =
                new RecipeMemoizationPolicy.IncrementalFingerprint(1);
        fp.updateEntry("ns:r", JSON.getBytes(StandardCharsets.UTF_8));
        assertEquals(
                RecipeMemoizationPolicy.sha256Hex(List.of("ns:r\0" + JSON)),
                fp.finishHex());
        RecipeMemoizationPolicy.IncrementalFingerprint changedFp =
                new RecipeMemoizationPolicy.IncrementalFingerprint(1);
        changedFp.updateEntry("ns:r", CHANGED_JSON.getBytes(StandardCharsets.UTF_8));
        assertNotEquals(fp.finishHex(), changedFp.finishHex());

        String changedHash = RecipeMemoizationPolicy.sha256Hex(List.of(CHANGED_JSON));
        assertTrue(RecipeMemoizationHelper.lookup(
                RecipeMemoizationPolicy.recipeKey("global-A", 0, "ns:r", changedHash)).isEmpty(),
                "changed recipe JSON fingerprint must miss");
        assertTrue(RecipeMemoizationHelper.lookup(
                RecipeMemoizationPolicy.recipeKey("global-B", 0, "ns:r", jsonHash)).isEmpty(),
                "changed global key must miss");
        assertTrue(RecipeMemoizationHelper.lookup(
                RecipeMemoizationPolicy.recipeKey("global-A", 1, "ns:r", jsonHash)).isEmpty(),
                "moved index must miss");
        assertTrue(RecipeMemoizationHelper.lookup(
                RecipeMemoizationPolicy.recipeKey("global-A", 0, "ns:r2", jsonHash)).isEmpty(),
                "changed id must miss");
    }

    @Test
    void everyRemainingClearReasonIsCountedSeparately() {
        for (RecipeMemoizationHelper.ClearReason reason : RecipeMemoizationHelper.ClearReason.values()) {
            String key = "m35:reason:" + reason.label();
            RecipeMemoizationHelper.store(key, Optional.empty());
            assertEquals(1, RecipeMemoizationHelper.clear(reason));
            assertTrue(RecipeMemoizationHelper.lookup(key).isEmpty());
        }

        Map<String, Long> counts = RecipeMemoizationHelper.getClearsByReason();
        assertEquals(RecipeMemoizationHelper.ClearReason.values().length, counts.size());
        String status = RecipeMemoizationHelper.status();
        assertTrue(status.contains("clearsByReason="), status);
        for (RecipeMemoizationHelper.ClearReason reason : RecipeMemoizationHelper.ClearReason.values()) {
            assertEquals(1L, counts.get(reason.label()), reason.label());
            assertTrue(status.contains(reason.label() + "=1"), status);
        }
    }

    @Test
    void lifecycleAndManualClearApisUseTheirOwnReasons() {
        RecipeMemoizationHelper.store("m35:manual", Optional.empty());
        assertEquals(1, RecipeMemoizationHelper.clearCache());
        assertEquals(1L, RecipeMemoizationHelper.getClearsByReason().get("manualPurge"));

        RecipeMemoizationHelper.store("m35:world", Optional.empty());
        assertEquals(1, RecipeMemoizationHelper.clearCache(RecipeMemoizationHelper.ClearReason.WORLD_SCOPE));
        assertEquals(1L, RecipeMemoizationHelper.getClearsByReason().get("worldScope"));

        RecipeMemoizationHelper.store("m35:pressure", Optional.empty());
        assertEquals(1, RecipeMemoizationHelper.clearCache(RecipeMemoizationHelper.ClearReason.MEMORY_PRESSURE));
        assertEquals(1L, RecipeMemoizationHelper.getClearsByReason().get("memoryPressure"));
    }

    @Test
    void configDisabledClearIsLabelled() {
        RecipeMemoizationHelper.store("m35:disabled", Optional.empty());
        RecipeMemoizationHelper.applyEnabled(false);
        try {
            assertFalse(RecipeMemoizationHelper.isEnabled());
            assertTrue(RecipeMemoizationHelper.lookup("m35:disabled").isEmpty());
            assertEquals(1L, RecipeMemoizationHelper.getClearsByReason().get("configDisabled"));
        } finally {
            RecipeMemoizationHelper.applyEnabled(true);
        }
    }

    @Test
    void unknownGlobalInputInvalidationIsLabelledAndOnlyCountsActualClears() {
        RecipeMemoizationHelper.invalidate(RecipeMemoizationHelper.ClearReason.GLOBAL_KEY_UNAVAILABLE);
        assertEquals(0L, RecipeMemoizationHelper.getClearsByReason().get("globalKeyUnavailable"),
                "no counter for an empty-cache invalidation");

        RecipeMemoizationHelper.store("m35:unknown", Optional.empty());
        RecipeMemoizationHelper.invalidate(RecipeMemoizationHelper.ClearReason.GLOBAL_KEY_UNAVAILABLE);
        assertEquals(1L, RecipeMemoizationHelper.getClearsByReason().get("globalKeyUnavailable"));
        assertTrue(RecipeMemoizationHelper.lookup("m35:unknown").isEmpty());
    }

    @Test
    void globalKeyChangeRetainsFingerprintBoundEntries() {
        String jsonHash = RecipeMemoizationPolicy.sha256Hex(List.of(JSON));
        String oldKey = RecipeMemoizationPolicy.recipeKey("global-A", 0, "ns:r", jsonHash);
        RecipeMemoizationHelper.store(oldKey, Optional.empty());
        RecipeMemoizationHelper.noteGlobalKey("global-A");
        RecipeMemoizationHelper.noteGlobalKey("global-B");

        assertTrue(RecipeMemoizationHelper.lookup(oldKey).isPresent(),
                "old entries stay valid for their own fingerprint-bound key");
        assertTrue(RecipeMemoizationHelper.lookup(
                RecipeMemoizationPolicy.recipeKey("global-B", 0, "ns:r", jsonHash)).isEmpty(),
                "old entries are unreachable under the new key");
        assertTrue(RecipeMemoizationHelper.status().contains("clears=0 "),
                "a changed global key must not clear the memo");
    }
}
