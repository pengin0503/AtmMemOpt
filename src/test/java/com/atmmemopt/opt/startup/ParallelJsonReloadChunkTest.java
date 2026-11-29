package com.atmmemopt.opt.startup;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonParseException;
import net.minecraft.util.GsonHelper;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.Reader;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Unit tests for the M37 (audit C-07) chunked JSON reload worker. */
class ParallelJsonReloadChunkTest {

    @Test
    void chunkHelperUsesOneTaskPerChunkAndPreservesPerFileOutcomeOrder() {
        AtomicInteger submissions = new AtomicInteger();
        ThreadPoolExecutor executor = new ThreadPoolExecutor(4, 4, 0L, TimeUnit.MILLISECONDS,
                new LinkedBlockingQueue<>()) {
            @Override
            public <T> java.util.concurrent.Future<T> submit(Callable<T> task) {
                submissions.incrementAndGet();
                return super.submit(task);
            }
        };
        try {
            int total = 700; // 256 + 256 + 188
            List<Callable<String>> tasks = new ArrayList<>(total);
            for (int i = 0; i < total; i++) {
                final int idx = i;
                tasks.add(() -> {
                    if (idx == 17 || idx == 300 || idx == 699) {
                        throw new IllegalArgumentException("bad json " + idx);
                    }
                    return "val-" + idx;
                });
            }

            List<ParallelJsonReloadHelper.ParseOutcome<String>> outcomes =
                    ParallelJsonReloadHelper.parseAllChunked(tasks, 256, executor);
            assertEquals(3, submissions.get(), "700 files at 256/file must submit exactly 3 tasks");
            assertEquals(total, outcomes.size());
            for (int i = 0; i < total; i++) {
                ParallelJsonReloadHelper.ParseOutcome<String> outcome = outcomes.get(i);
                if (i == 17 || i == 300 || i == 699) {
                    assertNull(outcome.value);
                    assertInstanceOf(IllegalArgumentException.class, outcome.error);
                    assertEquals("bad json " + i, outcome.error.getMessage());
                } else {
                    assertNull(outcome.error);
                    assertEquals("val-" + i, outcome.value);
                }
            }
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void chunkHelperRetriesUnfinishedFilesSequentiallyAfterInterrupt() throws Exception {
        ExecutorService executor = Executors.newFixedThreadPool(1);
        AtomicReference<Thread> caller = new AtomicReference<>();
        CountDownLatch workerStarted = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        int total = 200; // one chunk: the worker is blocked in its first file, so the whole
                         // chunk is unfinished when the caller is interrupted
        List<Callable<String>> tasks = new ArrayList<>(total);
        List<AtomicInteger> runs = new ArrayList<>(total);
        List<AtomicBoolean> ranOnCaller = new ArrayList<>(total);
        for (int i = 0; i < total; i++) {
            runs.add(new AtomicInteger());
            ranOnCaller.add(new AtomicBoolean());
        }
        for (int i = 0; i < total; i++) {
            final int idx = i;
            tasks.add(() -> {
                int run = runs.get(idx).incrementAndGet();
                if (Thread.currentThread() == caller.get()) {
                    ranOnCaller.get(idx).set(true);
                }
                if (idx == 0 && run == 1) {
                    workerStarted.countDown();
                    release.await(); // cancelled by the fallback; must not strand the caller
                }
                if (Thread.currentThread().isInterrupted()) {
                    throw new IOException("interrupt flag still set during fallback I/O at " + idx);
                }
                return "val-" + idx;
            });
        }

        AtomicReference<List<ParallelJsonReloadHelper.ParseOutcome<String>>> result = new AtomicReference<>();
        AtomicBoolean flagRestoredAfterFallback = new AtomicBoolean();
        Thread thread = new Thread(() -> {
            caller.set(Thread.currentThread());
            result.set(ParallelJsonReloadHelper.parseAllChunked(tasks, 256, executor));
            flagRestoredAfterFallback.set(Thread.currentThread().isInterrupted());
        });
        thread.start();
        try {
            assertTrue(workerStarted.await(10, TimeUnit.SECONDS), "worker should start the first chunk");
            thread.interrupt(); // caller interrupted while waiting on the first chunk's future
            thread.join(10_000);
            assertFalse(thread.isAlive(), "the caller must finish the whole fallback loop");
            assertTrue(flagRestoredAfterFallback.get(), "interrupt flag restored only AFTER the fallback loop");

            List<ParallelJsonReloadHelper.ParseOutcome<String>> outcomes = result.get();
            assertNotNull(outcomes);
            assertEquals(total, outcomes.size());
            for (int i = 0; i < total; i++) {
                assertNull(outcomes.get(i).error, "fallback I/O must not see a set interrupt flag at " + i);
                assertEquals("val-" + i, outcomes.get(i).value);
            }
            // The unfinished chunk is retried file-by-file on the calling thread, with the
            // interrupt flag still clear for every sequential read.
            for (int i = 0; i < total; i++) {
                assertTrue(ranOnCaller.get(i).get(), "file " + i + " must be retried sequentially");
            }
            assertEquals(2, runs.get(0).get(), "file 0 runs once on the worker and once in fallback");
        } finally {
            release.countDown();
            executor.shutdownNow();
        }
    }

    @Test
    void readerIsClosedOnBothSuccessfulAndFailingParse() throws IOException {
        AtomicBoolean closedOnError = new AtomicBoolean();
        Reader bad = new StringReader("{") {
            @Override
            public void close() {
                closedOnError.set(true);
                super.close();
            }
        };
        assertThrows(JsonParseException.class,
                () -> ParallelJsonReloadHelper.readAndParse(() -> bad,
                        reader -> GsonHelper.fromJson(new Gson(), reader, JsonElement.class)));
        assertTrue(closedOnError.get(), "Reader must be closed when Gson rejects the file");

        AtomicBoolean closedOnSuccess = new AtomicBoolean();
        Reader good = new StringReader("{\"a\":1}") {
            @Override
            public void close() {
                closedOnSuccess.set(true);
                super.close();
            }
        };
        JsonElement parsed = ParallelJsonReloadHelper.readAndParse(() -> good,
                reader -> GsonHelper.fromJson(new Gson(), reader, JsonElement.class));
        assertNotNull(parsed);
        assertTrue(closedOnSuccess.get(), "Reader must be closed on the success path too");
    }
}
