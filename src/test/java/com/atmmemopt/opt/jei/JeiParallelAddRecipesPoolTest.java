package com.atmmemopt.opt.jei;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JeiParallelAddRecipesPoolTest {

    @Test
    void poolIsSharedDaemonBoundedAndClosedAtRegistrationEnd() throws Exception {
        Field poolField = JeiParallelAddRecipesHelper.class.getDeclaredField("pool");
        poolField.setAccessible(true);
        Method poolMethod = JeiParallelAddRecipesHelper.class.getDeclaredMethod("pool");
        poolMethod.setAccessible(true);

        JeiParallelAddRecipesHelper.endRegistration();
        assertNull(poolField.get(null), "no pool before first use");

        ExecutorService first = (ExecutorService) poolMethod.invoke(null);
        ExecutorService second = (ExecutorService) poolMethod.invoke(null);
        assertSame(first, second, "all categories share one pool");
        assertFalse(first.isShutdown());

        int bound = Math.max(1, Math.min(Runtime.getRuntime().availableProcessors(), 8));
        assertTrue(first instanceof ThreadPoolExecutor);
        assertEquals(bound, ((ThreadPoolExecutor) first).getCorePoolSize());

        // Hold each worker until all permitted threads have started, then release them.
        CountDownLatch arrived = new CountDownLatch(bound);
        CountDownLatch release = new CountDownLatch(1);
        List<Future<Boolean>> results = new ArrayList<>();
        Set<String> names = Collections.synchronizedSet(new HashSet<>());
        for (int i = 0; i < bound; i++) {
            results.add(first.submit(() -> {
                names.add(Thread.currentThread().getName());
                arrived.countDown();
                release.await();
                return Thread.currentThread().isDaemon();
            }));
        }
        assertTrue(arrived.await(10, TimeUnit.SECONDS), "all bounded workers should run");
        release.countDown();
        for (Future<Boolean> result : results) {
            assertTrue(result.get(10, TimeUnit.SECONDS), "pool threads must be daemons");
        }
        assertEquals(bound, names.size(), "pool must be bounded by min(cores, 8)");
        assertTrue(names.stream().allMatch(n -> n.startsWith("atmmemopt-jei-addrecipes")));

        JeiParallelAddRecipesHelper.endRegistration();
        assertTrue(first.isShutdown(), "registration end must close the pool");
        assertNull(poolField.get(null));
        ExecutorService after = (ExecutorService) poolMethod.invoke(null);
        assertNotSame(first, after, "a new window gets a fresh pool");
        JeiParallelAddRecipesHelper.endRegistration();
    }
}
