package com.atmmemopt.opt.startup;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Wave 17 / M35: the detailed status line must be emitted exactly once.
 *
 * <p>The duplication was structural: {@code AtmMemOptServerCommands.appendCommonModulesStatus()}
 * (shared by the client and server detail commands) already emitted the M35 line, and the
 * client detail command emitted a second one. A byte-code-level check would need an ASM
 * dependency, and executing the command needs a server environment, so this contract test
 * pins the single production emitter by inspecting the command sources, located from the
 * test class's own code-source location (with a {@code user.dir} fallback).
 */
class M35StatusSingleEmissionTest {

    /**
     * Locates the command sources. The test class's own code-source location (Gradle's
     * {@code build/classes/java/test}) is tried first, so the lookup does not depend on the
     * process working directory; the {@code user.dir} walk-up stays as a fallback for IDE
     * runs with a different classes layout. Unit tests in this project always run from the
     * source tree via Gradle, never from a packaged JAR.
     */
    private static Path sourceRoot() throws IOException {
        Path fromClasses = fromCodeSourceLocation();
        if (fromClasses != null) {
            return fromClasses;
        }
        Path dir = Path.of(System.getProperty("user.dir")).toAbsolutePath();
        for (int depth = 0; depth < 8 && dir != null; depth++, dir = dir.getParent()) {
            if (Files.isDirectory(dir.resolve("src/main/java/com/atmmemopt/command"))) {
                return dir.resolve("src/main/java/com/atmmemopt/command");
            }
        }
        throw new IOException("cannot locate src/main/java from " + System.getProperty("user.dir"));
    }

    private static Path fromCodeSourceLocation() {
        try {
            java.net.URL location = M35StatusSingleEmissionTest.class
                    .getProtectionDomain().getCodeSource().getLocation();
            if (location == null) {
                return null;
            }
            Path dir = Path.of(location.toURI()).toAbsolutePath();
            for (int depth = 0; depth < 8 && dir != null; depth++, dir = dir.getParent()) {
                if (Files.isDirectory(dir.resolve("src/main/java/com/atmmemopt/command"))) {
                    return dir.resolve("src/main/java/com/atmmemopt/command");
                }
            }
        } catch (Exception ignored) {
            // Fall through to the user.dir walk-up.
        }
        return null;
    }

    private static String read(String fileName) throws IOException {
        return Files.readString(sourceRoot().resolve(fileName));
    }

    private static int occurrences(String haystack, String needle) {
        int count = 0;
        int from = 0;
        while ((from = haystack.indexOf(needle, from)) >= 0) {
            count++;
            from += needle.length();
        }
        return count;
    }

    @Test
    void m35DetailLineHasASingleEmitter() throws IOException {
        String client = read("AtmMemOptCommands.java");
        String server = read("AtmMemOptServerCommands.java");

        assertEquals(0, occurrences(client, "RecipeMemoizationHelper.status()"),
                "the client detail command must not emit a second M35 line");
        assertEquals(1, occurrences(server, "RecipeMemoizationHelper.status()"),
                "appendCommonModulesStatus must be the single M35 detail emitter");
        assertEquals(0, occurrences(client, "recipeFp="),
                "the client status text must not contain a second recipeFp line");
        assertEquals(1, occurrences(server, "recipeFp="),
                "the shared module block is the only place that renders recipeFp");
    }

    @Test
    void statusTextItselfIsOneLineWithRetentionCounters() {
        String status = RecipeMemoizationHelper.status();
        assertFalse(status.contains("\n"), "status must not contain embedded newlines");
        assertTrue(status.startsWith("M35 "), "status must carry the M35 module label");
        assertTrue(status.contains("reclaimed="), status);
        assertTrue(status.contains("redecoded="), status);
        assertTrue(status.contains("clearsByReason="), status);
    }
}
