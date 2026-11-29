package com.atmmemopt.opt.startup;

import java.util.concurrent.atomic.LongAdder;

/**
 * Module 44 (Startup CPU + Native/Heap RAM, Oracle Index): Tracks deferred ONNX Runtime +
 * AllMiniLmL6V2 neural-network embedding threads in {@code rearth.oracle.SemanticSearch}.
 *
 * Defers the ~6.8s startup CPU burn and ~50-150 MB ONNX/InMemoryEmbeddingStore memory
 * footprint until the player actually opens Oracle Index's semantic search UI.
 */
public final class OracleIndexOptHelper {
    private static final LongAdder DEFERRED_COUNT = new LongAdder();
    private static final LongAdder TRIGGERED_ON_DEMAND = new LongAdder();

    private OracleIndexOptHelper() {
    }

    public static void recordDeferred() {
        DEFERRED_COUNT.increment();
    }

    public static void recordTriggeredOnDemand() {
        TRIGGERED_ON_DEMAND.increment();
    }

    public static long getDeferredCount() {
        return DEFERRED_COUNT.sum();
    }

    public static long getTriggeredOnDemand() {
        return TRIGGERED_ON_DEMAND.sum();
    }
}
