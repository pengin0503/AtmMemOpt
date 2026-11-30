package com.atmmemopt.opt.startup;

import java.util.List;

/**
 * Per-apply pre-decoded recipe stream consumed by {@code RecipeManagerMixin}'s non-cancelling
 * {@code @WrapOperation} around {@code Recipe.CONDITIONAL_CODEC.parse(...)}.
 *
 * <p>Keeping this state pure Java (no Minecraft types) lets unit tests exercise cursor alignment,
 * fail-closed divergence fallback, and statistics directly.
 */
public final class RecipePredecodeSession<T> {
    private final Object[] expectedInputs;
    private final RecipeParallelDecodeHelper.Attempt<T>[] attempts;
    private final List<String> fingerprintLines;
    private final boolean parallelUsed;
    private final int fallbackRetries;
    private final int predecodedLoaded;
    private int cursor;
    private boolean invalidated;
    private int matchedCount;
    private int liveFallbacks;

    public RecipePredecodeSession(
            Object[] expectedInputs,
            RecipeParallelDecodeHelper.Attempt<T>[] attempts,
            List<String> fingerprintLines,
            boolean parallelUsed,
            int fallbackRetries,
            int predecodedLoaded
    ) {
        if (expectedInputs.length != attempts.length) {
            throw new IllegalArgumentException(
                    "expectedInputs length (" + expectedInputs.length
                            + ") != attempts length (" + attempts.length + ")");
        }
        this.expectedInputs = expectedInputs;
        this.attempts = attempts;
        this.fingerprintLines = fingerprintLines;
        this.parallelUsed = parallelUsed;
        this.fallbackRetries = fallbackRetries;
        this.predecodedLoaded = predecodedLoaded;
    }

    /**
     * Returns the pre-decoded attempt for the next entry if and only if the caller passed the
     * exact same input reference captured at HEAD. Any mismatch permanently invalidates the
     * session for the remainder of the apply (fail closed: remaining entries decode live).
     */
    public RecipeParallelDecodeHelper.Attempt<T> pollIfMatches(Object input) {
        if (invalidated || cursor >= expectedInputs.length || expectedInputs[cursor] != input) {
            invalidated = true;
            liveFallbacks++;
            return null;
        }
        matchedCount++;
        return attempts[cursor++];
    }

    public int inputCount() {
        return expectedInputs.length;
    }

    public List<String> fingerprintLines() {
        return fingerprintLines;
    }

    public boolean parallelUsed() {
        return parallelUsed;
    }

    public int fallbackRetries() {
        return fallbackRetries;
    }

    public int predecodedLoaded() {
        return predecodedLoaded;
    }

    public int matchedCount() {
        return matchedCount;
    }

    public int liveFallbacks() {
        return liveFallbacks;
    }

    public boolean isInvalidated() {
        return invalidated;
    }
}
