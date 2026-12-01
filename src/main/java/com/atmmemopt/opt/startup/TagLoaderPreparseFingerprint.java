package com.atmmemopt.opt.startup;

import com.atmmemopt.config.AtmMemOptConfig;
import com.mojang.datafixers.util.Pair;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.resources.ResourceKey;
import net.minecraft.tags.TagKey;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;

/**
 * Module 48 diagnostics: order-sensitive fingerprint of the final bound tags.
 *
 * <p>This is diagnostic-only and default OFF. It is deliberately fed from the existing
 * {@code TagsUpdatedEvent} listener (the final merged/bound tag view) rather than from an
 * injected {@code TagLoader} call site, so the same fingerprint is available with M48 OFF and
 * the ON/OFF parity check compares the game-visible result directly. It reads registries on
 * the event thread, starts no workers, and performs no writes when disabled.
 *
 * <p>Registries and tags are sorted by id; holder order inside a tag is the binding order.
 * Unregistered/direct holders are represented as {@code [unregistered]} (vanilla tags are
 * resource-keyed reference holders).
 */
public final class TagLoaderPreparseFingerprint {
    private static final Logger LOGGER = LoggerFactory.getLogger("AtmMemOptTagLoaderFingerprint");

    private static volatile boolean enabled;
    private static volatile String lastFingerprint = "0";
    private static volatile int lastRegistries;
    private static volatile int lastTags;
    private static volatile int lastEntries;
    private static volatile long updates;
    private static volatile long lastComputeMs;

    private TagLoaderPreparseFingerprint() {
    }

    /** Reads the diagnostics config once; called from mod construction and config load/reload. */
    public static void refreshConfig() {
        if (AtmMemOptConfig.isSpecLoaded()) {
            try {
                enabled = AtmMemOptConfig.ENABLE_TAG_LOADER_LOAD_PREPARSE_DIAGNOSTICS.get();
                return;
            } catch (IllegalStateException ignored) {
                // fall through to the early file read
            }
        }
        enabled = AtmMemOptConfig.getEarlyBoolean("enableTagLoaderLoadPreparseDiagnostics", false);
    }

    public static boolean isEnabled() {
        return enabled;
    }

    /** Called from the existing {@code TagsUpdatedEvent} listener after tags are bound. */
    public static void onTagsUpdated(RegistryAccess registryAccess) {
        if (!enabled || registryAccess == null) {
            return;
        }
        long start = System.nanoTime();
        try {
            Summary summary = compute(registryAccess);
            lastFingerprint = digest(summary.lines);
            lastRegistries = summary.registries;
            lastTags = summary.tags;
            lastEntries = summary.entries;
            updates++;
            lastComputeMs = (System.nanoTime() - start) / 1_000_000L;
        } catch (RuntimeException failure) {
            // Diagnostic-only: a fingerprint failure must never affect tag loading/binding.
            LOGGER.debug("[AtmMemOpt] M48 fingerprint skipped after tag update", failure);
        }
    }

    /** Pure diagnostic core; package-visible so tests can exercise it without the event bus. */
    static Summary compute(RegistryAccess registryAccess) {
        if (registryAccess == null) {
            return new Summary(List.of(), 0, 0, 0);
        }
        List<ResourceKey<? extends Registry<?>>> registryKeys = registryAccess.listRegistries()
                .sorted(Comparator.comparing(key -> key.location().toString()))
                .toList();
        List<String> lines = new ArrayList<>();
        int registries = 0;
        int tags = 0;
        int entries = 0;
        for (ResourceKey<? extends Registry<?>> registryKey : registryKeys) {
            Registry<?> registry;
            try {
                registry = registryAccess.registryOrThrow(registryKey);
            } catch (RuntimeException missing) {
                continue;
            }
            if (registry == null) {
                continue;
            }
            RegistrySummary registrySummary = collectRegistry(
                    registry, registryKey.location().toString());
            if (registrySummary.tags == 0) {
                continue;
            }
            lines.addAll(registrySummary.lines);
            tags += registrySummary.tags;
            entries += registrySummary.entries;
            registries++;
        }
        return new Summary(lines, registries, tags, entries);
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static RegistrySummary collectRegistry(Registry registry, String registryId) {
        List<Pair<TagKey<?>, HolderSet.Named<?>>> pairs = new ArrayList<>();
        registry.getTags().forEach(pair -> pairs.add((Pair) pair));
        pairs.sort(Comparator.comparing(pair -> pair.getFirst().location().toString()));
        List<String> lines = new ArrayList<>(pairs.size());
        int entries = 0;
        for (Pair<TagKey<?>, HolderSet.Named<?>> pair : pairs) {
            StringBuilder line = new StringBuilder(64);
            line.append(registryId).append('|').append(pair.getFirst().location()).append('=');
            boolean first = true;
            for (Object element : pair.getSecond()) {
                if (!first) {
                    line.append(',');
                }
                first = false;
                line.append(holderName((Holder<?>) element));
                entries++;
            }
            lines.add(line.toString());
        }
        return new RegistrySummary(lines, pairs.size(), entries);
    }

    static String holderName(Holder<?> holder) {
        if (holder == null) {
            return "[null]";
        }
        return holder.unwrapKey().map(key -> key.location().toString()).orElse("[unregistered]");
    }

    /** Order-sensitive SHA-256 over one line per merged tag. */
    public static String digest(List<String> lines) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            for (String line : lines) {
                md.update(line.getBytes(StandardCharsets.UTF_8));
                md.update((byte) '\n');
            }
            return HexFormat.of().formatHex(md.digest());
        } catch (NoSuchAlgorithmException impossible) {
            return "0";
        }
    }

    public static String status() {
        if (!enabled) {
            return "fp=off (enableTagLoaderLoadPreparseDiagnostics)";
        }
        return String.format(
                "updates=%d registries=%d tags=%d entries=%d fp=%s lastMs=%d (compare ON vs OFF: must match)",
                updates, lastRegistries, lastTags, lastEntries, lastFingerprint, lastComputeMs);
    }

    public static String getFingerprint() {
        return lastFingerprint;
    }

    public static int getLastRegistries() {
        return lastRegistries;
    }

    public static int getLastTags() {
        return lastTags;
    }

    public static int getLastEntries() {
        return lastEntries;
    }

    public static long getUpdates() {
        return updates;
    }

    public static long getLastComputeMs() {
        return lastComputeMs;
    }

    /** Status reset used by tests and by the diagnostics command. */
    public static void resetDiag() {
        lastFingerprint = "0";
        lastRegistries = 0;
        lastTags = 0;
        lastEntries = 0;
        updates = 0;
        lastComputeMs = 0;
    }

    static final class Summary {
        final List<String> lines;
        final int registries;
        final int tags;
        final int entries;

        Summary(List<String> lines, int registries, int tags, int entries) {
            this.lines = lines;
            this.registries = registries;
            this.tags = tags;
            this.entries = entries;
        }
    }

    private static final class RegistrySummary {
        final List<String> lines;
        final int tags;
        final int entries;

        RegistrySummary(List<String> lines, int tags, int entries) {
            this.lines = lines;
            this.tags = tags;
            this.entries = entries;
        }
    }
}
