package com.atmmemopt.opt.startup;

import com.atmmemopt.config.AtmMemOptConfig;
import net.minecraft.SharedConstants;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.RegistryAccess;
import net.minecraft.server.packs.PackResources;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.world.item.crafting.Recipe;
import net.neoforged.fml.ModList;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforgespi.language.IModInfo;
import net.neoforged.neoforge.common.conditions.WithConditions;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Stream;

/**
 * Module 35: in-JVM memoization of decoded vanilla recipes.
 *
 * The cache is never persisted. It holds only successfully decoded values (and a SKIP marker
 * for condition-not-met recipes); decode failures are never stored, so a broken recipe JSON
 * always produces the vanilla error on every apply. The whole cache is dropped whenever any
 * global input (tags, pack order, KubeJS scripts, mod versions, MC version) changes, or if
 * any of those inputs cannot be read safely (fail closed).
 */
public final class RecipeMemoizationHelper {
    private static final Logger LOGGER = LoggerFactory.getLogger("AtmMemOpt-M35");
    private static final String M35 = "M35";

    /** Cached decode result. An empty {@code decoded} is the SKIP (conditions not met) marker. */
    public static final class Cached {
        public final Optional<WithConditions<Recipe<?>>> decoded;

        private Cached(Optional<WithConditions<Recipe<?>>> decoded) {
            this.decoded = decoded;
        }
    }

    private static final LinkedHashMap<String, Cached> CACHE = new LinkedHashMap<>();
    private static final AtomicLong HITS = new AtomicLong();
    private static final AtomicLong MISSES = new AtomicLong();
    private static final AtomicLong STORES = new AtomicLong();
    private static final AtomicLong CLEARS = new AtomicLong();
    private static volatile String cachedGlobalKey;
    private static volatile String lastFingerprint = "0";
    private static volatile boolean enabled = true;
    private static volatile int maxEntries = RecipeMemoizationPolicy.DEFAULT_MAX_ENTRIES;

    private RecipeMemoizationHelper() {
    }

    /** Called from mod config load/reload and early boot. */
    public static void refreshConfig() {
        boolean flag;
        int cap;
        try {
            flag = AtmMemOptConfig.ENABLE_RECIPE_MEMOIZATION.get();
            cap = AtmMemOptConfig.RECIPE_MEMO_MAX_ENTRIES.get();
        } catch (IllegalStateException notLoaded) {
            flag = AtmMemOptConfig.getEarlyBoolean("enableRecipeMemoization", true);
            cap = RecipeMemoizationPolicy.DEFAULT_MAX_ENTRIES;
        }
        enabled = flag;
        maxEntries = RecipeMemoizationPolicy.clampMaxEntries(cap);
        if (!enabled) {
            clearCache();
        }
    }

    public static boolean isEnabled() {
        return enabled;
    }

    public static int getMaxEntries() {
        return maxEntries;
    }

    /**
     * Computes the global key from all inputs that can change a decoded recipe for identical
     * JSON. Returns null (and drops the cache) when any component cannot be read safely; the
     * caller must then decode everything fresh.
     */
    public static String globalKey(HolderLookup.Provider registries, ResourceManager resourceManager) {
        try {
            MessageDigest md = newDigest();
            digest(md, "mc=" + SharedConstants.getCurrentVersion().getName());

            List<String> mods = new ArrayList<>();
            for (IModInfo info : ModList.get().getMods()) {
                mods.add(info.getModId() + "@" + info.getVersion());
            }
            Collections.sort(mods);
            digest(md, "mods=" + mods.size());
            for (String mod : mods) {
                digest(md, mod);
            }

            Iterator<PackResources> packs = resourceManager.listPacks().iterator();
            int packIndex = 0;
            while (packs.hasNext()) {
                // Pack order is significant: later packs override earlier ones.
                digest(md, "pack[" + packIndex++ + "]=" + packs.next().packId());
            }
            digest(md, "packCount=" + packIndex);

            if (!(registries instanceof RegistryAccess access)) {
                LOGGER.warn("[AtmMemOpt] M35: registry provider is not a RegistryAccess; memoization disabled for this apply.");
                invalidate();
                return null;
            }
            List<String> tagParts = new ArrayList<>();
            access.registries().forEach(entry -> tagParts.add(tagPart(entry)));
            Collections.sort(tagParts);
            digest(md, "tags=" + tagParts.size());
            for (String part : tagParts) {
                digest(md, part);
            }

            String scripts = kubeScriptDigest();
            if (scripts == null) {
                invalidate();
                return null;
            }
            digest(md, "kubejs=" + scripts);

            String key = hex(md.digest());
            if (!RecipeMemoizationPolicy.sameGlobalKey(cachedGlobalKey, key)) {
                invalidate();
                cachedGlobalKey = key;
            }
            return key;
        } catch (Exception e) {
            LOGGER.warn("[AtmMemOpt] M35: failed to compute global cache key; memoization disabled for this apply.", e);
            invalidate();
            return null;
        }
    }

