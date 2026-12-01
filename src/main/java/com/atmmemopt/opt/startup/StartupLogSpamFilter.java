package com.atmmemopt.opt.startup;

import com.atmmemopt.config.AtmMemOptConfig;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.LoggerContext;
import org.apache.logging.log4j.core.config.AppenderRef;
import org.apache.logging.log4j.core.config.Configuration;
import org.apache.logging.log4j.core.config.LoggerConfig;
import org.apache.logging.log4j.core.config.Property;
import org.apache.logging.log4j.core.filter.AbstractFilter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.LongAdder;

/**
 * Module 38b (Disk I/O & Startup): Targeted Log4j2 filter suppressing verified harmless
 * high-volume INFO/WARN spam observed in ATM10 logs (never suppresses ERROR or FATAL):
 * - potionsmaster "listResources called:" (1,400+ lines per reload)
 * - JEI AdvancedRegistration registration/decorator INFO (590+ lines)
 * - SoundEngine "Missing sound for event:" (280+ lines)
 * - ClientRecipeBook "Unknown recipe category:" (110+ lines)
 *
 * M-09: the filter is attached only to the four target LoggerConfigs (the M29 approach),
 * not to the whole Configuration. It keeps references to the exact Configuration and
 * LoggerConfigs it modified so uninstall() cannot strand the filter after a reconfigure.
 */
public final class StartupLogSpamFilter extends AbstractFilter {
    private static final Logger LOGGER = LoggerFactory.getLogger("AtmMemOptLogSpamFilter");
    private static final StartupLogSpamFilter INSTANCE = new StartupLogSpamFilter();
    private static final LongAdder SUPPRESSED_COUNT = new LongAdder();

    public static final String LOGGER_POTIONSMASTER = "potionsmaster";
    public static final String LOGGER_JEI_ADVANCED_REGISTRATION =
            "mezz.jei.library.load.registration.AdvancedRegistration";
    public static final String LOGGER_SOUND_ENGINE = "net.minecraft.client.sounds.SoundEngine";
    public static final String LOGGER_CLIENT_RECIPE_BOOK = "net.minecraft.client.ClientRecipeBook";
    /** Only these JEI INFO messages were spam; other INFO from that logger must pass. */
    public static final String[] JEI_SUPPRESSED_PREFIXES = {
            "Added recipe category decorator:",
            "Added typed recipe manager plugin:",
            "Added recipe manager plugin:"
    };

    private static final String[] TARGET_LOGGERS = {
            LOGGER_POTIONSMASTER, LOGGER_JEI_ADVANCED_REGISTRATION,
            LOGGER_SOUND_ENGINE, LOGGER_CLIENT_RECIPE_BOOK
    };

    private static volatile boolean installed;
    /** Guarded by the synchronized install()/uninstall() methods. */
    private static final List<LoggerConfig> ATTACHED = new ArrayList<>();
    private static final List<String> CREATED_LOGGERS = new ArrayList<>();
    private static volatile Configuration installedConfiguration;
    private static volatile LoggerContext installedContext;

    private StartupLogSpamFilter() {
    }

    public static synchronized boolean install() {
        if (installed) {
            return true;
        }
        if (!isConfigEnabled()) {
            return false;
        }
        LoggerContext context;
        Configuration configuration;
        try {
            context = LoggerContext.getContext(false);
            configuration = context.getConfiguration();
        } catch (Throwable t) {
            LOGGER.warn("[AtmMemOpt] M38b: Could not install log-spam filter; leaving logs untouched.", t);
            return false;
        }
        return installInto(context, configuration);
    }

