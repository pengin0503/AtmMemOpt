package com.atmmemopt.opt;

import com.atmmemopt.opt.climate.ClimateParameterOptHelper;
import com.atmmemopt.opt.jei.JeiFuelRecipeCacheHelper;
import com.atmmemopt.opt.jei.JeiParallelCategoryPolicy;
import com.atmmemopt.opt.model.BakedQuadOptHelper;
import com.atmmemopt.opt.shapes.VoxelShapeOptHelper;
import com.atmmemopt.opt.startup.JeiFilterOptHelper;
import com.atmmemopt.opt.startup.ParallelJsonReloadHelper;
import com.atmmemopt.opt.startup.ReloadProfiler;
import com.atmmemopt.opt.startup.StartupSampleAggregator;
import com.atmmemopt.opt.startup.RecipeMemoizationHelper;
import com.atmmemopt.opt.startup.RecipeMemoizationPolicy;
import com.atmmemopt.opt.startup.RecipeParallelDecodeHelper;
import com.atmmemopt.opt.startup.RecipeParallelDecodePolicy;
import com.atmmemopt.opt.irons.SpellContainerOptHelper;
import io.redspace.ironsspellbooks.api.spells.SpellSlot;
import net.minecraft.server.packs.resources.PreparableReloadListener;
import it.unimi.dsi.fastutil.doubles.DoubleArrayList;
import it.unimi.dsi.fastutil.doubles.DoubleList;
import net.minecraft.world.level.biome.Climate;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.Callable;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * P2 (INPUT IMMUTABILITY). Guards audit findings M-01/M-02 (Wave 6/7a): Climate.Parameter
 * interning overwrote the caller's array, and other helpers mutated caller-owned arrays or
 * collections. Every reachable helper that accepts an array/collection is called on a deep
 * snapshot of its input, and the snapshot must still be identical afterwards.
 */
class PropertyInputImmutabilityTest {

    /** Snapshot helper for a generic list of immutable/identity elements. */
    private static <T> List<T> snapshot(List<T> input) {
        return new ArrayList<>(input);
    }

    private static <T> Set<T> snapshot(Set<T> input) {
        return new HashSet<>(input);
    }

    private static int[] snapshot(int[] input) {
        return input.clone();
    }

    private static Climate.Parameter[] snapshot(Climate.Parameter[] input) {
        return input.clone();
    }

    private static double[] snapshot(DoubleList input) {
        double[] copy = new double[input.size()];
        for (int i = 0; i < copy.length; i++) {
            copy[i] = input.getDouble(i);
        }
        return copy;
    }

    private static Map<Thread, StackTraceElement[]> snapshotStacks(Map<Thread, StackTraceElement[]> input) {
        Map<Thread, StackTraceElement[]> copy = new LinkedHashMap<>();
        input.forEach((thread, frames) -> copy.put(thread, frames == null ? null : frames.clone()));
        return copy;
    }

    private static void assertDoubleListUnchanged(double[] snapshot, DoubleList input, String context) {
        assertEquals(snapshot.length, input.size(), context + ": size");
        for (int i = 0; i < snapshot.length; i++) {
            assertEquals(snapshot[i], input.getDouble(i), context + ": element " + i);
        }
    }

    @Test
    void p2ClimateInternArrayDoesNotMutateCallerArray() {
        Random random = new Random(0x5EED_0000_0000_0001L);
        for (int iteration = 0; iteration < 220; iteration++) {
            int size = iteration % 9 == 0 ? 0 : 1 + random.nextInt(16); // M-01: include empty arrays
            Climate.Parameter[] input = new Climate.Parameter[size];
            for (int i = 0; i < size; i++) {
                long min = random.nextInt(2_001) - 1_000L;
                input[i] = new Climate.Parameter(min, min + random.nextInt(1_001));
            }
            Climate.Parameter[] before = snapshot(input);
            ClimateParameterOptHelper.internArray(input);
            assertArrayEquals(before, input, "case=" + iteration + ": caller array must be untouched");
        }
    }

    @Test
    void p2BakedQuadInternVerticesDoesNotMutateCallerArray() {
        Random random = new Random(0x5EED_0000_0000_0002L);
        for (int iteration = 0; iteration < 220; iteration++) {
            int[] input = new int[iteration % 11 == 0 ? 0 : 1 + random.nextInt(40)];
            for (int i = 0; i < input.length; i++) {
                input[i] = random.nextInt();
            }
            int[] before = snapshot(input);
            BakedQuadOptHelper.internVertices(input);
            assertArrayEquals(before, input, "case=" + iteration + ": caller vertex array must be untouched");
        }
    }

