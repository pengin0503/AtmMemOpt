package com.atmmemopt.opt.startup;

import com.atmmemopt.config.AtmMemOptConfig;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.LoggerContext;
import org.apache.logging.log4j.core.config.Configuration;
import org.apache.logging.log4j.core.filter.AbstractFilter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.concurrent.atomic.LongAdder;

/**
 * Module 38b (Disk I/O & Startup): Targeted Log4j2 filter suppressing verified harmless
 * high-volume INFO/WARN spam observed in ATM10 logs (never suppresses ERROR or FATAL):
 * - potionsmaster "listResources called:" (1,400+ lines per reload)
 * - JEI AdvancedRegistration INFO spam (590+ lines)
 * - SoundEngine "Missing sound for event:" (280+ lines)
 * - ClientRecipeBook "Unknown recipe category:" (110+ lines)
 *
 * Cuts synchronous disk writes to latest.log and debug.log during startup and reload.
 */
public final class StartupLogSpamFilter extends AbstractFilter {
    private static final Logger LOGGER = LoggerFactory.getLogger("AtmMemOptLogSpamFilter");
    private static final StartupLogSpamFilter INSTANCE = new StartupLogSpamFilter();
    private static final LongAdder SUPPRESSED_COUNT = new LongAdder();

    private static volatile boolean installed;

    private StartupLogSpamFilter() {
    }

    public static synchronized boolean install() {
        if (installed) {
            return true;
        }
        if (!isConfigEnabled()) {
            return false;
        }
        try {
            LoggerContext context = LoggerContext.getContext(false);
            Configuration config = context.getConfiguration();
            config.addFilter(INSTANCE);
            context.updateLoggers();
            installed = true;
            LOGGER.info("[AtmMemOpt] M38b: Installed targeted startup/reload log-spam filter.");
            return true;
        } catch (Throwable t) {
            LOGGER.warn("[AtmMemOpt] M38b: Could not install log-spam filter; leaving logs untouched.", t);
            return false;
        }
    }

    public static synchronized void uninstall() {
        if (!installed) {
            return;
        }
        try {
            LoggerContext context = LoggerContext.getContext(false);
            Configuration config = context.getConfiguration();
            config.removeFilter(INSTANCE);
            context.updateLoggers();
        } catch (Throwable t) {
            LOGGER.warn("[AtmMemOpt] M38b: Could not remove log-spam filter.", t);
        } finally {
            installed = false;
        }
    }

    public static void refreshConfig() {
        if (isConfigEnabled()) {
            install();
        } else {
            uninstall();
        }
    }

    private static boolean isConfigEnabled() {
        if (AtmMemOptConfig.isSpecLoaded()) {
            try {
                return AtmMemOptConfig.ENABLE_IO_OPTIMIZATIONS.get()
                        && AtmMemOptConfig.ENABLE_STARTUP_LOG_SPAM_FILTER.get();
            } catch (IllegalStateException ignored) {
            }
        }
        return AtmMemOptConfig.getEarlyBoolean("enableIoOptimizations", true)
                && AtmMemOptConfig.getEarlyBoolean("enableStartupLogSpamFilter", true);
    }

    /** Pure matching predicate, exposed for unit tests. Never suppresses ERROR or FATAL. */
    public static boolean shouldSuppress(String loggerName, Level level, String message) {
        if (loggerName == null || level == null || message == null) {
            return false;
        }
        if (level.isMoreSpecificThan(Level.ERROR)) {
            return false;
        }
        if (loggerName.equals("potionsmaster") && message.startsWith("listResources called:")) {
            return true;
        }
        if (loggerName.equals("mezz.jei.library.load.registration.AdvancedRegistration")
                && level == Level.INFO) {
            return true;
        }
        if (loggerName.equals("net.minecraft.client.sounds.SoundEngine")
                && message.startsWith("Missing sound for event:")) {
            return true;
        }
        if (loggerName.equals("net.minecraft.client.ClientRecipeBook")
                && message.startsWith("Unknown recipe category:")) {
            return true;
        }
        return false;
    }

    @Override
    public Result filter(LogEvent event) {
        if (event == null) {
            return Result.NEUTRAL;
        }
        String loggerName = event.getLoggerName();
        Level level = event.getLevel();
        if (loggerName == null || level == null || level.isMoreSpecificThan(Level.ERROR)) {
            return Result.NEUTRAL;
        }
        // Fast logger-name check before formatting message.
        if (!loggerName.equals("potionsmaster")
                && !loggerName.equals("mezz.jei.library.load.registration.AdvancedRegistration")
                && !loggerName.equals("net.minecraft.client.sounds.SoundEngine")
                && !loggerName.equals("net.minecraft.client.ClientRecipeBook")) {
            return Result.NEUTRAL;
        }
        String msg;
        try {
            msg = event.getMessage() != null ? event.getMessage().getFormattedMessage() : null;
        } catch (Throwable t) {
            // A malformed Message (e.g. UnknownFormatConversionException) must not throw
            // out of a Log4j2 filter and disrupt logging: treat it as a non-match.
            return Result.NEUTRAL;
        }
        if (shouldSuppress(loggerName, level, msg)) {
            SUPPRESSED_COUNT.increment();
            return Result.DENY;
        }
        return Result.NEUTRAL;
    }

    public static boolean isInstalled() {
        return installed;
    }

    public static long getSuppressedCount() {
        return SUPPRESSED_COUNT.sum();
    }
}
