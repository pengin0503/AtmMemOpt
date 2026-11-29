package com.atmmemopt.opt.startup;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StartupSampleAggregatorTest {

    private static StackTraceElement frame(String className, String method) {
        return new StackTraceElement(className, method, className.replace('.', '/') + ".java", 1);
    }

    @Test
    void countsPerThreadTopFramesAndAggregatesWorkerSignatures() {
        StartupSampleAggregator aggregator = new StartupSampleAggregator(System.nanoTime());
        Thread main = new Thread(() -> {}, "main");
        Thread worker = new Thread(() -> {}, "modloading-sync-worker");

        Map<Thread, StackTraceElement[]> stacks = new LinkedHashMap<>();
        stacks.put(main, new StackTraceElement[]{frame("com.example.Main", "run")});
        stacks.put(worker, new StackTraceElement[]{
                frame("a.A", "one"), frame("a.B", "two"), frame("a.C", "three"),
                frame("a.D", "four"), frame("a.E", "five"), frame("a.F", "six")
        });
        aggregator.recordSample(stacks);
        aggregator.recordSample(stacks);

        assertEquals(2L, aggregator.samples());
        assertEquals("com.example.Main.run", aggregator.topFrame());
        assertEquals(2L, aggregator.topFrames(10).get(0).count());
        assertEquals("main", aggregator.topFrames(10).get(0).label().substring(1, 5));

        List<StartupSampleAggregator.FrameStat> signatures = aggregator.topSignatures(10);
        assertEquals(1, signatures.size());
        assertEquals(2L, signatures.get(0).count());
        assertTrue(signatures.get(0).label().startsWith("modloading-sync-worker :: "));
        // Six real frames are present; only the top five are retained in the signature.
        assertEquals(4, signatures.get(0).label().split(" <- ", -1).length - 1);
        assertFalse(signatures.get(0).label().contains("a.F.six"));
    }

    @Test
    void capsDistinctKeysAndCountsEvictions() {
        int cap = 3;
        StartupSampleAggregator aggregator = new StartupSampleAggregator(System.nanoTime(), cap);
        Thread thread = new Thread(() -> {}, "main");
        for (int i = 0; i < 8; i++) {
            aggregator.recordSample(Map.of(thread, new StackTraceElement[]{frame("com.example.C" + i, "m" + i)}));
        }

        assertEquals(8L, aggregator.samples());
        assertTrue(aggregator.topFrames(10).size() <= cap);
        assertTrue(aggregator.droppedTopFrames() > 0L,
                "evicting count-1 keys must be reflected in the dropped counter");
    }

    @Test
    void fullMapWithoutSingletonsNeverPrunesAgain() {
        int cap = 2;
        StartupSampleAggregator aggregator = new StartupSampleAggregator(System.nanoTime(), cap);
        Thread thread = new Thread(() -> {}, "main");
        // Two distinct keys, each seen twice: the cap is full with no count-1 entries.
        for (int repeat = 0; repeat < 2; repeat++) {
            for (int i = 0; i < cap; i++) {
                aggregator.recordSample(Map.of(thread,
                        new StackTraceElement[]{frame("com.example.Hot" + i, "m")}));
            }
        }
        assertEquals(2, aggregator.topFrames(10).size());
        long before = aggregator.droppedTopFrames();

        // New keys cannot evict these entries; every rejection counts exactly one drop.
        for (int i = 0; i < 5; i++) {
            aggregator.recordSample(Map.of(thread,
                    new StackTraceElement[]{frame("com.example.Cold" + i, "m")}));
        }
        assertEquals(before + 5, aggregator.droppedTopFrames());
        assertEquals(2, aggregator.topFrames(10).size());
        assertTrue(aggregator.topFrames(10).stream().allMatch(s -> s.label().contains("Hot")));
    }

    @Test
    void verifiesWorkerThreadNamePredicate() {
        assertTrue(StartupSampleAggregator.isWorkerThread("modloading-sync-worker"));
        assertTrue(StartupSampleAggregator.isWorkerThread("ModLoading-worker-3"));
        assertTrue(StartupSampleAggregator.isWorkerThread("pool-19-thread-1"));
        assertTrue(StartupSampleAggregator.isWorkerThread("ForkJoinPool.commonPool-worker-7"));
        assertFalse(StartupSampleAggregator.isWorkerThread("main"));
        assertFalse(StartupSampleAggregator.isWorkerThread("Worker-ResourceReload-3"));
        assertFalse(StartupSampleAggregator.isWorkerThread(null));
    }

    @Test
    void rendersBoundedReportWithMarkersAndCounters() {
        StartupSampleAggregator aggregator = new StartupSampleAggregator(System.nanoTime());
        aggregator.recordMarker("AtmMemOpt constructor start");
        aggregator.recordSample(Map.of(new Thread(() -> {}, "main"),
                new StackTraceElement[]{frame("com.example.Main", "run")}));
        aggregator.recordMarker("AtmMemOpt constructor end");

        String report = aggregator.renderReport("title-screen");
        assertTrue(report.contains("reason: title-screen"));
        assertTrue(report.contains("samples: 1"));
        assertTrue(report.contains("AtmMemOpt constructor start"));
        assertTrue(report.contains("AtmMemOpt constructor end"));
        assertTrue(report.contains("com.example.Main.run"));
        assertTrue(report.contains("top-5 worker stack signatures"));

        // Report generation must not consume or mutate the aggregate.
        assertEquals(1L, aggregator.samples());
        assertEquals(2, aggregator.markers().size(), "two markers were recorded");
        List<StartupSampleAggregator.Marker> markers = new ArrayList<>(aggregator.markers());
        assertEquals("AtmMemOpt constructor start", markers.get(0).label());
    }
}
