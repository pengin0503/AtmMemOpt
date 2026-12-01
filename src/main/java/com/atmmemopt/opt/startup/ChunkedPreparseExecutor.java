package com.atmmemopt.opt.startup;

import com.atmmemopt.opt.concurrent.AtmMemOptWorkers;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.function.Function;

/**
 * Shared chunked parallel pre-parse executor used by M46 ({@link DataMapPreparseHelper})
 * and M48 ({@link TagLoaderPreparseHelper}). Preserves each caller's exact worker-interrupt,
 * success-counting, and malformed-chunk semantics via explicit parameters.
 */
final class ChunkedPreparseExecutor {
    private ChunkedPreparseExecutor() {
    }

    @FunctionalInterface
    interface OutcomeFactory<T, O> {
        O create(T value, Throwable error, boolean parallelAttempted);
    }

    @FunctionalInterface
    interface BatchFactory<O, B> {
        B create(List<O> outcomes, boolean interrupted);
    }

    private record Slot<T>(T value, Throwable error, boolean parallelAttempted) {
    }

    static <I, T, O, B> B execute(
            List<I> inputs,
            boolean parallel,
            int chunkSize,
            String label,
            String malformedChunkMessage,
            boolean clearWorkerInterrupt,
            Function<I, Callable<T>> parserExtractor,
            Runnable onWorkerTaskSubmitted,
            Runnable onParallelSuccess,
            OutcomeFactory<T, O> outcomeFactory,
            BatchFactory<O, B> batchFactory
    ) {
        if (inputs == null || inputs.isEmpty()) {
            return batchFactory.create(new ArrayList<>(), false);
        }
        List<O> outcomes = new ArrayList<>(inputs.size());
        if (!parallel) {
            for (I input : inputs) {
                outcomes.add(runSequentially(parserExtractor.apply(input), outcomeFactory));
            }
            return batchFactory.create(outcomes, false);
        }

        int n = inputs.size();
        int chunkCount = (n + chunkSize - 1) / chunkSize;
        ExecutorService pool = AtmMemOptWorkers.getPool();
        List<Future<Slot<T>[]>> futures = new ArrayList<>(Collections.nCopies(chunkCount, null));
        boolean interrupted = false;
        for (int c = 0; c < chunkCount; c++) {
            int start = c * chunkSize;
            int end = Math.min(n, start + chunkSize);
            try {
                onWorkerTaskSubmitted.run();
                futures.set(c, pool.submit(() -> {
                    @SuppressWarnings("unchecked")
                    Slot<T>[] slots = new Slot[end - start];
                    for (int k = 0; k < slots.length; k++) {
                        if (Thread.currentThread().isInterrupted()) {
                            if (clearWorkerInterrupt) {
                                Thread.interrupted();
                            }
                            for (int j = k; j < slots.length; j++) {
                                slots[j] = new Slot<>(null,
                                        new InterruptedException(label + " worker interrupted"), true);
                            }
                            break;
                        }
                        Callable<T> parser = parserExtractor.apply(inputs.get(start + k));
                        try {
                            slots[k] = new Slot<>(parser.call(), null, true);
                        } catch (Throwable t) {
                            slots[k] = new Slot<>(null, t, true);
                        }
                    }
                    return slots;
                }));
            } catch (RuntimeException rejected) {
                // Pool rejected the chunk (shutdown race): leave the rest sequential/vanilla.
                futures.set(c, null);
            }
        }

        for (int c = 0; c < chunkCount; c++) {
            int start = c * chunkSize;
            int end = Math.min(n, start + chunkSize);
            Future<Slot<T>[]> future = futures.get(c);
            if (future == null) {
                for (int i = start; i < end; i++) {
                    outcomes.add(runSequentially(parserExtractor.apply(inputs.get(i)), outcomeFactory));
                }
                continue;
            }
            try {
                Slot<T>[] slots = future.get();
                if (slots == null || slots.length != (end - start)) {
                    for (int i = start; i < end; i++) {
                        outcomes.add(outcomeFactory.create(
                                null, new IllegalStateException(malformedChunkMessage), true));
                    }
                } else {
                    for (Slot<T> slot : slots) {
                        if (slot != null && slot.error() == null && slot.parallelAttempted()
                                && onParallelSuccess != null) {
                            onParallelSuccess.run();
                        }
                        outcomes.add(slot != null
                                ? outcomeFactory.create(slot.value(), slot.error(), slot.parallelAttempted())
                                : outcomeFactory.create(null,
                                        new IllegalStateException("Null " + label + " outcome"), true));
                    }
                }
            } catch (InterruptedException ie) {
                interrupted = true;
                for (Future<Slot<T>[]> pending : futures) {
                    if (pending != null && !pending.isDone()) {
                        pending.cancel(false);
                    }
                }
                for (int i = start; i < n; i++) {
                    outcomes.add(outcomeFactory.create(null, ie, true));
                }
                Thread.interrupted();
                break;
            } catch (ExecutionException ee) {
                Throwable cause = ee.getCause() != null ? ee.getCause() : ee;
                for (int i = start; i < end; i++) {
                    outcomes.add(outcomeFactory.create(null, cause, true));
                }
            } catch (RuntimeException cancelled) {
                for (int i = start; i < end; i++) {
                    outcomes.add(outcomeFactory.create(null, cancelled, true));
                }
            }
        }
        return batchFactory.create(outcomes, interrupted);
    }

    private static <T, O> O runSequentially(Callable<T> parser, OutcomeFactory<T, O> outcomeFactory) {
        try {
            return outcomeFactory.create(parser.call(), null, false);
        } catch (Throwable t) {
            return outcomeFactory.create(null, t, false);
        }
    }
}
