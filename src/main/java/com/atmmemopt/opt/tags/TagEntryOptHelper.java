package com.atmmemopt.opt.tags;

import com.atmmemopt.config.AtmMemOptConfig;
import com.atmmemopt.mixin.tags.TagEntryAccessor;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagEntry;

import java.lang.ref.Reference;
import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;

/**
 * Module 16: Interns immutable TagEntry(id, tag, required) instances across datapack tags.
 * Uses a self-keyed WeakReference + ThreadLocal probe for zero-allocation hits and lower overhead.
 */
public final class TagEntryOptHelper {
    private static final ConcurrentHashMap<TagKeyView, KeyedTagEntryRef> CACHE = new ConcurrentHashMap<>(4096);
    private static final ReferenceQueue<TagEntry> QUEUE = new ReferenceQueue<>();
    private static final ThreadLocal<LookupTagKey> LOOKUP_KEY = ThreadLocal.withInitial(LookupTagKey::new);
    private static final LongAdder INTERN_HITS = new LongAdder();
    private static final LongAdder EVICTIONS = new LongAdder();

    private static volatile int cachedMaxEntries = 65536;
    private static volatile boolean configLoaded = false;

    private TagEntryOptHelper() {
    }

    public static void refreshConfig() {
        if (!AtmMemOptConfig.isSpecLoaded()) {
            return;
        }
        try {
            cachedMaxEntries = AtmMemOptConfig.TAG_ENTRY_MAX_CACHE_ENTRIES.get();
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

    public static TagEntry intern(TagEntry entry) {
        if (entry == null) {
            return null;
        }
        int maxEntries = getMaxEntries();
        if (maxEntries <= 0) {
            return entry;
        }
        drainQueue();

        TagEntryAccessor acc = (TagEntryAccessor) entry;
        ResourceLocation id = acc.atmmemopt$getId();
        if (id == null) {
            return entry;
        }
        int flags = (acc.atmmemopt$isTag() ? 1 : 0) | (acc.atmmemopt$isRequired() ? 2 : 0);

        LookupTagKey lookup = LOOKUP_KEY.get().set(id, flags);
        KeyedTagEntryRef fastRef;
        try {
            fastRef = CACHE.get(lookup);
        } finally {
            lookup.clear();
        }
        if (fastRef != null) {
            TagEntry cached = fastRef.get();
            if (cached != null) {
                if (cached != entry) {
                    INTERN_HITS.increment();
                }
                return cached;
            }
        }

        if (CACHE.size() >= maxEntries) {
            return entry;
        }

        KeyedTagEntryRef candidateRef = new KeyedTagEntryRef(id, flags, entry, QUEUE);
        final TagEntry[] resultHolder = new TagEntry[1];
        CACHE.compute(candidateRef, (k, existingRef) -> {
            if (existingRef != null) {
                TagEntry cached = existingRef.get();
                if (cached != null) {
                    if (cached != entry) {
                        INTERN_HITS.increment();
                    }
                    resultHolder[0] = cached;
                    return existingRef;
                }
            }
            if (CACHE.size() >= maxEntries) {
                resultHolder[0] = entry;
                return null;
            }
            resultHolder[0] = entry;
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
        Reference<? extends TagEntry> ref;
        while ((ref = QUEUE.poll()) != null) {
            KeyedTagEntryRef keyed = (KeyedTagEntryRef) ref;
            CACHE.remove(keyed, keyed);
        }
    }

    public static long getInternHits() {
        return INTERN_HITS.sum();
    }

    public static int getCacheSize() {
        drainQueue();
        return CACHE.size();
    }

    public static int getCachedMaxEntries() {
        return getMaxEntries();
    }

    public static long getEvictions() {
        return EVICTIONS.sum();
    }

    private interface TagKeyView {
        ResourceLocation id();
        int flags();
        int hash();
    }

    private static boolean keysEqual(TagKeyView self, Object obj) {
        if (self == obj) return true;
        if (!(obj instanceof TagKeyView other)) return false;
        return self.hash() == other.hash()
                && self.flags() == other.flags()
                && (self.id() == other.id() || self.id().equals(other.id()));
    }

    private static final class KeyedTagEntryRef extends WeakReference<TagEntry> implements TagKeyView {
        final ResourceLocation id;
        final int flags;
        final int hash;

        KeyedTagEntryRef(ResourceLocation id, int flags, TagEntry referent, ReferenceQueue<TagEntry> queue) {
            super(referent, queue);
            this.id = id;
            this.flags = flags;
            this.hash = 31 * id.hashCode() + flags;
        }

        @Override
        public ResourceLocation id() {
            return id;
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

    private static final class LookupTagKey implements TagKeyView {
        private ResourceLocation id;
        private int flags;
        private int hash;

        LookupTagKey set(ResourceLocation id, int flags) {
            this.id = id;
            this.flags = flags;
            this.hash = 31 * id.hashCode() + flags;
            return this;
        }

        void clear() {
            this.id = null;
            this.flags = 0;
            this.hash = 0;
        }

        @Override
        public ResourceLocation id() {
            return id;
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
