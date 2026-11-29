package com.atmmemopt.opt.startup;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Module 31: bounded aggregation of periodic thread-stack samples.
 *
 * Pure Java (no Minecraft classes) so the cap/pruning logic can be unit tested.
 * Only counters and short string keys are retained - no StackTraceElement arrays,
 * no Thread references and no raw samples survive a record call.
 */
public final class StartupSampleAggregator {
    public static final int DEFAULT_MAX_DISTINCT_KEYS = 5000;
    public static final int STACK_FRAMES = 5;

    private static final String WORKER_MARKER = " :: ";

    private final Map<String, long[]> topFrames = new HashMap<>();
    private final Map<String, long[]> workerSignatures = new HashMap<>();
    /** Once a full map has no count-1 entries, pruning can never remove anything again. */
    private final boolean[] topFramesPrunable = {true};
    private final boolean[] workerSignaturesPrunable = {true};
    private final List<Marker> markers = new ArrayList<>();
    private final int maxDistinctKeys;
    private final long startNanos;
    private long samples;
    private long droppedTopFrames;
    private long droppedSignatures;

    public StartupSampleAggregator(long startNanos) {
        this(startNanos, DEFAULT_MAX_DISTINCT_KEYS);
    }

    public StartupSampleAggregator(long startNanos, int maxDistinctKeys) {
        this.startNanos = startNanos;
        this.maxDistinctKeys = Math.max(1, maxDistinctKeys);
    }

    /** One 50ms tick: one top-frame key per thread, plus a top-5 signature for worker threads. */
    public synchronized void recordSample(Map<Thread, StackTraceElement[]> stacks) {
        samples++;
        if (stacks == null) {
            return;
        }
        for (Map.Entry<Thread, StackTraceElement[]> entry : stacks.entrySet()) {
            Thread thread = entry.getKey();
            String threadName = thread == null ? "<unknown>" : thread.getName();
            StackTraceElement[] frames = entry.getValue();
            String topFrame = frames == null || frames.length == 0 ? "<empty>" : frame(frames[0]);

            droppedTopFrames += addBounded(topFrames, threadName + '\u0000' + topFrame,
                    maxDistinctKeys, topFramesPrunable);
            if (isWorkerThread(threadName)) {
                String signature = threadName + WORKER_MARKER + signature(frames);
                droppedSignatures += addBounded(workerSignatures, signature,
                        maxDistinctKeys, workerSignaturesPrunable);
            }
        }
    }

    /**
     * Adds a hit, first evicting count-1 keys when the cap is reached; returns entries dropped.
     * {@code prunable} is per-map state: after a full pruning pass leaves the map at or above
     * the cap, every entry has count > 1 and counts only ever grow, so later passes cannot
     * remove anything. Skipping them avoids an O(N) scan on every new key.
     */
    private static long addBounded(Map<String, long[]> counts, String key, int cap, boolean[] prunable) {
        long[] existing = counts.get(key);
        if (existing != null) {
            existing[0]++;
            return 0L;
        }
        long dropped = 0L;
        if (prunable[0] && counts.size() >= cap) {
            // Singletons are the least useful aggregation entries: evict them before
            // rejecting a brand-new key entirely. Count them so the report stays honest.
            int before = counts.size();
            counts.values().removeIf(count -> count[0] <= 1L);
            dropped += before - counts.size();
            if (counts.size() >= cap) {
                prunable[0] = false;
            }
        }
        if (counts.size() >= cap) {
            return dropped + 1L;
        }
        counts.put(key, new long[]{1L});
        return dropped;
    }

    private static String frame(StackTraceElement element) {
        return element.getClassName() + '.' + element.getMethodName();
    }

    private static String signature(StackTraceElement[] frames) {
        if (frames == null || frames.length == 0) {
            return "<empty>";
        }
        StringBuilder sb = new StringBuilder(256);
        int limit = Math.min(STACK_FRAMES, frames.length);
        for (int i = 0; i < limit; i++) {
            if (i > 0) {
                sb.append(" <- ");
            }
            sb.append(frame(frames[i]));
        }
        return sb.toString();
    }

    /**
     * FML/NeoForge mod-construction work runs on ModLauncher's executor and on common-pool
     * workers; the names are matched case-insensitively as prefixes. "main" is deliberately
     * not included here (its top frames already live in the per-thread table).
     */
    public static boolean isWorkerThread(String threadName) {
        if (threadName == null || threadName.isEmpty()) {
            return false;
        }
        String lower = threadName.toLowerCase(Locale.ROOT);
        return lower.startsWith("modlauncher")
                || lower.startsWith("modloading")
                || lower.startsWith("forkjoinpool.commonpool-worker")
                || lower.startsWith("pool-");
    }

