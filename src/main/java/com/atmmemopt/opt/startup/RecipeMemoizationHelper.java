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
import java.lang.ref.Reference;
import java.lang.ref.ReferenceQueue;
import java.lang.ref.SoftReference;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Module 35: in-JVM memoization of decoded vanilla recipes.
 *
 * The cache is never persisted. It holds only successfully decoded values (and a SKIP marker
 * for condition-not-met recipes); decode failures are never stored, so a broken recipe JSON
 * always produces the vanilla error on every apply. The whole cache is dropped whenever any
 * global input cannot be read safely (fail closed). Every recipe key embeds a SHA-256 of its
 * global inputs and of its own JSON, so a changed global key simply makes old entries
 * unreachable instead of unsafe; those entries are retained for a possible exact-key return
 * (Wave 13). Every remaining clear is labelled and counted in {@code clearsByReason}.
 *
 * <p><b>Wave 17 retention:</b> values are held through {@link SoftReference}s, so the JVM may
 * reclaim the decoded {@code Recipe<?>} graphs under memory pressure while the tiny
 * key/wrapper map slots stay behind. A reclaimed value is observed as an ordinary cache miss:
 * the dead slot is dropped and the M32 path re-decodes the recipe from the identical immutable
 * inputs (the key embeds the global key, the per-recipe JSON hash and the index). A reclaimed
 * entry can therefore never be served as a skip or a failure, and it is never counted as a
 * {@code clearsByReason} clear. Reclaims and the lookups they force to re-decode are counted
 * separately for status visibility. SoftReference is chosen over a time/idle eviction because
 * it is exactly as safe (eviction is indistinguishable from "never stored"), needs no
 * clock/thread/config, and only releases when the JVM actually wants the memory.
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

    /**
     * Reason labels for every remaining whole-cache clear. Kept separate so a single clear
     * in a real session can be attributed without guessing which lifecycle path caused it.
     */
    public enum ClearReason {
        CONFIG_DISABLED("configDisabled"),
        GLOBAL_KEY_UNAVAILABLE("globalKeyUnavailable"),
        SCRIPT_DIGEST_UNAVAILABLE("scriptDigestUnavailable"),
        GLOBAL_KEY_FAILED("globalKeyFailed"),
        CAPACITY_OVERFLOW("capacityOverflow"),
        WORLD_SCOPE("worldScope"),
        MEMORY_PRESSURE("memoryPressure"),
        MANUAL_PURGE("manualPurge");

        private final String label;

        ClearReason(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }
    }

    /** Values are soft so memory pressure can reclaim decoded recipes without losing correctness. */
    private static final LinkedHashMap<String, SoftReference<Cached>> CACHE = new LinkedHashMap<>();
    /**
     * Queue the GC notifies when it reclaims a value. Polling it makes pruning O(reclaimed)
     * instead of O(cache size): the previous full-map scan ran on every store once the cache
     * was at capacity. Each reference carries its key so a queued entry can only remove the
     * slot it belongs to (see {@link #pruneReclaimedLocked()}).
     */
    private static final ReferenceQueue<Cached> REF_QUEUE = new ReferenceQueue<>();

    /** A soft value that remembers its cache key, so queue polling can drop exactly its slot. */
    private static final class KeyedSoftReference extends SoftReference<Cached> {
        private final String key;

        private KeyedSoftReference(String key, Cached referent, ReferenceQueue<? super Cached> queue) {
            super(referent, queue);
            this.key = key;
        }
    }
    /** M-11: snapshot-guarded digest; CACHE itself and its locking are unchanged. */
    private static final ScriptDigestCache SCRIPT_DIGEST = new ScriptDigestCache();
    private static final AtomicLong HITS = new AtomicLong();
    private static final AtomicLong MISSES = new AtomicLong();
    private static final AtomicLong STORES = new AtomicLong();
    private static final AtomicLong CLEARS = new AtomicLong();
    /** Values observed already reclaimed by the GC (dead {@link SoftReference}s). */
    private static final AtomicLong RECLAIMED = new AtomicLong();
    /**
     * Reclaimed lookups that force the caller to decode again. On the M32 path every such
     * lookup is decoded immediately, so this is the number of proven fresh decodes prompted by
     * reclamation (it can trail {@link #RECLAIMED} when dead slots are pruned without lookup).
     */
    private static final AtomicLong REDECODED = new AtomicLong();
    /** Accessed under the CACHE monitor, like CACHE itself. All reasons are present (zero included). */
    private static final Map<ClearReason, AtomicLong> CLEARS_BY_REASON = new EnumMap<>(ClearReason.class);

    static {
        for (ClearReason reason : ClearReason.values()) {
            CLEARS_BY_REASON.put(reason, new AtomicLong());
        }
    }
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
        maxEntries = RecipeMemoizationPolicy.clampMaxEntries(cap);
        applyEnabled(flag);
    }

    /** Applies the module toggle; package-private so tests can exercise the disable clear. */
    static void applyEnabled(boolean flag) {
        enabled = flag;
        if (!flag) {
            // Kept: a disabled module must not retain decoded recipes for a later re-enable.
            clearCache(ClearReason.CONFIG_DISABLED);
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
                invalidate(ClearReason.GLOBAL_KEY_UNAVAILABLE);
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
                invalidate(ClearReason.SCRIPT_DIGEST_UNAVAILABLE);
                return null;
            }
            digest(md, "kubejs=" + scripts);

            String key = hex(md.digest());
            // Wave 13 retention fix: do NOT clear on a global-key change. Every stored key embeds
            // the global key it was computed under, so entries from a previous key can never be
            // served under a different one; and if that exact key ever returns, all hashed inputs
            // (MC/mod/pack/tag/script state) are identical to when the value was decoded. Clearing
            // here could only discard legitimate entries (and the bounded store already protects
            // memory). Unknown/unreadable inputs still fail closed via invalidate() above.
            noteGlobalKey(key);
            return key;
        } catch (Exception e) {
            LOGGER.warn("[AtmMemOpt] M35: failed to compute global cache key; memoization disabled for this apply.", e);
            invalidate(ClearReason.GLOBAL_KEY_FAILED);
            return null;
        }
    }

    /** Records the current global key without dropping fingerprint-bound entries. */
    static void noteGlobalKey(String key) {
        synchronized (CACHE) {
            cachedGlobalKey = key;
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
        try {
            // Unchanged tree: reuse the previous digest string. Any add/remove/resize/mtime
            // change recomputes with the original algorithm (ScriptDigestCache.computeDigest).
            return SCRIPT_DIGEST.digest(dir);
        } catch (IOException | RuntimeException e) {
            LOGGER.warn("[AtmMemOpt] M35: cannot hash KubeJS server scripts; memoization disabled.", e);
            return null;
        }
    }

    /**
     * Returns the cached decode result, or empty when the entry is absent <em>or</em> was
     * reclaimed by the GC. Both cases are identical to the caller: the M32 path decodes the
     * recipe fresh from the same key inputs and stores the identical value again.
     */
    public static Optional<Cached> lookup(String key) {
        synchronized (CACHE) {
            SoftReference<Cached> ref = CACHE.get(key);
            if (ref == null) {
                MISSES.incrementAndGet();
                return Optional.empty();
            }
            Cached value = ref.get();
            if (value == null) {
                // Reclaimed under memory pressure: not a skip, not a failure, not a clear.
                // Drop the dead slot and report an ordinary miss so the caller re-decodes.
                CACHE.remove(key);
                RECLAIMED.incrementAndGet();
                // The M32 path decodes on every empty lookup, so this is a proven re-decode.
                REDECODED.incrementAndGet();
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
                // Reclaimed slots are not legitimate occupants. Prune them before giving up so
                // a pressured cache can refill without a destructive whole-cache clear.
                pruneReclaimedLocked();
                if (!RecipeMemoizationPolicy.canMemoize(CACHE.size() + 1, maxEntries, true)) {
                    return;
                }
            }
            // No capacity-clear step here: canMemoize(size + 1) passing is exactly
            // !shouldClearForCapacity(size, 1, maxEntries), so a whole-cache clear on this
            // path is unreachable dead code. At capacity the store is refused after pruning
            // (unchanged behaviour); the CAPACITY_OVERFLOW label stays in ClearReason for
            // status reporting and is still exercised by the clear-reason tests via clear().
            CACHE.put(key, new KeyedSoftReference(key, new Cached(decoded), REF_QUEUE));
            STORES.incrementAndGet();
        }
    }

    /**
     * Removes map slots whose soft value the GC has already reclaimed, by polling the
     * reference queue. Returns the number of dead slots dropped; each one is counted as a
     * reclaim. Caller must hold the CACHE lock. Removal is identity-checked
     * ({@code remove(key, ref)}): a key may have been re-stored with a fresh live reference
     * after its old one was enqueued, and that live entry must never be dropped.
     */
    private static int pruneReclaimedLocked() {
        int pruned = 0;
        Reference<? extends Cached> ref;
        while ((ref = REF_QUEUE.poll()) != null) {
            if (ref instanceof KeyedSoftReference keyedRef
                    && CACHE.remove(keyedRef.key, keyedRef)) {
                pruned++;
            }
        }
        if (pruned > 0) {
            RECLAIMED.addAndGet(pruned);
        }
        return pruned;
    }

    /** Test seam: force-clear one value, exactly as a GC-cleared SoftReference appears. */
    static boolean reclaimForTest(String key) {
        synchronized (CACHE) {
            SoftReference<Cached> ref = CACHE.get(key);
            if (ref == null || ref.get() == null) {
                return false;
            }
            ref.clear();
            // clear() alone does not enqueue; make the queue observe the reclaim exactly
            // as the GC would, so pruneReclaimedLocked() can find this slot.
            ref.enqueue();
            return true;
        }
    }

    /** Records the order-sensitive SHA-256 fingerprint of id + canonical JSON for every recipe. */
    public static void recordFingerprint(List<String> idPlusJson) {
        lastFingerprint = RecipeMemoizationPolicy.sha256Hex(idPlusJson);
    }

    /** Records an already-computed streaming SHA-256 fingerprint hex string. */
    public static void recordPrecomputedFingerprint(String fingerprintHex) {
        if (fingerprintHex != null) {
            lastFingerprint = fingerprintHex;
        }
    }

    public static String getFingerprint() {
        return lastFingerprint;
    }

    public static String status() {
        synchronized (CACHE) {
            return String.format(
                    "M35 memo=%s hits=%d misses=%d cache=%d/%d live=%d stores=%d clears=%d "
                            + "clearsByReason=%s reclaimed=%d redecoded=%d fp=%s",
                    enabled ? "ON" : "OFF", HITS.get(), MISSES.get(), CACHE.size(), maxEntries,
                    liveCountLocked(), STORES.get(), CLEARS.get(), formatClearsByReason(),
                    RECLAIMED.get(), REDECODED.get(), lastFingerprint
            );
        }
    }

    /** Values still strongly reachable in the cache right now (status visibility only). */
    private static int liveCountLocked() {
        int live = 0;
        for (SoftReference<Cached> ref : CACHE.values()) {
            if (ref != null && ref.get() != null) {
                live++;
            }
        }
        return live;
    }

    public static long getReclaimedCount() {
        return RECLAIMED.get();
    }

    public static long getRedecodedCount() {
        return REDECODED.get();
    }

    /** Snapshot of all clear reasons (labels with zero clears are included). */
    public static Map<String, Long> getClearsByReason() {
        synchronized (CACHE) {
            Map<String, Long> out = new LinkedHashMap<>();
            for (ClearReason reason : ClearReason.values()) {
                out.put(reason.label(), CLEARS_BY_REASON.get(reason).get());
            }
            return Collections.unmodifiableMap(out);
        }
    }

    private static String formatClearsByReason() {
        StringBuilder sb = new StringBuilder("{");
        for (ClearReason reason : ClearReason.values()) {
            if (sb.length() > 1) {
                sb.append(',');
            }
            sb.append(reason.label()).append('=').append(CLEARS_BY_REASON.get(reason).get());
        }
        return sb.append('}').toString();
    }

    /** Manual purge: drops every cached holder and forces a fresh global key next apply. */
    public static int clearCache() {
        return clearCache(ClearReason.MANUAL_PURGE);
    }

    /** Clears the cache for a specific reason and forces a fresh global key next apply. */
    public static int clearCache(ClearReason reason) {
        synchronized (CACHE) {
            int size = clear(reason);
            cachedGlobalKey = null;
            return size;
        }
    }

    public static void resetDiag() {
        synchronized (CACHE) {
            HITS.set(0);
            MISSES.set(0);
            STORES.set(0);
            CLEARS.set(0);
            RECLAIMED.set(0);
            REDECODED.set(0);
            for (AtomicLong counter : CLEARS_BY_REASON.values()) {
                counter.set(0);
            }
            lastFingerprint = "0";
        }
    }

    /** Fails closed when a global input cannot be verified; only counts actual clears. */
    static void invalidate(ClearReason reason) {
        synchronized (CACHE) {
            if (!CACHE.isEmpty()) {
                clear(reason);
            }
        }
    }

    /** The single point that empties the memo and attributes the clear to a reason. */
    static int clear(ClearReason reason) {
        synchronized (CACHE) {
            int size = CACHE.size();
            CACHE.clear();
            CLEARS.incrementAndGet();
            CLEARS_BY_REASON.get(reason).incrementAndGet();
            return size;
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
