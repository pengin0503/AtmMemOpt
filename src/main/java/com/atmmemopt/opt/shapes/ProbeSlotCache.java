package com.atmmemopt.opt.shapes;

import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;

/**
 * Two-entry probe cache for weak cache refs sharing the same integer probe hash.
 *
 * A single-slot probe pins one shape for the lifetime of its referent: a colliding shape
 * can never install its own probe entry, so every lookup falls through to the full key
 * path. Keeping two slots lets a collision displace the older entry while lookups stay
 * allocation-free (no map entry, iterator or temporary object is created on a hit).
 */
final class ProbeSlotCache<T, E extends ProbeSlotCache.Entry<T>> {
    /** Weak ref that carries the probe hash it was stored under. */
    static class Entry<T> extends WeakReference<T> {
        final int probe;

        Entry(T referent, int probe) {
            super(referent);
            this.probe = probe;
        }

        Entry(T referent, ReferenceQueue<? super T> queue, int probe) {
            super(referent, queue);
            this.probe = probe;
        }
    }

    private volatile E slotA;
    private volatile E slotB;

    /** @return the matching live ref, or null; allocation-free on both hit and miss. */
    E get(int probe) {
        E a = slotA;
        if (a != null && a.probe == probe && a.get() != null) {
            return a;
        }
        E b = slotB;
        if (b != null && b.probe == probe && b.get() != null) {
            return b;
        }
        return null;
    }

    /** Installs a ref; the newest ref takes slot A, a still-live former slot A moves to slot B. */
    void put(E ref) {
        E a = slotA;
        if (a == null || a.get() == null) {
            slotA = ref;
            return;
        }
        slotB = a;
        slotA = ref;
    }

    /** Removes exactly this ref, never a replacement installed in the same slot. */
    void remove(E ref) {
        if (slotA == ref) {
            slotA = null;
        }
        if (slotB == ref) {
            slotB = null;
        }
    }

    void clear() {
        slotA = null;
        slotB = null;
    }
}