    public synchronized void recordMarker(String label) {
        markers.add(new Marker((System.nanoTime() - startNanos) / 1_000_000L, label));
    }

    public synchronized long samples() {
        return samples;
    }

    public synchronized long droppedTopFrames() {
        return droppedTopFrames;
    }

    public synchronized long droppedSignatures() {
        return droppedSignatures;
    }

    public synchronized List<Marker> markers() {
        return List.copyOf(markers);
    }

    /** Most frequent top frame across all threads; "none" when no sample was recorded. */
    public synchronized String topFrame() {
        String best = null;
        long bestCount = 0L;
        for (Map.Entry<String, long[]> entry : topFrames.entrySet()) {
            if (entry.getValue()[0] > bestCount) {
                bestCount = entry.getValue()[0];
                best = entry.getKey();
            }
        }
        if (best == null) {
            return "none";
        }
        int split = best.indexOf('\u0000');
        return split < 0 ? best : best.substring(split + 1);
    }

    public synchronized List<FrameStat> topFrames(int limit) {
        return sorted(topFrames, limit, true);
    }

    public synchronized List<FrameStat> topSignatures(int limit) {
        return sorted(workerSignatures, limit, false);
    }

    private static List<FrameStat> sorted(Map<String, long[]> counts, int limit, boolean splitThread) {
        List<Map.Entry<String, long[]>> entries = new ArrayList<>(counts.entrySet());
        entries.sort(Comparator.<Map.Entry<String, long[]>>comparingLong(e -> e.getValue()[0])
                .reversed().thenComparing(Map.Entry::getKey));
        List<FrameStat> out = new ArrayList<>(Math.min(limit, entries.size()));
        for (Map.Entry<String, long[]> entry : entries) {
            if (out.size() >= limit) {
                break;
            }
            String key = entry.getKey();
            String label = key;
            if (splitThread) {
                int split = key.indexOf('\u0000');
                if (split >= 0) {
                    label = "[" + key.substring(0, split) + "] " + key.substring(split + 1);
                }
            }
            out.add(new FrameStat(label, entry.getValue()[0]));
        }
        return List.copyOf(out);
    }

    /** Immutable, bounded report text; safe to call from the sampler or a shutdown hook. */
    public synchronized String renderReport(String reason) {
        StringBuilder sb = new StringBuilder(2048);
        sb.append("[AtmMemOpt] M31 startup stack-sample report\n");
        sb.append("reason: ").append(reason).append('\n');
        sb.append("elapsedMs: ").append((System.nanoTime() - startNanos) / 1_000_000L).append('\n');
        sb.append("samples: ").append(samples).append('\n');
        sb.append("droppedTopFrames: ").append(droppedTopFrames)
          .append(", droppedSignatures: ").append(droppedSignatures).append('\n');

        sb.append("markers:\n");
        if (markers.isEmpty()) {
            sb.append("  none\n");
        } else {
            for (Marker marker : markers) {
                sb.append(String.format(Locale.ROOT, "  +%8d ms  %s%n", marker.offsetMs(), marker.label()));
            }
        }

        sb.append("top frames (per thread, class.method):\n");
        List<FrameStat> frames = topFrames(20);
        if (frames.isEmpty()) {
            sb.append("  none\n");
        } else {
            for (int i = 0; i < frames.size(); i++) {
                FrameStat stat = frames.get(i);
                sb.append(String.format(Locale.ROOT, "  #%02d %8d  %s%n", i + 1, stat.count(), stat.label()));
            }
        }

        sb.append("top-5 worker stack signatures (FML/mod-construction threads):\n");
        List<FrameStat> signatures = topSignatures(20);
        if (signatures.isEmpty()) {
            sb.append("  none\n");
        } else {
            for (int i = 0; i < signatures.size(); i++) {
                FrameStat stat = signatures.get(i);
                sb.append(String.format(Locale.ROOT, "  #%02d %8d  %s%n", i + 1, stat.count(), stat.label()));
            }
        }
        return sb.toString();
    }

    public record FrameStat(String label, long count) {
    }

    public record Marker(long offsetMs, String label) {
    }
}
