package com.atmmemopt.opt.startup;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

/** M-11: snapshot changes must trigger a recompute; unchanged trees must reuse the digest. */
class ScriptDigestCacheTest {

    @TempDir
    Path dir;

    /** Independent copy of the pre-Wave-7b kubeScriptDigest algorithm. */
    private static String legacyDigest(Path dir) throws Exception {
        if (!Files.isDirectory(dir)) {
            return "empty";
        }
        try (Stream<Path> files = Files.walk(dir)) {
            List<Path> sorted = files.filter(Files::isRegularFile)
                    .sorted(Comparator.comparing(Path::toString)).toList();
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            update(md, "files=" + sorted.size());
            for (Path file : sorted) {
                update(md, dir.relativize(file).toString().replace('\\', '/'));
                byte[] bytes = Files.readAllBytes(file);
                md.update(intBytes(bytes.length));
                md.update(bytes);
            }
            return hex(md.digest());
        }
    }

    private static void update(MessageDigest md, String value) {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        md.update(intBytes(bytes.length));
        md.update(bytes);
    }

    private static byte[] intBytes(int value) {
        return new byte[]{
                (byte) (value >>> 24), (byte) (value >>> 16), (byte) (value >>> 8), (byte) value
        };
    }

    private static String hex(byte[] bytes) {
        StringBuilder sb = new StringBuilder();
        for (byte b : bytes) {
            sb.append(String.format("%02x", b & 0xFF));
        }
        return sb.toString();
    }

    @Test
    void unchangedTreeReusesDigestAndEverySnapshotChangeRecomputes() throws Exception {
        Files.writeString(dir.resolve("a.js"), "one");
        ScriptDigestCache cache = new ScriptDigestCache();

        String first = cache.digest(dir);
        assertEquals(legacyDigest(dir), first, "digest value must match the original algorithm");
        assertEquals(1, cache.getComputations());
        String snapshot = ScriptDigestCache.snapshot(dir);
        assertEquals(first, cache.digest(dir));
        assertEquals(1, cache.getComputations(), "identical snapshot must reuse the digest string");
        assertEquals(snapshot, ScriptDigestCache.snapshot(dir));

        Files.writeString(dir.resolve("b.js"), "two"); // add
        assertNotEquals(snapshot, ScriptDigestCache.snapshot(dir));
        assertEquals(legacyDigest(dir), cache.digest(dir));
        assertEquals(2, cache.getComputations());

        Files.writeString(dir.resolve("a.js"), "one-with-more-bytes"); // resize
        assertEquals(legacyDigest(dir), cache.digest(dir));
        assertEquals(3, cache.getComputations());

        Path b = dir.resolve("b.js");
        Files.setLastModifiedTime(b, FileTime.fromMillis(Files.getLastModifiedTime(b).toMillis() + 5000));
        assertEquals(legacyDigest(dir), cache.digest(dir));
        assertEquals(4, cache.getComputations(), "mtime change must be detected");

        Files.delete(b); // remove
        assertEquals(legacyDigest(dir), cache.digest(dir));
        assertEquals(5, cache.getComputations());
    }

    @Test
    void absentDirectoryUsesStableEmptyDigest() throws Exception {
        Path missing = dir.resolve("missing");
        ScriptDigestCache cache = new ScriptDigestCache();
        assertEquals("empty", cache.digest(missing));
        assertEquals("empty", cache.digest(missing));
        assertEquals(1, cache.getComputations());
        assertEquals("empty", ScriptDigestCache.snapshot(missing));
    }
}
