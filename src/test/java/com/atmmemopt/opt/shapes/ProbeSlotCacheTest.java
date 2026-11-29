package com.atmmemopt.opt.shapes;

import org.junit.jupiter.api.Test;

import java.lang.ref.ReferenceQueue;
import java.lang.reflect.Field;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** M-08: the two-slot probe must survive collisions and only remove its exact entry. */
class ProbeSlotCacheTest {

    private static final class Ref extends ProbeSlotCache.Entry<Object> {
        Ref(Object referent, int probe) {
            super(referent, probe);
        }

        Ref(Object referent, ReferenceQueue<Object> queue, int probe) {
            super(referent, queue, probe);
        }
    }

    private static Ref slot(ProbeSlotCache<Object, Ref> cache, String name) throws Exception {
        Field field = ProbeSlotCache.class.getDeclaredField(name);
        field.setAccessible(true);
        return (Ref) field.get(cache);
    }

    @Test
    void bothCollidingEntriesStayProbeable() throws Exception {
        ProbeSlotCache<Object, Ref> cache = new ProbeSlotCache<>();
        Ref first = new Ref(new Object(), 7);
        Ref second = new Ref(new Object(), 7);
        Ref third = new Ref(new Object(), 7);

        cache.put(first);
        assertSame(first, cache.get(7));
        cache.put(second);
        assertSame(second, cache.get(7));
        assertSame(first, slot(cache, "slotB"), "a live colliding probe must not be evicted");

        // A third colliding entry displaces the older of the two live slots.
        cache.put(third);
        assertSame(third, cache.get(7));
        assertSame(second, slot(cache, "slotB"));
        assertSame(third, slot(cache, "slotA"));
    }

    @Test
    void removeIsExactAndClearDropsBothSlots() {
        ProbeSlotCache<Object, Ref> cache = new ProbeSlotCache<>();
        Ref first = new Ref(new Object(), 11);
        Ref second = new Ref(new Object(), 11);
        cache.put(first);
        cache.put(second);

        cache.remove(first);
        assertSame(second, cache.get(11));
        cache.remove(first);
        assertSame(second, cache.get(11));
        cache.clear();
        assertNull(cache.get(11));
    }

    @Test
    void deadReferentIsAMissAndEnqueuedRefCanBeRemoved() throws Exception {
        ReferenceQueue<Object> queue = new ReferenceQueue<>();
        ProbeSlotCache<Object, Ref> cache = new ProbeSlotCache<>();
        Ref stale = new Ref(new Object(), queue, 3);
        Ref live = new Ref(new Object(), 3);
        cache.put(stale);
        cache.put(live);

        stale.clear(); // clear() drops the referent; enqueue() simulates GC registration
        assertTrue(stale.enqueue());
        Ref enqueued = (Ref) queue.remove(1000);
        assertEquals(stale, enqueued);
        cache.remove(enqueued);
        assertSame(live, cache.get(3));
        assertNull(cache.get(4));
    }
}
