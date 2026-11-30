package com.atmmemopt.opt.startup;

import org.junit.jupiter.api.Test;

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
                List.of("a", "b", "c"),
                true,
                1,
                3
        );

        assertSame(attempts[0], session.pollIfMatches(in0));
        assertSame(attempts[1], session.pollIfMatches(null));
        assertSame(attempts[2], session.pollIfMatches(in2));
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
                List.of("a", "b"),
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
                List.of(),
                false,
                0,
                0
        ));
    }
}