    private static <T> String tagPart(RegistryAccess.RegistryEntry<T> entry) {
        StringBuilder sb = new StringBuilder(entry.key().location().toString()).append('=');
        List<String> tags = new ArrayList<>();
        entry.value().getTags().forEach(pair -> {
            StringBuilder tag = new StringBuilder(pair.getFirst().location().toString()).append('[');
            pair.getSecond().stream().forEach(holder -> {
                if (holder instanceof Holder.Reference<?> reference) {
                    tag.append(reference.key().location()).append(',');
                } else {
                    // Fail closed: an inline holder has no stable id we can hash.
                    throw new IllegalStateException("inline holder in tag " + pair.getFirst().location());
                }
            });
            tags.add(tag.append(']').toString());
        });
        Collections.sort(tags);
        for (String tag : tags) {
            sb.append(tag).append(';');
        }
        return sb.toString();
    }

    /** @return digest of KubeJS server scripts, or null if they cannot be read safely. */
    private static String kubeScriptDigest() {
        if (!ModList.get().isLoaded("kubejs")) {
            return "absent";
        }
        Path dir = FMLPaths.GAMEDIR.get().resolve("kubejs").resolve("server_scripts");
        if (!Files.isDirectory(dir)) {
            return "empty";
        }
        try (Stream<Path> files = Files.walk(dir)) {
            List<Path> sorted = files.filter(Files::isRegularFile).sorted(Comparator.comparing(Path::toString)).toList();
            MessageDigest md = newDigest();
            digest(md, "files=" + sorted.size());
            for (Path file : sorted) {
                digest(md, dir.relativize(file).toString().replace('\\', '/'));
                byte[] bytes = Files.readAllBytes(file);
                md.update(intBytes(bytes.length));
                md.update(bytes);
            }
            return hex(md.digest());
        } catch (IOException | RuntimeException e) {
            LOGGER.warn("[AtmMemOpt] M35: cannot hash KubeJS server scripts; memoization disabled.", e);
            return null;
        }
    }

    public static Optional<Cached> lookup(String key) {
        synchronized (CACHE) {
            Cached value = CACHE.get(key);
            if (value == null) {
                MISSES.incrementAndGet();
                return Optional.empty();
            }
            HITS.incrementAndGet();
            return Optional.of(value);
        }
    }

    public static void store(String key, Optional<WithConditions<Recipe<?>>> decoded) {
        synchronized (CACHE) {
            if (!RecipeMemoizationPolicy.canMemoize(CACHE.size() + 1, maxEntries, true)) {
                return;
            }
            if (RecipeMemoizationPolicy.shouldClearForCapacity(CACHE.size(), 1, maxEntries)) {
                CACHE.clear();
                CLEARS.incrementAndGet();
            }
            CACHE.put(key, new Cached(decoded));
            STORES.incrementAndGet();
        }
    }

    /** Records the order-sensitive SHA-256 fingerprint of id + canonical JSON for every recipe. */
    public static void recordFingerprint(List<String> idPlusJson) {
        lastFingerprint = RecipeMemoizationPolicy.sha256Hex(idPlusJson);
    }

    public static String getFingerprint() {
        return lastFingerprint;
    }

    public static String status() {
        synchronized (CACHE) {
            return String.format(
                    "M35 memo=%s hits=%d misses=%d cache=%d/%d stores=%d clears=%d fp=%s",
                    enabled ? "ON" : "OFF", HITS.get(), MISSES.get(), CACHE.size(), maxEntries,
                    STORES.get(), CLEARS.get(), lastFingerprint
            );
        }
    }

    /** Manual purge: drops every cached holder and forces a fresh global key next apply. */
    public static int clearCache() {
        synchronized (CACHE) {
            int size = CACHE.size();
            CACHE.clear();
            cachedGlobalKey = null;
            CLEARS.incrementAndGet();
            return size;
        }
    }

    public static void resetDiag() {
        HITS.set(0);
        MISSES.set(0);
        STORES.set(0);
        CLEARS.set(0);
        lastFingerprint = "0";
    }

    private static void invalidate() {
        synchronized (CACHE) {
            if (!CACHE.isEmpty()) {
                CACHE.clear();
                CLEARS.incrementAndGet();
            }
        }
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
