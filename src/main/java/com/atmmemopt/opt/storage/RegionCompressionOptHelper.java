package com.atmmemopt.opt.storage;

import com.atmmemopt.config.AtmMemOptConfig;
import net.minecraft.world.level.chunk.storage.RegionFileVersion;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Locale;

/**
 * Module 38a (Storage / Chunk I/O): Configures Minecraft 1.21.1's native {@link RegionFileVersion}
 * for chunk region (.mca) writes.
 *
 * Vanilla defaults to {@code deflate} (ZLIB level 6), which is CPU-heavy on chunk save/load.
 * Native {@code lz4} (RegionFileVersion.VERSION_LZ4, built into MC 1.21.1) is 5-10x faster
 * for chunk compression/decompression while remaining 100% readable by vanilla MC 1.21.1
 * (region headers store the compression version per chunk).
 */
public final class RegionCompressionOptHelper {
    private static final Logger LOGGER = LoggerFactory.getLogger("AtmMemOptRegionCompression");

    private static volatile String activeMode = "vanilla";
    private static volatile boolean applied = false;

    private RegionCompressionOptHelper() {
    }

    public static String normalizeMode(String raw) {
        if (raw == null || raw.isBlank()) {
            return "lz4";
        }
        String lower = raw.trim().toLowerCase(Locale.ROOT);
        return switch (lower) {
            case "lz4", "deflate", "none" -> lower;
            default -> "deflate";
        };
    }

    public static void applyConfiguredMode() {
        boolean ioEnabled;
        boolean enabled;
        String rawMode;
        if (AtmMemOptConfig.isSpecLoaded()) {
            try {
                ioEnabled = AtmMemOptConfig.ENABLE_IO_OPTIMIZATIONS.get();
                enabled = AtmMemOptConfig.ENABLE_REGION_COMPRESSION_OPT.get();
                rawMode = AtmMemOptConfig.REGION_COMPRESSION_MODE.get();
            } catch (IllegalStateException ignored) {
                ioEnabled = AtmMemOptConfig.getEarlyBoolean("enableIoOptimizations", true);
                enabled = AtmMemOptConfig.getEarlyBoolean("enableRegionCompressionOpt", true);
                rawMode = AtmMemOptConfig.getEarlyString("regionCompressionMode", "lz4");
            }
        } else {
            ioEnabled = AtmMemOptConfig.getEarlyBoolean("enableIoOptimizations", true);
            enabled = AtmMemOptConfig.getEarlyBoolean("enableRegionCompressionOpt", true);
            rawMode = AtmMemOptConfig.getEarlyString("regionCompressionMode", "lz4");
        }

        if (!ioEnabled || !enabled) {
            activeMode = "vanilla";
            applied = false;
            return;
        }

        String mode = normalizeMode(rawMode);
        try {
            RegionFileVersion.configure(mode);
            activeMode = mode;
            applied = true;
            LOGGER.info("[AtmMemOpt] M38a: Configured RegionFileVersion compression mode to '{}'.", mode);
        } catch (Throwable t) {
            LOGGER.warn("[AtmMemOpt] M38a: Failed to configure RegionFileVersion '{}'; keeping vanilla default.", mode, t);
            activeMode = "vanilla";
            applied = false;
        }
    }

    public static String getActiveMode() {
        return activeMode;
    }

    public static boolean isApplied() {
        return applied;
    }
}
