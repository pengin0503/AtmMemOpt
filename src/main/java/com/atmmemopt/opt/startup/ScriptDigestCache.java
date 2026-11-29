package com.atmmemopt.opt.startup;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;
import java.util.concurrent.atomic.LongAdder;

/**
 * M-11: change-detection layer in front of M35's KubeJS server-script digest.
 *
 * A lightweight snapshot (relative path + size + lastModified, sorted) is taken on every
 * apply. The expensive SHA-256 walk/read is only repeated when that snapshot differs; the
 * digest itself is computed with the exact pre-Wave-7b algorithm so its value is unchanged.
 */
final class ScriptDigestCache {
    private static final String EMPTY_DIGEST = "empty";

    private final LongAdder computations = new LongAdder();
    private volatile String lastSnapshot;
    private volatile String lastDigest;

    synchronized String digest(Path dir) throws IOException {
        String snapshot = snapshot(dir);
        if (snapshot.equals(lastSnapshot) && lastDigest != null) {
            return lastDigest;
        }
        String digest = computeDigest(dir);
        lastSnapshot = snapshot;
        lastDigest = digest;
        computations.increment();
        return digest;
    }

    /** Lightweight tree fingerprint; no file contents are read. */
    static String snapshot(Path dir) throws IOException {
        if (!Files.isDirectory(dir)) {
            return EMPTY_DIGEST;
        }
        try (Stream<Path> files = Files.walk(dir)) {
            List<String> entries = new ArrayList<>();
            files.filter(Files::isRegularFile).forEach(path -> {
                try {
                    String relative = dir.relativize(path).toString().replace('\\', '/');
                    entries.add(relative.length() + ":" + relative + "|" + Files.size(path)
                            + "|" + Files.getLastModifiedTime(path).toMillis());
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            });
            entries.sort(Comparator.naturalOrder());
            StringBuilder sb = new StringBuilder("files=").append(entries.size());
            for (String entry : entries) {
                sb.append('\n').append(entry);
            }
            return sb.toString();
        } catch (UncheckedIOException e) {
            throw e.getCause();
        }
    }

    /** The original digest algorithm, kept byte-for-byte identical. */
    private static String computeDigest(Path dir) throws IOException {
        if (!Files.isDirectory(dir)) {
            return EMPTY_DIGEST;
        }
        try (Stream<Path> files = Files.walk(dir)) {
            List<Path> sorted = files.filter(Files::isRegularFile)
                    .sorted(Comparator.comparing(Path::toString)).toList();
            MessageDigest md = newDigest();
            digest(md, "files=" + sorted.size());
            for (Path file : sorted) {
                digest(md, dir.relativize(file).toString().replace('\\', '/'));
                byte[] bytes = Files.readAllBytes(file);
                md.update(intBytes(bytes.length));
                md.update(bytes);
            }
            return hex(md.digest());
        }
    }

    long getComputations() {
        return computations.sum();
    }

    private static MessageDigest newDigest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is required for M35", e);
        }
    }

    private static void digest(MessageDigest md, String value) {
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
        char[] digits = "0123456789abcdef".toCharArray();
        char[] out = new char[bytes.length * 2];
        for (int i = 0; i < bytes.length; i++) {
            int b = bytes[i] & 0xFF;
            out[i * 2] = digits[b >>> 4];
            out[i * 2 + 1] = digits[b & 0x0F];
        }
        return new String(out);
    }
}
