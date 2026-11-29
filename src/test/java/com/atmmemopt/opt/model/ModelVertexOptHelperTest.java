package com.atmmemopt.opt.model;

import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import java.lang.ref.Reference;
import java.lang.ref.ReferenceQueue;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.concurrent.ConcurrentHashMap;

import static org.junit.jupiter.api.Assertions.*;

class ModelVertexOptHelperTest {

    @Test
    void testInternVector3fDeduplicatesByExactBits() {
        ModelVertexOptHelper.clearCache();

        Vector3f a = ModelVertexOptHelper.internVector3f(-4.0f, 0.0f, 8.5f);
        Vector3f b = ModelVertexOptHelper.internVector3f(-4.0f, 0.0f, 8.5f);
        Vector3f c = ModelVertexOptHelper.internVector3f(-4.0f, -0.0f, 8.5f);
        Vector3f d = ModelVertexOptHelper.internVector3f(1.0f, 2.0f, 3.0f);

        assertSame(a, b, "Identical float coordinates must return the same Vector3f instance");
        assertNotSame(a, c, "-0.0f and +0.0f must remain distinct by raw bit pattern");
        assertNotSame(a, d);
        assertEquals(3, ModelVertexOptHelper.getCacheSize());
        assertTrue(ModelVertexOptHelper.getHits() >= 1);

        assertEquals(3, ModelVertexOptHelper.clearCache());
        assertEquals(0, ModelVertexOptHelper.getCacheSize());
    }

    @Test
    void staleRefDrainKeepsLiveReplacementForSameBits() throws Exception {
        ModelVertexOptHelper.clearCache();
        Field cacheField = ModelVertexOptHelper.class.getDeclaredField("CACHE");
        cacheField.setAccessible(true);
        @SuppressWarnings("unchecked")
        ConcurrentHashMap<Object, Object> cache = (ConcurrentHashMap<Object, Object>) cacheField.get(null);
        Constructor<?> ctor = Class.forName("com.atmmemopt.opt.model.ModelVertexOptHelper$WeakVec3fRef")
                .getDeclaredConstructor(int.class, int.class, int.class, Vector3f.class, ReferenceQueue.class);
        ctor.setAccessible(true);
        Method drain = ModelVertexOptHelper.class.getDeclaredMethod("drainQueue");
        drain.setAccessible(true);

        int x = Float.floatToRawIntBits(1f), y = Float.floatToRawIntBits(2f), z = Float.floatToRawIntBits(3f);
        Field queueField = ModelVertexOptHelper.class.getDeclaredField("QUEUE");
        queueField.setAccessible(true);
        @SuppressWarnings("unchecked")
        ReferenceQueue<Vector3f> queue = (ReferenceQueue<Vector3f>) queueField.get(null);
        Object stale = ctor.newInstance(x, y, z, new Vector3f(1f, 2f, 3f), queue);
        Object replacement = ctor.newInstance(x, y, z, new Vector3f(1f, 2f, 3f), queue);
        cache.put(stale, stale);
        cache.put(replacement, replacement); // equal key, new value
        ((Reference<?>) stale).enqueue();

        drain.invoke(null);
        assertSame(replacement, cache.get(stale), "drain must not remove a live replacement ref");
        assertEquals(1, cache.size());
        ModelVertexOptHelper.clearCache();
    }

    @Test
    void testCapRejectionStillAllowsExistingHits() throws Exception {
        ModelVertexOptHelper.clearCache();
        Field maxField = ModelVertexOptHelper.class.getDeclaredField("cachedMaxEntries");
        Field loadedField = ModelVertexOptHelper.class.getDeclaredField("configLoaded");
        maxField.setAccessible(true);
        loadedField.setAccessible(true);
        int prevMax = (int) maxField.get(null);
        boolean prevLoaded = (boolean) loadedField.get(null);
        try {
            maxField.set(null, 1);
            loadedField.set(null, true);
            long beforeRej = ModelVertexOptHelper.getCapRejections();

            Vector3f first = ModelVertexOptHelper.internVector3f(1.0f, 2.0f, 3.0f);
            Vector3f duplicate = new Vector3f(1.0f, 2.0f, 3.0f);
            Vector3f firstHit = ModelVertexOptHelper.internVector3f(duplicate.x, duplicate.y, duplicate.z);
            assertSame(first, firstHit, "A separately constructed Vector3f with identical bits must hit the cache");
            assertEquals(beforeRej, ModelVertexOptHelper.getCapRejections());

            Vector3f second = ModelVertexOptHelper.internVector3f(4.0f, 5.0f, 6.0f);
            assertNotSame(first, second);
            assertEquals(beforeRej + 1, ModelVertexOptHelper.getCapRejections());
        } finally {
            maxField.set(null, prevMax);
            loadedField.set(null, prevLoaded);
            ModelVertexOptHelper.clearCache();
        }
    }
}
