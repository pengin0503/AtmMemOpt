package com.atmmemopt.opt.text;

import com.atmmemopt.config.AtmMemOptConfig;
import com.atmmemopt.mixin.text.StyleAccessor;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.TextColor;
import net.minecraft.resources.ResourceLocation;

import java.lang.ref.Reference;
import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;

/**
 * Module 22: Interns plain (event/font/insertion-free) immutable Style instances.
 *
 * Only the exact {@code net.minecraft.network.chat.Style} class is interned; subclasses and
 * styles carrying a click event, hover event, font or insertion are returned untouched.
 *
 * Packs hasColor + all 5 nullable tri-state Booleans into a single int bitmask and uses a
 * self-keyed WeakReference + ThreadLocal probe for zero-allocation cache hits.
 */
public final class StyleOptHelper {
    private static final ConcurrentHashMap<StyleKey, KeyedStyleRef> CACHE = new ConcurrentHashMap<>(4096);
    private static final ReferenceQueue<Style> QUEUE = new ReferenceQueue<>();
    private static final ThreadLocal<LookupStyleKey> LOOKUP_KEY = ThreadLocal.withInitial(LookupStyleKey::new);

    private static final LongAdder HITS = new LongAdder();
    private static final LongAdder EMPTY_UNIFIED = new LongAdder();
    private static final LongAdder EVICTIONS = new LongAdder();

    private static volatile int cachedMaxEntries = 65536;
    private static volatile boolean configLoaded = false;

    private StyleOptHelper() {
    }

    public static void refreshConfig() {
        if (!AtmMemOptConfig.isSpecLoaded()) {
            return;
        }
        try {
            cachedMaxEntries = AtmMemOptConfig.PLAIN_STYLE_MAX_CACHE_ENTRIES.get();
            configLoaded = true;
            drainQueue();
            if (CACHE.size() > cachedMaxEntries) {
                EVICTIONS.add(CACHE.size());
                CACHE.clear();
            }
        } catch (IllegalStateException ignored) {
        }
    }

    private static int getMaxEntries() {
        if (!configLoaded && AtmMemOptConfig.isSpecLoaded()) {
            refreshConfig();
        }
        return cachedMaxEntries;
    }

    private static int triState(Boolean b) {
        return b == null ? 0 : (b ? 2 : 1);
    }

    /**
     * @return a canonical instance for plain styles, the original style otherwise
     */
    public static Style intern(Style style) {
        if (style == null || style == Style.EMPTY) {
            return style;
        }
        // Subclasses from mods are never shared, even when they happen to be plain.
        if (style.getClass() != Style.class) {
            return style;
        }
        if (style.getClickEvent() != null || style.getHoverEvent() != null || style.getInsertion() != null) {
            return style;
        }
        // Without the mixin framework the accessor is not applied, so degrade to no-interning.
        if (!(style instanceof StyleAccessor accessor)) {
            return style;
        }
        ResourceLocation font = accessor.atmmemopt$getFont();
        if (font != null) {
            return style;
        }

        int colorValue = 0;
        TextColor color = style.getColor();
        if (color != null) {
            colorValue = color.getValue();
        }
        // Nullable Boolean fields: null = inherit (0), false = explicit off (1), true = explicit on (2).
        int flags = (color != null ? 1 : 0)
                | (triState(accessor.atmmemopt$getBold()) << 1)
                | (triState(accessor.atmmemopt$getItalic()) << 3)
                | (triState(accessor.atmmemopt$getUnderlined()) << 5)
                | (triState(accessor.atmmemopt$getStrikethrough()) << 7)
                | (triState(accessor.atmmemopt$getObfuscated()) << 9);

        if (flags == 0) {
            EMPTY_UNIFIED.increment();
            return Style.EMPTY;
        }

        int maxEntries = getMaxEntries();
        if (maxEntries <= 0) {
            return style;
        }
        LookupStyleKey lookup = LOOKUP_KEY.get().set(colorValue, flags);
        KeyedStyleRef fastRef = CACHE.get(lookup);
        if (fastRef != null) {
            Style cached = fastRef.get();
            if (cached != null) {
                if (cached != style) {
                    HITS.increment();
                }
                return cached;
            }
        }

        drainQueue();
        if (CACHE.size() >= maxEntries) {
            return style;
        }

        KeyedStyleRef candidateRef = new KeyedStyleRef(colorValue, flags, style, QUEUE);
        final Style[] resultHolder = new Style[1];
        CACHE.compute(candidateRef, (k, existingRef) -> {
            if (existingRef != null) {
                Style cached = existingRef.get();
                if (cached != null) {
                    if (cached != style) {
                        HITS.increment();
                    }
                    resultHolder[0] = cached;
                    return existingRef;
                }
            }
            if (CACHE.size() >= maxEntries) {
                resultHolder[0] = style;
                return null;
            }
            resultHolder[0] = style;
            return candidateRef;
        });
        return resultHolder[0];
    }

    public static int clearCache() {
        int removed = CACHE.size();
        CACHE.clear();
        while (QUEUE.poll() != null) {
            // drain
        }
        return removed;
    }

    private static void drainQueue() {
        Reference<? extends Style> ref;
        while ((ref = QUEUE.poll()) != null) {
            KeyedStyleRef keyed = (KeyedStyleRef) ref;
            CACHE.remove(keyed, keyed);
        }
    }

    public static long getHits() {
        return HITS.sum();
    }

    public static long getEmptyUnified() {
        return EMPTY_UNIFIED.sum();
    }

    public static long getEvictions() {
        return EVICTIONS.sum();
    }

    public static int getCacheSize() {
        drainQueue();
        return CACHE.size();
    }

    public static int getCachedMaxEntries() {
        return getMaxEntries();
    }

    private interface StyleKey {
        int colorValue();
        int flags();
        int hash();
    }

    private static boolean keysEqual(StyleKey self, Object obj) {
        if (self == obj) return true;
        if (!(obj instanceof StyleKey other)) return false;
        return self.hash() == other.hash()
                && self.colorValue() == other.colorValue()
                && self.flags() == other.flags();
    }

    private static final class KeyedStyleRef extends WeakReference<Style> implements StyleKey {
        final int colorValue;
        final int flags;
        final int hash;

        KeyedStyleRef(int colorValue, int flags, Style referent, ReferenceQueue<Style> queue) {
            super(referent, queue);
            this.colorValue = colorValue;
            this.flags = flags;
            this.hash = 31 * colorValue + flags;
        }

        @Override
        public int colorValue() {
            return colorValue;
        }

        @Override
        public int flags() {
            return flags;
        }

        @Override
        public int hash() {
            return hash;
        }

        @Override
        public int hashCode() {
            return hash;
        }

        @Override
        public boolean equals(Object obj) {
            return keysEqual(this, obj);
        }
    }

    private static final class LookupStyleKey implements StyleKey {
        private int colorValue;
        private int flags;
        private int hash;

        LookupStyleKey set(int colorValue, int flags) {
            this.colorValue = colorValue;
            this.flags = flags;
            this.hash = 31 * colorValue + flags;
            return this;
        }

        @Override
        public int colorValue() {
            return colorValue;
        }

        @Override
        public int flags() {
            return flags;
        }

        @Override
        public int hash() {
            return hash;
        }

        @Override
        public int hashCode() {
            return hash;
        }

        @Override
        public boolean equals(Object obj) {
            return keysEqual(this, obj);
        }
    }
}