    @Test
    void p2VoxelShapeInternDoubleListDoesNotMutateCallerList() {
        Random random = new Random(0x5EED_0000_0000_0003L);
        for (int iteration = 0; iteration < 220; iteration++) {
            int size = iteration % 13 == 0 ? 0 : 1 + random.nextInt(8);
            double[] values = new double[size];
            for (int i = 0; i < size; i++) {
                values[i] = random.nextInt(5) * 0.25d;
            }
            DoubleArrayList input = DoubleArrayList.wrap(values.clone());
            double[] before = snapshot(input);
            VoxelShapeOptHelper.internDoubleList(input);
            assertDoubleListUnchanged(before, input, "case=" + iteration);
        }
    }

    @Test
    void p2PurePolicyHelpersDoNotMutateCallerArraysOrSets() {
        Random random = new Random(0x5EED_0000_0000_0004L);
        for (int iteration = 0; iteration < 200; iteration++) {
            int[] counts = new int[random.nextInt(32)];
            for (int i = 0; i < counts.length; i++) {
                counts[i] = random.nextInt(1_000);
            }
            int[] countsBefore = snapshot(counts);
            JeiParallelCategoryPolicy.fingerprint(counts);
            assertArrayEquals(countsBefore, counts, "JEI fingerprint must not mutate counts");

            Set<String> allowed = new HashSet<>();
            Set<String> learned = new HashSet<>();
            Set<String> configured = new HashSet<>();
            for (int i = 0; i < 8; i++) {
                String ns = "ns_" + random.nextInt(10);
                allowed.add(ns);
                if (random.nextBoolean()) {
                    learned.add("type_" + random.nextInt(10));
                }
                configured.add("type_" + random.nextInt(10));
            }
            Set<String> allowedBefore = snapshot(allowed);
            Set<String> learnedBefore = snapshot(learned);
            Set<String> configuredBefore = snapshot(configured);
            JeiParallelCategoryPolicy.isAllowed("ns_" + random.nextInt(10), allowed);
            RecipeParallelDecodePolicy.isBlocklisted("type_" + random.nextInt(10), configured, learned);
            assertEquals(allowedBefore, allowed, "isAllowed must not mutate its set");
            assertEquals(learnedBefore, learned, "isBlocklisted must not mutate learned set");
            assertEquals(configuredBefore, configured, "isBlocklisted must not mutate configured set");
        }
    }

    @Test
    void p2StringSequenceHelpersDoNotMutateCallerLists() {
        Random random = new Random(0x5EED_0000_0000_0005L);
        for (int iteration = 0; iteration < 200; iteration++) {
            List<String> values = new ArrayList<>();
            for (int i = 0; i < random.nextInt(24); i++) {
                values.add("ns:recipe_" + random.nextInt(20) + "{\"n\":" + random.nextInt(100) + "}");
            }
            List<String> before = snapshot(values);
            RecipeParallelDecodePolicy.fingerprint(values);
            RecipeParallelDecodePolicy.fingerprintHex(values);
            RecipeMemoizationPolicy.sha256Hex(values);
            RecipeMemoizationHelper.recordFingerprint(values);
            RecipeParallelDecodeHelper.recordApply(values, iteration % 2 == 0, 1);
            assertEquals(before, values, "case=" + iteration + ": list must be untouched");
        }
    }

    @Test
    void p2JeiFilterMergeDoesNotMutateCallerCollections() {
        Random random = new Random(0x5EED_0000_0000_0006L);
        for (int iteration = 0; iteration < 200; iteration++) {
            List<Object> snapshotList = new ArrayList<>();
            List<Object> pending = new ArrayList<>();
            for (int i = 0; i < random.nextInt(24); i++) {
                snapshotList.add(new String("element_" + random.nextInt(12)));
            }
            for (int i = 0; i < random.nextInt(16); i++) {
                pending.add(new String("pending_" + random.nextInt(12)));
            }
            List<Object> snapshotBefore = snapshot(snapshotList);
            List<Object> pendingBefore = snapshot(pending);
            List<Object> merged = JeiFilterOptHelper.mergeDeferredSnapshot(snapshotList, pending);
            assertEquals(snapshotBefore, snapshotList, "snapshot list must be untouched");
            assertEquals(pendingBefore, pending, "pending collection must be untouched");
            assertEquals(snapshotList.size() + pending.size(), merged.size());
        }
    }

