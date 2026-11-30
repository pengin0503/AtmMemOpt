package com.atmmemopt.opt.startup;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.List;

/**
 * Module 35: pure, side-effect-free policy helpers for in-JVM recipe memoization.
 *
 * No Minecraft / DFU types live here: cache-key composition rules, the SHA-256 recipe
 * fingerprint and capacity decisions can all be unit-tested without a game environment.
 */
public final class RecipeMemoizationPolicy {
    /** Enough headroom for the ~99.5k recipes of a large pack, with a hard bound. */
    public static final int DEFAULT_MAX_ENTRIES = 131072;
    public static final int MAX_CONFIG_ENTRIES = 1048576;

    private RecipeMemoizationPolicy() {
    }

    /** Config values are clamped, never trusted as-is. Zero disables storing entries. */
    public static int clampMaxEntries(int configured) {
        return Math.max(0, Math.min(configured, MAX_CONFIG_ENTRIES));
    }

    /**
     * True only when every prerequisite for a safe memoized apply holds. Callers must pass
     * {@code false} (and decode everything fresh) when any global key component is unknown.
     */
    public static boolean canMemoize(int recipeCount, int maxEntries, boolean globalKeyAvailable) {
        return globalKeyAvailable && recipeCount > 0 && maxEntries > 0 && recipeCount <= maxEntries;
    }

    /** Whole-cache reset when the bound would otherwise be exceeded (never unbounded growth). */
    public static boolean shouldClearForCapacity(int currentSize, int adding, int maxEntries) {
        return maxEntries <= 0 || currentSize + adding > maxEntries;
    }

    /**
     * NeoForge conditional recipes can depend on inputs not expressible in the global key
     * (feature flags, dynamic condition contexts). Such recipes are always decoded fresh.
     * The deliberately broad substring check also covers {@code neoforge:conditions} nested
     * inside a conditional recipe, and a false positive only costs a cache miss.
     */
    public static boolean hasConditionalContent(String jsonText) {
        return jsonText != null && jsonText.contains("conditions");
    }

    /** True only for a non-null global key that is unchanged since the cached run. */
    public static boolean sameGlobalKey(String cached, String current) {
        return cached != null && current != null && cached.equals(current);
    }

    /**
     * Complete per-recipe key. The index is part of the key so that a recipe moving position
     * in the map is never served from its old slot; the caller still assembles results in the
     * original order, so byType/byName ordering is untouched on a hit.
     */
    public static String recipeKey(String globalKey, int index, String recipeId, String jsonHash) {
        return globalKey + "|" + index + "|" + recipeId + "|" + jsonHash;
    }

    private static final char[] HEX_DIGITS = "0123456789abcdef".toCharArray();
    private static final byte[] NULL_UTF8 = "<null>".getBytes(StandardCharsets.UTF_8);

    /**
     * SHA-256 over an ordered list of lines. Each line is length-prefixed so that different
     * partitions of the same characters cannot collide. Used both for the recipe-collection
     * fingerprint (id + canonical JSON) and for individual recipe JSON hashes.
     */
    public static String sha256Hex(List<String> lines) {
        MessageDigest md = newDigest();
        byte[] intBuf = new byte[4];
        if (lines != null) {
            updateInt(md, intBuf, lines.size());
            for (String line : lines) {
                byte[] bytes = line == null ? NULL_UTF8 : line.getBytes(StandardCharsets.UTF_8);
                updateInt(md, intBuf, bytes.length);
                md.update(bytes);
            }
        }
        return hex(md.digest());
    }

    /**
     * Allocation-light equivalent of {@code sha256Hex(Collections.singletonList(text))} using a
     * caller-owned {@link MessageDigest} and 4-byte scratch buffer (eliminates 99k+ JCA provider
     * lookups and redundant UTF-8 encodings per apply).
     */
    public static String sha256SingleUtf8Hex(MessageDigest md, byte[] intBuf, byte[] utf8Bytes) {
        md.reset();
        updateInt(md, intBuf, 1);
        byte[] payload = utf8Bytes == null ? NULL_UTF8 : utf8Bytes;
        updateInt(md, intBuf, payload.length);
        md.update(payload);
        return hex(md.digest());
    }

    /** Creates a SHA-256 {@link MessageDigest} for reuse across a single apply. */
    public static MessageDigest newSha256Digest() {
        return newDigest();
    }

    /**
     * Streaming equivalent of {@code sha256Hex(fingerprintLines)} where each line is
     * {@code id + "\u0000" + jsonText}. Produces the exact bit-for-bit identical digest without
     * concatenating strings or retaining ~100 MB of JSON lines in heap during {@code apply()}.
     */
    public static final class IncrementalFingerprint {
        private final MessageDigest md = newDigest();
        private final byte[] intBuf = new byte[4];

        public IncrementalFingerprint(int lineCount) {
            updateInt(md, intBuf, lineCount);
        }

        public void updateEntry(String id, byte[] jsonUtf8) {
            byte[] idBytes = id.getBytes(StandardCharsets.UTF_8);
            byte[] jsonBytes = jsonUtf8 == null ? NULL_UTF8 : jsonUtf8;
            updateInt(md, intBuf, idBytes.length + 1 + jsonBytes.length);
            md.update(idBytes);
            md.update((byte) 0);
            md.update(jsonBytes);
        }

        public String finishHex() {
            return hex(md.digest());
        }
    }

    private static MessageDigest newDigest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is required for M35 fingerprints", e);
        }
    }

    private static void updateInt(MessageDigest md, byte[] buf, int value) {
        buf[0] = (byte) (value >>> 24);
        buf[1] = (byte) (value >>> 16);
        buf[2] = (byte) (value >>> 8);
        buf[3] = (byte) value;
        md.update(buf, 0, 4);
    }

    private static String hex(byte[] bytes) {
        char[] out = new char[bytes.length * 2];
        for (int i = 0; i < bytes.length; i++) {
            int b = bytes[i] & 0xFF;
            out[i * 2] = HEX_DIGITS[b >>> 4];
            out[i * 2 + 1] = HEX_DIGITS[b & 0x0F];
        }
        return new String(out);
    }
}
