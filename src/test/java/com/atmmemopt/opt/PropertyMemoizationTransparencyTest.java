package com.atmmemopt.opt;

import com.atmmemopt.opt.jei.JeiUidMemoizationHelper;
import com.atmmemopt.opt.startup.RecipeMemoizationHelper;
import mezz.jei.api.ingredients.subtypes.UidContext;
import net.neoforged.neoforge.common.conditions.WithConditions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * P3 (CACHE TRANSPARENCY). Guards the interning/memoization transparency invariant: a cache
 * may change identity/performance, never an observable result. Cold, warm and post-clear
 * lookups of the same logical input must agree.
 *
 * Note: the active JEI UID cache path needs a non-empty ItemStack. Its construction requires
 * FeatureFlags/LoadingModList from a running NeoForge game (verified: Item.Properties throws
 * ExceptionInInitializerError in a plain unit JVM), so only the null-stack/inactive bypass is
 * reachable here. Likewise the Recipe carrier is a plain String via an erased generic cast;
 * loading Recipe itself initializes BuiltInRegistries and needs a full game bootstrap.
 */
class PropertyMemoizationTransparencyTest {

    @BeforeAll
    static void allowMinecraftClassesWithoutFullBootstrap() throws Exception {
        Field flag = net.minecraft.server.Bootstrap.class.getDeclaredField("isBootstrapped");
        flag.setAccessible(true);
        flag.set(null, true);
    }

    /** Erased carrier: only WithConditions.equals()/hashCode() are exercised by memoization. */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private static Optional memoDecoded(String carrier) {
        return (Optional) Optional.of(new WithConditions<>(carrier));
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static void storeDecoded(String key, Optional decoded) {
        RecipeMemoizationHelper.store(key, (Optional) decoded);
    }

    @Test
    void p3RecipeMemoizationColdWarmAndClearProduceEqualResults() {
        for (int iteration = 0; iteration < 220; iteration++) {
            RecipeMemoizationHelper.clearCache();
            String key = "p3:memo:" + iteration;
            Optional<?> decoded = iteration % 2 == 0 ? Optional.empty() : memoDecoded("carrier-" + iteration);

            assertTrue(RecipeMemoizationHelper.lookup(key).isEmpty(), "cold lookup must miss, case=" + iteration);
            storeDecoded(key, decoded);
            Optional<RecipeMemoizationHelper.Cached> warm = RecipeMemoizationHelper.lookup(key);
            Optional<RecipeMemoizationHelper.Cached> warmAgain = RecipeMemoizationHelper.lookup(key);
            assertTrue(warm.isPresent(), "warm lookup must hit, case=" + iteration);
            assertSame(warm.get(), warmAgain.get(), "warm hits must return one stable Cached instance");
            assertEquals(decoded, warm.get().decoded, "cached decoded value must be unchanged");

            assertEquals(1, RecipeMemoizationHelper.clearCache(), "clear must drop exactly the stored entry");
            assertTrue(RecipeMemoizationHelper.lookup(key).isEmpty(), "post-clear lookup must miss");
            storeDecoded(key, decoded);
            assertEquals(decoded, RecipeMemoizationHelper.lookup(key).orElseThrow().decoded,
                    "re-stored value must equal the cold value");
        }
        RecipeMemoizationHelper.clearCache();
    }

    @Test
    void p3RecipeFingerprintIsIndependentOfMemoCacheState() {
        for (int iteration = 0; iteration < 200; iteration++) {
            List<String> lines = new ArrayList<>();
            for (int i = 0; i < 1 + iteration % 9; i++) {
                lines.add("p3:memo:" + iteration + ":recipe_" + i + ":{json:" + i + "}");
            }
            RecipeMemoizationHelper.clearCache();
            RecipeMemoizationHelper.recordFingerprint(lines);
            String cold = RecipeMemoizationHelper.getFingerprint();
            storeDecoded("p3:memo:" + iteration, Optional.empty());
            RecipeMemoizationHelper.recordFingerprint(new ArrayList<>(lines));
            String warm = RecipeMemoizationHelper.getFingerprint();
            RecipeMemoizationHelper.clearCache();
            RecipeMemoizationHelper.recordFingerprint(new ArrayList<>(lines));
            String afterClear = RecipeMemoizationHelper.getFingerprint();
            assertEquals(cold, warm, "fingerprint must not depend on a warm memo cache");
            assertEquals(cold, afterClear, "fingerprint must not depend on cache clearing");
        }
    }

    @Test
    void p3JeiUidBypassResultsAreIndependentOfRegistrationAndClear() {
        for (int iteration = 0; iteration < 220; iteration++) {
            JeiUidMemoizationHelper.resetDiag();
            Object uid = new String("p3-uid-" + iteration);
            JeiUidMemoizationHelper.beginRegistration();
            long epoch = JeiUidMemoizationHelper.getEpoch();
            try {
                // Null stack and null context both bypass the cache by contract; the supplied
                // computation (the exact original JEI call) must be returned unchanged.
                Object cold = JeiUidMemoizationHelper.memoize(null, UidContext.Ingredient,
                        JeiUidMemoizationHelper.PATH_STACK, () -> uid);
                Object warm = JeiUidMemoizationHelper.memoize(null, UidContext.Ingredient,
                        JeiUidMemoizationHelper.PATH_STACK, () -> uid);
                Object nullContext = JeiUidMemoizationHelper.memoize(null, null,
                        JeiUidMemoizationHelper.PATH_TYPED, () -> uid);
                assertSame(uid, cold, "bypass must return the supplied UID");
                assertSame(uid, warm, "a second bypass call must be identical");
                assertSame(uid, nullContext, "null context must return the supplied UID");
                assertEquals(0, JeiUidMemoizationHelper.getCacheSize(), "bypass must not populate cache");
                JeiUidMemoizationHelper.clearCache();
                assertSame(uid, JeiUidMemoizationHelper.memoize(null, UidContext.Ingredient,
                        JeiUidMemoizationHelper.PATH_STACK, () -> uid), "post-clear bypass must be identical");
            } finally {
                JeiUidMemoizationHelper.endRegistration();
            }
            assertEquals(0, JeiUidMemoizationHelper.getCacheSize(), "endRegistration must drop all UIDs");
            assertEquals(epoch, JeiUidMemoizationHelper.getEpoch(), "closing a window must not change its epoch");
        }
        JeiUidMemoizationHelper.resetDiag();
    }
}
