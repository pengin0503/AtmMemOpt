package com.atmmemopt.config;

/**
 * Pure helpers for the early, pre-ModConfigSpec TOML reader.
 *
 * <p>The early reader deliberately keeps raw values so it can stay dependency-free; TOML
 * string values therefore arrive with their surrounding quotes. Kept in a separate class
 * (no NeoForge types) so the unquoting rules can be unit tested without booting the game.
 */
public final class EarlyConfigValueHelper {
    private EarlyConfigValueHelper() {
    }

    /**
     * Removes one matching pair of surrounding single/double quotes and trims the result.
     * Unquoted values (TOML booleans, integers, bare CSV) are returned trimmed and unchanged.
     */
    public static String unquote(String raw) {
        if (raw == null) {
            return null;
        }
        String value = raw.trim();
        if (value.length() >= 2) {
            char first = value.charAt(0);
            char last = value.charAt(value.length() - 1);
            if ((first == '"' && last == '"') || (first == '\'' && last == '\'')) {
                return value.substring(1, value.length() - 1).trim();
            }
        }
        return value;
    }
}
