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
 * dependency, so this contract test pins the single production emitter by inspecting the
 * command sources from the project root, which Gradle always runs tests from.
 */
class M35StatusSingleEmissionTest {

    private static Path sourceRoot() throws IOException {
        Path dir = Path.of(System.getProperty("user.dir")).toAbsolutePath();
        for (int depth = 0; depth < 8 && dir != null; depth++, dir = dir.getParent()) {
            if (Files.isDirectory(dir.resolve("src/main/java/com/atmmemopt/command"))) {
                return dir.resolve("src/main/java/com/atmmemopt/command");
            }
        }
        throw new IOException("cannot locate src/main/java from " + System.getProperty("user.dir"));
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
