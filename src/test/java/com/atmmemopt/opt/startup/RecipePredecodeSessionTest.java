package com.atmmemopt.opt.startup;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RecipePredecodeSessionTest {

    @SuppressWarnings("unchecked")
    private static RecipeParallelDecodeHelper.Attempt<String>[] attemptsOf(String... values) {
        RecipeParallelDecodeHelper.Attempt<String>[] arr = new RecipeParallelDecodeHelper.Attempt[values.length];
        for (int i = 0; i < values.length; i++) {
            arr[i] = RecipeParallelDecodeHelper.Attempt.cached(values[i]);
        }
        return arr;
    }

    @Test
    void servesAllPredecodedEntriesInExactOrder() {
        Object in0 = new Object();
        Object in1 = null;
        Object in2 = new Object();
        RecipeParallelDecodeHelper.Attempt<String>[] attempts = attemptsOf("r0", "r1", "r2");

        RecipePredecodeSession<String> session = new RecipePredecodeSession<>(
                new Object[]{in0, in1, in2},
                attempts,
                "deadbeef",
                true,
                1,
                3
        );

        assertSame(attempts[0], session.pollIfMatches(in0));
        assertSame(attempts[1], session.pollIfMatches(null));
        assertSame(attempts[2], session.pollIfMatches(in2));
        assertEquals("deadbeef", session.fingerprintHex());
        assertEquals(3, session.matchedCount());
        assertEquals(0, session.liveFallbacks());
        assertFalse(session.isInvalidated());

        // Past-the-end calls fail closed.
        assertNull(session.pollIfMatches(new Object()));
        assertTrue(session.isInvalidated());
        assertEquals(1, session.liveFallbacks());
    }

    @Test
    void mismatchPermanentlyInvalidatesAndFallsBackClosed() {
        Object in0 = new Object();
        Object in1 = new Object();
        Object unexpected = new Object();
        RecipeParallelDecodeHelper.Attempt<String>[] attempts = attemptsOf("r0", "r1");

        RecipePredecodeSession<String> session = new RecipePredecodeSession<>(
                new Object[]{in0, in1},
                attempts,
                "01234567",
                false,
                0,
                2
        );

        assertSame(attempts[0], session.pollIfMatches(in0));
        // Wrong object reference at cursor 1: must not serve attempts[1] and must stay invalidated.
        assertNull(session.pollIfMatches(unexpected));
        assertTrue(session.isInvalidated());
        assertEquals(1, session.liveFallbacks());
        // Even passing in1 afterwards must keep falling back live so cursor can never desync.
        assertNull(session.pollIfMatches(in1));
        assertEquals(2, session.liveFallbacks());
        assertEquals(1, session.matchedCount());
    }

    @Test
    void mismatchedArrayLengthsRejected() {
        assertThrows(IllegalArgumentException.class, () -> new RecipePredecodeSession<>(
                new Object[]{new Object()},
                attemptsOf("a", "b"),
                "0",
                false,
                0,
                0
        ));
    }

    @Test
    void reusableSingleHashMatchesListSha256BitForBit() {
        MessageDigest md = RecipeMemoizationPolicy.newSha256Digest();
        byte[] intBuf = new byte[4];
        String[] samples = {
                "",
                "{\"type\":\"minecraft:crafting_shaped\"}",
                "日本語レシピ名_★_émoji",
                null
        };
        for (String sample : samples) {
            String expected = RecipeMemoizationPolicy.sha256Hex(Collections.singletonList(sample));
            byte[] utf8 = sample == null ? null : sample.getBytes(StandardCharsets.UTF_8);
            String actual = RecipeMemoizationPolicy.sha256SingleUtf8Hex(md, intBuf, utf8);
            assertEquals(expected, actual, "Mismatch for sample: " + sample);
        }
    }

    @Test
    void incrementalFingerprintMatchesListSha256BitForBit() {
        // 0 entries
        assertEquals(
                RecipeMemoizationPolicy.sha256Hex(Collections.emptyList()),
                new RecipeMemoizationPolicy.IncrementalFingerprint(0).finishHex()
        );

        // 500 mixed entries (ASCII, Unicode, empty, null)
        List<String> lines = new ArrayList<>(500);
        RecipeMemoizationPolicy.IncrementalFingerprint inc =
                new RecipeMemoizationPolicy.IncrementalFingerprint(500);
        for (int i = 0; i < 500; i++) {
            String id = "allthetweaks:recipe_" + i;
            String json = (i % 10 == 0) ? null
                    : (i % 7 == 0) ? "{\"name\":\"星_" + i + "\"}"
                    : "{\"type\":\"minecraft:crafting_shaped\",\"i\":" + i + "}";
            String jsonText = json == null ? "<null>" : json;
            lines.add(id + "\u0000" + jsonText);
            inc.updateEntry(id, json == null ? null : json.getBytes(StandardCharsets.UTF_8));
        }
        assertEquals(RecipeMemoizationPolicy.sha256Hex(lines), inc.finishHex());
    }
}
