package com.atmmemopt.opt.startup;

import com.atmmemopt.config.AtmMemOptConfig;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.fml.loading.FMLEnvironment;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Module 31 (diagnostics, default OFF): a daemon thread that samples every thread's stack
 * every 50ms from AtmMemOpt's constructor until the title screen is reached (or a 240s
 * timeout), so the otherwise silent loader-layer startup can be attributed.
 *
 * Only bounded aggregates survive a sample (see {@link StartupSampleAggregator}); no
 * StackTraceElement arrays or Thread references are retained. The report overwrites
 * logs/atmmemopt-startup-samples.txt on completion and on JVM shutdown if the title screen
 * is never reached. Sampling stops permanently after the first completion and the thread
 * is never created when the flag is off.
 */
public final class StartupSampler {
    private static final Logger LOGGER = LoggerFactory.getLogger("AtmMemOptStartupSampler");
    private static final int SAMPLE_INTERVAL_MS = 50;
    private static final long TIMEOUT_SECONDS = 240L;
    private static final String REPORT_NAME = "atmmemopt-startup-samples.txt";

    private static final AtomicBoolean FINISHED = new AtomicBoolean();
    private static final AtomicBoolean HOOK_REGISTERED = new AtomicBoolean();

    private static volatile StartupSampleAggregator aggregator;
    private static volatile Thread samplerThread;

    private StartupSampler() {
    }

    /**
     * Called at the earliest point available to the mod constructor. Self-gates on the
     * early-read config flag (default false) and the physical client; with the flag off
     * this method does nothing at all - no thread, no hook, no marker.
     */
    public static void start() {
        if (FINISHED.get() || samplerThread != null || !enabled() || FMLEnvironment.dist != Dist.CLIENT) {
            return;
        }
        StartupSampleAggregator fresh = new StartupSampleAggregator(System.nanoTime());
        fresh.recordMarker("AtmMemOpt constructor start");
        aggregator = fresh;
        if (HOOK_REGISTERED.compareAndSet(false, true)) {
            Thread hook = new Thread(StartupSampler::onShutdown, "AtmMemOpt-StartupSampler-Shutdown");
            hook.setDaemon(true);
            try {
                Runtime.getRuntime().addShutdownHook(hook);
            } catch (Throwable t) {
                LOGGER.warn("[AtmMemOpt] M31: could not register startup-sampler shutdown hook.", t);
            }
        }
        Thread thread = new Thread(StartupSampler::sampleLoop, "AtmMemOpt-StartupSampler");
        thread.setDaemon(true);
        samplerThread = thread;
        thread.start();
    }

    /** No-op diagnostic marker when the sampler is not active. */
    public static void recordMarker(String label) {
        StartupSampleAggregator active = aggregator;
        if (active != null && !FINISHED.get()) {
            active.recordMarker(label);
        }
    }

    /** Called once when the client's title screen finishes initializing. */
    public static void onTitleScreen() {
        finish("title-screen");
    }

    private static void onShutdown() {
        finish("shutdown");
    }

    /** Stops sampling permanently and writes the aggregated report exactly once. */
    private static void finish(String reason) {
        if (!FINISHED.compareAndSet(false, true)) {
            return;
        }
        Thread thread = samplerThread;
        if (thread != null && thread != Thread.currentThread()) {
            thread.interrupt();
        }
        StartupSampleAggregator active = aggregator;
        if (active == null) {
            return;
        }
        active.recordMarker("sampler stop (" + reason + ")");
        writeReport(active.renderReport(reason));
    }

    private static void sampleLoop() {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(TIMEOUT_SECONDS);
        String reason = "timeout";
        while (!FINISHED.get() && System.nanoTime() < deadline) {
            try {
                StartupSampleAggregator active = aggregator;
                if (active != null) {
                    active.recordSample(Thread.getAllStackTraces());
                }
                Thread.sleep(SAMPLE_INTERVAL_MS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                reason = "interrupted";
                break;
            } catch (Throwable t) {
                LOGGER.warn("[AtmMemOpt] M31: stack sampling failed; stopping the sampler.", t);
                reason = "sampling-error";
                break;
            }
        }
        if (!FINISHED.get()) {
            finish(reason);
        }
    }

    private static void writeReport(String report) {
        try {
            Path path = FMLPaths.GAMEDIR.get().resolve("logs").resolve(REPORT_NAME);
            Files.createDirectories(path.getParent());
            Files.writeString(path, report, StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE);
            LOGGER.info("[AtmMemOpt] M31: wrote startup stack-sample report to {}", path);
        } catch (IOException | RuntimeException e) {
            LOGGER.warn("[AtmMemOpt] M31: could not write startup stack-sample report.", e);
        }
    }

    private static boolean enabled() {
        try {
            if (AtmMemOptConfig.isSpecLoaded()) {
                return AtmMemOptConfig.ENABLE_STARTUP_SAMPLER.get();
            }
        } catch (IllegalStateException ignored) {
            // Spec exists but is not populated yet - fall through to the early file read.
        }
        return AtmMemOptConfig.getEarlyBoolean("enableStartupSampler", false);
    }

    /** One-line status tail appended by /atmmemopt status. */
    public static String status() {
        StringBuilder sb = new StringBuilder(96);
        sb.append(enabled() ? "enabled" : "disabled");
        StartupSampleAggregator active = aggregator;
        if (active == null) {
            sb.append(" | last run samples=0 top=none");
        } else {
            sb.append(" | last run samples=").append(active.samples())
              .append(" top=").append(active.topFrame());
        }
        return sb.toString();
    }
}
