package com.atmmemopt.opt.text;

import com.atmmemopt.config.AtmMemOptConfig;
import net.minecraft.network.chat.contents.PlainTextContents;

import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;

/**
 * Module 40c (RAM): Bounded weak interning for immutable {@link PlainTextContents.LiteralContents}
 * instances with short strings (<= 64 chars).
 *
 * Vanilla {@code PlainTextContents.create(String)} only shares the empty string {@code ""}.
 * Modpacks like ATM10 allocate hundreds of thousands of identical short literal components
 * across JEI, tooltips, Patchouli, FTB Quests, and GUI labels.
 */
public final class LiteralContentsOptHelper {
    public static final int MAX_LENGTH = 64;

    private static volatile int maxEntries = 65536;

    private static final ConcurrentHashMap<String, WeakLiteralRef> CACHE = new ConcurrentHashMap<>(8192);
    private static final ReferenceQueue<PlainTextContents> QUEUE = new ReferenceQueue<>();

    private static final LongAdder HITS = new LongAdder();
    private static final LongAdder EVICTIONS = new LongAdder();

    private LiteralContentsOptHelper() {
    }

    public static void refreshConfig() {
        if (!AtmMemOptConfig.isSpecLoaded()) {
            return;
        }
        try {
            maxEntries = AtmMemOptConfig.LITERAL_CONTENTS_MAX_CACHE_ENTRIES.get();
            drainQueue();
            if (CACHE.size() > maxEntries) {
                EVICTIONS.add(CACHE.size());
                CACHE.clear();
            }
        } catch (IllegalStateException ignored) {
        }
    }

    public static PlainTextContents intern(PlainTextContents contents) {
        if (contents == null || contents == PlainTextContents.EMPTY) {
            return contents;
        }
        if (!(contents instanceof PlainTextContents.LiteralContents)) {
            return contents;
        }
        String text = contents.text();
        if (text == null || text.isEmpty() || text.length() > MAX_LENGTH) {
            return contents;
        }
        int cap = maxEntries;
        if (cap <= 0) {
            return contents;
        }
        WeakLiteralRef existingRef = CACHE.get(text);
        if (existingRef != null) {
            PlainTextContents cached = existingRef.get();
            if (cached != null) {
                if (cached != contents) {
                    HITS.increment();
                }
                return cached;
            }
            CACHE.remove(text, existingRef);
        }
        drainQueue();
        if (CACHE.size() >= cap) {
            return contents;
        }
        WeakLiteralRef newRef = new WeakLiteralRef(text, contents, QUEUE);
        WeakLiteralRef prevRef = CACHE.putIfAbsent(text, newRef);
        if (prevRef != null) {
            PlainTextContents prev = prevRef.get();
            if (prev != null) {
                if (prev != contents) {
                    HITS.increment();
                }
                return prev;
            }
            CACHE.replace(text, prevRef, newRef);
        }
        return contents;
    }

    private static void drainQueue() {
        WeakLiteralRef ref;
        int drained = 0;
        while (drained < 64 && (ref = (WeakLiteralRef) QUEUE.poll()) != null) {
            if (CACHE.remove(ref.text, ref)) {
                EVICTIONS.increment();
            }
            drained++;
        }
    }

    public static int clearCache() {
        int removed = CACHE.size();
        CACHE.clear();
        while (QUEUE.poll() != null) {
        }
        return removed;
    }

    public static long getHits() {
        return HITS.sum();
    }

    public static int getCacheSize() {
        return CACHE.size();
    }

    public static int getMaxEntries() {
        return maxEntries;
    }

    public static long getEvictions() {
        return EVICTIONS.sum();
    }

    private static final class WeakLiteralRef extends WeakReference<PlainTextContents> {
        final String text;

        WeakLiteralRef(String text, PlainTextContents referent, ReferenceQueue<PlainTextContents> queue) {
            super(referent, queue);
            this.text = text;
        }
    }
}
