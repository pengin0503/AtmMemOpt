package com.atmmemopt.opt.nbt;

import com.atmmemopt.config.AtmMemOptConfig;
import net.minecraft.nbt.StringTag;

import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;

/**
 * Module 40a/b (RAM): Bounded interning for short NBT {@code CompoundTag} map keys
 * and immutable {@code StringTag} values (<= 64 chars).
 *
 * Modded ATM10 worlds hold millions of CompoundTags with repeated keys ("id", "Count",
 * "Slot", "Items", "Energy", "FluidName", "neoforge:attachments", etc.) and repeated
 * short StringTag values (item/block/fluid IDs, enum names, direction names).
 */
public final class NbtInternOptHelper {
    public static final int MAX_INTERNED_STRING_LENGTH = 64;

    private static volatile int maxKeyEntries = 32768;
    private static volatile int maxStringTagEntries = 65536;

    private static final ConcurrentHashMap<String, String> KEY_CACHE = new ConcurrentHashMap<>(4096);

    private static final ConcurrentHashMap<String, WeakTagRef> STRING_TAG_CACHE = new ConcurrentHashMap<>(8192);
    private static final ReferenceQueue<StringTag> STRING_TAG_QUEUE = new ReferenceQueue<>();

    private static final LongAdder KEY_HITS = new LongAdder();
    private static final LongAdder STRING_TAG_HITS = new LongAdder();
    private static final LongAdder EVICTIONS = new LongAdder();

    private NbtInternOptHelper() {
    }

    public static void refreshConfig() {
        if (!AtmMemOptConfig.isSpecLoaded()) {
            return;
        }
        try {
            maxKeyEntries = AtmMemOptConfig.NBT_KEY_MAX_CACHE_ENTRIES.get();
            maxStringTagEntries = AtmMemOptConfig.STRING_TAG_MAX_CACHE_ENTRIES.get();
            drainTagQueue();
            if (KEY_CACHE.size() > maxKeyEntries) {
                KEY_CACHE.clear();
            }
            if (STRING_TAG_CACHE.size() > maxStringTagEntries) {
                EVICTIONS.add(STRING_TAG_CACHE.size());
                STRING_TAG_CACHE.clear();
            }
        } catch (IllegalStateException ignored) {
        }
    }

    public static String internKey(String key) {
        if (key == null || key.isEmpty() || key.length() > MAX_INTERNED_STRING_LENGTH) {
            return key;
        }
        int cap = maxKeyEntries;
        if (cap <= 0) {
            return key;
        }
        String existing = KEY_CACHE.get(key);
        if (existing != null) {
            if (existing != key) {
                KEY_HITS.increment();
            }
            return existing;
        }
        if (KEY_CACHE.size() >= cap) {
            return key;
        }
        String prev = KEY_CACHE.putIfAbsent(key, key);
        if (prev != null) {
            if (prev != key) {
                KEY_HITS.increment();
            }
            return prev;
        }
        return key;
    }

    public static StringTag internStringTag(StringTag tag) {
        if (tag == null) {
            return null;
        }
        String value = tag.getAsString();
        if (value == null || value.isEmpty() || value.length() > MAX_INTERNED_STRING_LENGTH) {
            return tag;
        }
        int cap = maxStringTagEntries;
        if (cap <= 0) {
            return tag;
        }
        WeakTagRef existingRef = STRING_TAG_CACHE.get(value);
        if (existingRef != null) {
            StringTag cached = existingRef.get();
            if (cached != null) {
                if (cached != tag) {
                    STRING_TAG_HITS.increment();
                }
                return cached;
            }
            STRING_TAG_CACHE.remove(value, existingRef);
        }
        drainTagQueue();
        if (STRING_TAG_CACHE.size() >= cap) {
            return tag;
        }
        WeakTagRef newRef = new WeakTagRef(value, tag, STRING_TAG_QUEUE);
        WeakTagRef prevRef = STRING_TAG_CACHE.putIfAbsent(value, newRef);
        if (prevRef != null) {
            StringTag prev = prevRef.get();
            if (prev != null) {
                if (prev != tag) {
                    STRING_TAG_HITS.increment();
                }
                return prev;
            }
            STRING_TAG_CACHE.replace(value, prevRef, newRef);
        }
        return tag;
    }

    private static void drainTagQueue() {
        WeakTagRef ref;
        int drained = 0;
        while (drained < 64 && (ref = (WeakTagRef) STRING_TAG_QUEUE.poll()) != null) {
            if (STRING_TAG_CACHE.remove(ref.lookupKey, ref)) {
                EVICTIONS.increment();
            }
            drained++;
        }
    }

    public static int clearCache() {
        int removed = KEY_CACHE.size() + STRING_TAG_CACHE.size();
        KEY_CACHE.clear();
        STRING_TAG_CACHE.clear();
        while (STRING_TAG_QUEUE.poll() != null) {
        }
        return removed;
    }

    public static long getKeyHits() {
        return KEY_HITS.sum();
    }

    public static long getStringTagHits() {
        return STRING_TAG_HITS.sum();
    }

    public static int getKeyCacheSize() {
        return KEY_CACHE.size();
    }

    public static int getStringTagCacheSize() {
        return STRING_TAG_CACHE.size();
    }

    public static int getMaxKeyEntries() {
        return maxKeyEntries;
    }

    public static int getMaxStringTagEntries() {
        return maxStringTagEntries;
    }

    public static long getEvictions() {
        return EVICTIONS.sum();
    }

    private static final class WeakTagRef extends WeakReference<StringTag> {
        final String lookupKey;

        WeakTagRef(String lookupKey, StringTag referent, ReferenceQueue<StringTag> queue) {
            super(referent, queue);
            this.lookupKey = lookupKey;
        }
    }
}