    /** Package-private seam for testing install and mid-loop rollback against a controlled Configuration. */
    static synchronized boolean installInto(LoggerContext context, Configuration configuration) {
        if (installed) {
            return true;
        }
        List<LoggerConfig> attached = new ArrayList<>();
        List<String> created = new ArrayList<>();
        try {
            for (String name : TARGET_LOGGERS) {
                LoggerConfig current = configuration.getLoggerConfig(name);
                LoggerConfig target;
                if (name.equals(current.getName())) {
                    target = current;
                } else {
                    // Dedicated config inherits appenders/level, so only this logger is filtered.
                    target = LoggerConfig.createLogger(
                            current.isAdditive(),
                            current.getLevel(),
                            name,
                            null,
                            current.getAppenderRefs().toArray(new AppenderRef[0]),
                            new Property[0],
                            configuration,
                            null
                    );
                    configuration.addLogger(name, target);
                    created.add(name);
                }
                target.addFilter(INSTANCE);
                attached.add(target);
            }
            installedConfiguration = configuration;
            installedContext = context;
            ATTACHED.clear();
            ATTACHED.addAll(attached);
            CREATED_LOGGERS.clear();
            CREATED_LOGGERS.addAll(created);
            if (context != null) {
                context.updateLoggers();
            }
            installed = true;
            LOGGER.info("[AtmMemOpt] M38b: Installed targeted startup/reload log-spam filter on {} logger configs.",
                    attached.size());
            return true;
        } catch (Throwable t) {
            for (LoggerConfig target : attached) {
                try {
                    target.removeFilter(INSTANCE);
                } catch (Throwable ignored) {
                    // best-effort rollback
                }
            }
            if (configuration != null) {
                for (String name : created) {
                    try {
                        configuration.removeLogger(name);
                    } catch (Throwable ignored) {
                        // best-effort rollback
                    }
                }
            }
            try {
                if (context != null) {
                    context.updateLoggers();
                }
            } catch (Throwable ignored) {
                // best-effort rollback
            }
            ATTACHED.clear();
            CREATED_LOGGERS.clear();
            installedConfiguration = null;
            installedContext = null;
            installed = false;
            LOGGER.warn("[AtmMemOpt] M38b: Could not install log-spam filter; leaving logs untouched.", t);
            return false;
        }
    }

    public static synchronized void uninstall() {
        if (!installed) {
            return;
        }
        Configuration configuration = installedConfiguration;
        LoggerContext context = installedContext;
        try {
            // Remove from the exact configs we added to; never re-fetch the current config.
            for (LoggerConfig target : ATTACHED) {
                target.removeFilter(INSTANCE);
            }
            if (configuration != null) {
                for (String name : CREATED_LOGGERS) {
                    configuration.removeLogger(name);
                }
            }
            if (context != null) {
                context.updateLoggers();
            }
        } catch (Throwable t) {
            LOGGER.warn("[AtmMemOpt] M38b: Could not remove log-spam filter.", t);
        } finally {
            ATTACHED.clear();
            CREATED_LOGGERS.clear();
            installedConfiguration = null;
            installedContext = null;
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
        if (loggerName.equals(LOGGER_POTIONSMASTER) && message.startsWith("listResources called:")) {
            return true;
        }
        if (loggerName.equals(LOGGER_JEI_ADVANCED_REGISTRATION)
                && level == Level.INFO && isJeiRegistrationSpam(message)) {
            return true;
        }
        if (loggerName.equals(LOGGER_SOUND_ENGINE)
                && message.startsWith("Missing sound for event:")) {
            return true;
        }
        if (loggerName.equals(LOGGER_CLIENT_RECIPE_BOOK)
                && message.startsWith("Unknown recipe category:")) {
            return true;
        }
        return false;
    }

    /** Exactly the JEI AdvancedRegistration INFO prefixes observed in ATM10 startup logs. */
    public static boolean isJeiRegistrationSpam(String message) {
        if (message == null) {
            return false;
        }
        for (String prefix : JEI_SUPPRESSED_PREFIXES) {
            if (message.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    @Override
    public Result filter(LogEvent event) {
        if (event == null) {
            return Result.NEUTRAL;
        }
        // The filter is only attached to the four target LoggerConfigs, so there is no
        // global 4-name check here. Level/message matching is unchanged.
        Level level = event.getLevel();
        if (level == null || level.isMoreSpecificThan(Level.ERROR)) {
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
        if (shouldSuppress(event.getLoggerName(), level, msg)) {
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
