package com.atmmemopt.mixin;

import com.atmmemopt.mixin.datamap.DataMapLoaderMixin;
import com.atmmemopt.mixin.recipe.RecipeManagerMixin;
import com.atmmemopt.mixin.startup.AdvancementPredecodeMixin;
import com.atmmemopt.mixin.tags.TagLoaderLoadPreparseMixin;
import com.atmmemopt.opt.startup.RecipeParallelDecodeHelper;
import com.atmmemopt.opt.startup.RecipePredecodeSession;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.util.profiling.ProfilerFiller;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Wave 33 Finding 3 regression test (M46 / M47 / M48):
 * Verifies that when the wrapped vanilla loader/apply method throws an uncaught exception,
 * the {@code @WrapMethod} try/finally cleanup still removes the per-thread session
 * {@link ThreadLocal} and restores the deferred caller interrupt flag.
 */
class ExceptionSafeMixinCleanupTest {

    @Test
    @SuppressWarnings({"rawtypes", "unchecked"})
    void m46DataMapLoaderCleansThreadLocalsAndRestoresInterruptOnException() throws Exception {
        ThreadLocal<Object> activeSession = threadLocalField(DataMapLoaderMixin.class, "ATMMEMOPT$ACTIVE_PREPARSE");
        ThreadLocal<Boolean> restoreInterrupt = threadLocalField(DataMapLoaderMixin.class, "ATMMEMOPT$RESTORE_INTERRUPT");
        ThreadLocal<Boolean> inPartialFallback = threadLocalField(DataMapLoaderMixin.class, "ATMMEMOPT$IN_PARTIAL_FALLBACK");

        DataMapLoaderMixin mixin = new DataMapLoaderMixin() {};
        Method wrapper = DataMapLoaderMixin.class.getDeclaredMethod(
                "atmmemopt$ensureLoadCleanup", ResourceManager.class, ProfilerFiller.class, Operation.class);
        wrapper.setAccessible(true);

        // Clear any leftover interrupt state on the test thread.
        Thread.interrupted();
        try {
            Operation<Map> throwingOp = args -> {
                restoreInterrupt.set(true);
                inPartialFallback.set(true);
                throw new IllegalStateException("simulated DataMapLoader.load failure");
            };

            InvocationTargetException thrown = assertThrows(InvocationTargetException.class,
                    () -> wrapper.invoke(mixin, null, null, throwingOp));
            assertInstanceOf(IllegalStateException.class, thrown.getCause());
            assertNull(activeSession.get(), "M46 active session ThreadLocal must be empty after exception");
            assertFalse(Boolean.TRUE.equals(inPartialFallback.get()),
                    "M46 partial-fallback ThreadLocal must be cleared after exception");
            assertFalse(Boolean.TRUE.equals(restoreInterrupt.get()),
                    "M46 restore-interrupt ThreadLocal must be cleared after exception");
            assertTrue(Thread.interrupted(), "M46 deferred caller interrupt flag must be restored on exception");
        } finally {
            Thread.interrupted();
            activeSession.remove();
            restoreInterrupt.remove();
            inPartialFallback.remove();
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void m47AdvancementPredecodeCleansThreadLocalsAndRestoresInterruptOnException() throws Exception {
        ThreadLocal<Object> activeSession = threadLocalField(AdvancementPredecodeMixin.class, "ATMMEMOPT$ACTIVE_PREDECODE");
        ThreadLocal<Boolean> restoreInterrupt = threadLocalField(AdvancementPredecodeMixin.class, "ATMMEMOPT$RESTORE_INTERRUPT");

        AdvancementPredecodeMixin mixin = new AdvancementPredecodeMixin() {};
        Method wrapper = AdvancementPredecodeMixin.class.getDeclaredMethod(
                "atmmemopt$ensurePredecodeCleanup", Map.class, ResourceManager.class, ProfilerFiller.class, Operation.class);
        wrapper.setAccessible(true);

        Thread.interrupted();
        try {
            Operation<Void> throwingOp = args -> {
                restoreInterrupt.set(true);
                throw new IllegalStateException("simulated ServerAdvancementManager.apply failure");
            };

            InvocationTargetException thrown = assertThrows(InvocationTargetException.class,
                    () -> wrapper.invoke(mixin, Map.of(), null, null, throwingOp));
            assertInstanceOf(IllegalStateException.class, thrown.getCause());
            assertNull(activeSession.get(), "M47 active session ThreadLocal must be empty after exception");
            assertFalse(Boolean.TRUE.equals(restoreInterrupt.get()),
                    "M47 restore-interrupt ThreadLocal must be cleared after exception");
            assertTrue(Thread.interrupted(), "M47 deferred caller interrupt flag must be restored on exception");
        } finally {
            Thread.interrupted();
            activeSession.remove();
            restoreInterrupt.remove();
        }
    }

    @Test
    @SuppressWarnings({"rawtypes", "unchecked"})
    void m48TagLoaderCleansThreadLocalsAndRestoresInterruptOnException() throws Exception {
        ThreadLocal<Object> activeSession = threadLocalField(TagLoaderLoadPreparseMixin.class, "ATMMEMOPT$ACTIVE_PREPARSE");
        ThreadLocal<Boolean> restoreInterrupt = threadLocalField(TagLoaderLoadPreparseMixin.class, "ATMMEMOPT$RESTORE_INTERRUPT");

        TagLoaderLoadPreparseMixin mixin = new TagLoaderLoadPreparseMixin() {};
        Method wrapper = TagLoaderLoadPreparseMixin.class.getDeclaredMethod(
                "atmmemopt$ensureLoadCleanup", ResourceManager.class, Operation.class);
        wrapper.setAccessible(true);

        Thread.interrupted();
        try {
            Operation<Map> throwingOp = args -> {
                restoreInterrupt.set(true);
                throw new IllegalStateException("simulated TagLoader.load failure");
            };

            InvocationTargetException thrown = assertThrows(InvocationTargetException.class,
                    () -> wrapper.invoke(mixin, null, throwingOp));
            assertInstanceOf(IllegalStateException.class, thrown.getCause());
            assertNull(activeSession.get(), "M48 active session ThreadLocal must be empty after exception");
            assertFalse(Boolean.TRUE.equals(restoreInterrupt.get()),
                    "M48 restore-interrupt ThreadLocal must be cleared after exception");
            assertTrue(Thread.interrupted(), "M48 deferred caller interrupt flag must be restored on exception");
        } finally {
            Thread.interrupted();
            activeSession.remove();
            restoreInterrupt.remove();
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void m32RecipeManagerCleansThreadLocalAndPreservesInterruptOnException() throws Exception {
        ThreadLocal<Object> activeSession = threadLocalField(RecipeManagerMixin.class, "ATMMEMOPT$ACTIVE_PREDECODE");

        RecipeManagerMixin mixin = new RecipeManagerMixin() {};
        Method wrapper = RecipeManagerMixin.class.getDeclaredMethod(
                "atmmemopt$ensurePredecodeCleanup", Map.class, ResourceManager.class, ProfilerFiller.class, Operation.class);
        wrapper.setAccessible(true);

        RecipePredecodeSession<Object> dummySession = new RecipePredecodeSession<>(
                new Object[0],
                new RecipeParallelDecodeHelper.Attempt[0],
                "0000",
                false,
                0,
                0
        );

        Thread.interrupted();
        try {
            Operation<Void> throwingOp = args -> {
                activeSession.set(dummySession);
                Thread.currentThread().interrupt();
                throw new IllegalStateException("simulated RecipeManager.apply failure");
            };

            InvocationTargetException thrown = assertThrows(InvocationTargetException.class,
                    () -> wrapper.invoke(mixin, Map.of(), null, null, throwingOp));
            assertInstanceOf(IllegalStateException.class, thrown.getCause());
            assertNull(activeSession.get(), "M32/M35 active session ThreadLocal must be empty after exception");
            assertTrue(Thread.interrupted(), "M32/M35 caller interrupt flag must remain set on exception");
        } finally {
            Thread.interrupted();
            activeSession.remove();
        }
    }

    @SuppressWarnings("unchecked")
    private static <T> ThreadLocal<T> threadLocalField(Class<?> owner, String name) throws Exception {
        Field field = owner.getDeclaredField(name);
        field.setAccessible(true);
        return (ThreadLocal<T>) field.get(null);
    }
}