    @Test
    void p2ParallelHelpersDoNotMutateCallerLists() {
        Random random = new Random(0x5EED_0000_0000_0007L);
        for (int iteration = 0; iteration < 180; iteration++) {
            int size = 1 + random.nextInt(300);
            List<RecipeParallelDecodeHelper.Input<Integer>> inputs = new ArrayList<>(size);
            List<Callable<String>> tasks = new ArrayList<>(size);
            for (int i = 0; i < size; i++) {
                final int index = i;
                inputs.add(new RecipeParallelDecodeHelper.Input<>("ns:r" + index, null, () -> index));
                tasks.add(() -> "v" + index);
            }
            List<RecipeParallelDecodeHelper.Input<Integer>> inputsBefore = snapshot(inputs);
            List<Callable<String>> tasksBefore = snapshot(tasks);

            RecipeParallelDecodeHelper.decodeAll(inputs, iteration % 2 == 0);
            ParallelJsonReloadHelper.parseAllParallel(tasks);
            JeiFuelRecipeCacheHelper.put(new Object(), tasks);

            assertEquals(inputsBefore.size(), inputs.size(), "decode inputs must be untouched");
            for (int i = 0; i < size; i++) {
                assertTrue(inputsBefore.get(i) == inputs.get(i), "input " + i + " preserved");
                assertTrue(tasksBefore.get(i) == tasks.get(i), "task " + i + " preserved");
            }
        }
        JeiFuelRecipeCacheHelper.clearCache();
    }

    @Test
    void p2SampleAggregatorDoesNotMutateCallerStackArrays() {
        Random random = new Random(0x5EED_0000_0000_0008L);
        for (int iteration = 0; iteration < 200; iteration++) {
            StartupSampleAggregator aggregator = new StartupSampleAggregator(0L, 1 + random.nextInt(8));
            Map<Thread, StackTraceElement[]> stacks = new LinkedHashMap<>();
            for (int i = 0; i < 1 + random.nextInt(6); i++) {
                Thread thread = new Thread("p2-sample-" + iteration + "-" + i);
                StackTraceElement[] frames = new StackTraceElement[random.nextInt(8)];
                for (int f = 0; f < frames.length; f++) {
                    frames[f] = new StackTraceElement("C" + f, "m", "F.java", f + 1);
                }
                stacks.put(thread, frames);
            }
            Map<Thread, StackTraceElement[]> before = snapshotStacks(stacks);
            aggregator.recordSample(stacks);
            assertEquals(before.keySet(), stacks.keySet());
            for (Map.Entry<Thread, StackTraceElement[]> entry : before.entrySet()) {
                assertArrayEquals(entry.getValue(), stacks.get(entry.getKey()),
                        "caller stack trace arrays must be untouched");
            }
        }
    }

    @Test
    void p2EmptySlotArrayAndReloadListenerListAreCallerSafe() {
        Random random = new Random(0x5EED_0000_0000_0009L);
        for (int iteration = 0; iteration < 200; iteration++) {
            // M-02: the returned array must be caller-owned; mutating it must not
            // poison the cached empty-slot sentinel.
            int length = random.nextInt(8);
            SpellSlot[] fromHelper = SpellContainerOptHelper.getEmptySlotArray(length);
            assertEquals(length, fromHelper.length);
            for (int i = 0; i < length; i++) {
                assertNull(fromHelper[i]);
            }
            if (length > 0) {
                fromHelper[0] = new SpellSlot(null, 1);
                SpellSlot[] secondCall = SpellContainerOptHelper.getEmptySlotArray(length);
                assertNull(secondCall[0],
                        "Mutating the returned array must not poison the cached empty slot array");
            }

            List<PreparableReloadListener> listeners = new ArrayList<>();
            for (int i = 0; i < random.nextInt(6); i++) {
                listeners.add(null); // createSession only wraps delegates; no reload is executed
            }
            List<PreparableReloadListener> listenersBefore = snapshot(listeners);
            ReloadProfiler.createSession(listeners);
            assertEquals(listenersBefore, listeners);
        }
    }
}
