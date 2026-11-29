package com.atmmemopt.opt.startup;

import com.atmmemopt.config.AtmMemOptConfig;
import net.neoforged.fml.ModList;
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

/**
 * Module 29 extension: suppresses ONLY the plain KubeJS "Skipping recipe ..., conditions not met"
 * INFO messages emitted on the "KubeJS Server" logger. The source phrase is produced in
 * KubeJS RecipesKubeEvent#discoverRecipes and logged via ConsoleJS.SERVER.info (ScriptType
 * backs that console with a logger literally named "KubeJS Server"). Other skip reasons
 * ("filename starts with _", "not a json object", "unknown type", ...) are not matched.
 *
 * The deployed KubeJS version (2101.x for MC 1.21.1) differs from the provided 26.1.2
 * reference, so hooking a second private mixin into the same RecipesKubeEvent helper would
 * be version-specific and could conflict with the existing infoSkip mixin. A programmatic,
 * removable Log4j2 filter keyed on the observable logger + exact message is robust across
 * versions and cannot touch any other logger or message.
 */
public final class KubeJsSkipLogFilter extends AbstractFilter {
    private static final Logger LOGGER = LoggerFactory.getLogger("AtmMemOptKubeJsSkipLogFilter");
    public static final String LOGGER_NAME = "KubeJS Server";
    public static final String PREFIX = "Skipping recipe ";
    public static final String SUFFIX = ", conditions not met";

    private static final KubeJsSkipLogFilter INSTANCE = new KubeJsSkipLogFilter();
    private static volatile boolean installed;
    /** True only when install() had to create a dedicated LoggerConfig; guarded by the synchronized methods. */
    private static boolean createdLoggerConfig;

    private KubeJsSkipLogFilter() {
    }

    /**
     * Installs the filter on the exact KubeJS logger config only. Self-gates on KubeJS
     * presence and the same M29 config flag; safe to call more than once.
     */
    public static synchronized boolean install() {
        if (installed) {
            return true;
        }
        if (!enabled() || !kubeJsLoaded()) {
            return false;
        }
        Configuration configuration = null;
        LoggerContext context = null;
        try {
            context = LoggerContext.getContext(false);
            configuration = context.getConfiguration();
            LoggerConfig current = configuration.getLoggerConfig(LOGGER_NAME);
            LoggerConfig target;
            if (LOGGER_NAME.equals(current.getName())) {
                target = current;
                createdLoggerConfig = false;
            } else {
                // No dedicated config exists: create one that inherits the parent's appenders
                // and level so no other logger is affected by the filter.
                target = LoggerConfig.createLogger(
                        current.isAdditive(),
                        current.getLevel(),
                        LOGGER_NAME,
                        null,
                        current.getAppenderRefs().toArray(new AppenderRef[0]),
                        new Property[0],
                        configuration,
                        null
                );
                configuration.addLogger(LOGGER_NAME, target);
                createdLoggerConfig = true;
            }
            target.addFilter(INSTANCE);
            context.updateLoggers();
            installed = true;
            LOGGER.info("[AtmMemOpt] M29: installed targeted KubeJS skip-log filter on logger '{}'.", LOGGER_NAME);
            return true;
        } catch (Throwable t) {
            try {
                if (createdLoggerConfig && configuration != null) {
                    configuration.removeLogger(LOGGER_NAME);
                }
                if (context != null) {
                    context.updateLoggers();
                }
            } catch (Throwable cleanup) {
                LOGGER.warn("[AtmMemOpt] M29: failed to roll back KubeJS skip-log filter setup.", cleanup);
            }
            createdLoggerConfig = false;
            installed = false;
            LOGGER.warn("[AtmMemOpt] M29: could not install KubeJS skip-log filter; leaving logs untouched.", t);
            return false;
        }
    }

    /** Removes the filter and restores the logger config; no-op when not installed. */
    public static synchronized void uninstall() {
        if (!installed && !createdLoggerConfig) {
            return;
        }
        try {
            LoggerContext context = LoggerContext.getContext(false);
            Configuration configuration = context.getConfiguration();
            LoggerConfig target = configuration.getLoggerConfig(LOGGER_NAME);
            if (LOGGER_NAME.equals(target.getName())) {
                target.removeFilter(INSTANCE);
            }
            if (createdLoggerConfig) {
                configuration.removeLogger(LOGGER_NAME);
            }
            context.updateLoggers();
        } catch (Throwable t) {
            LOGGER.warn("[AtmMemOpt] M29: could not remove KubeJS skip-log filter.", t);
        } finally {
            installed = false;
            createdLoggerConfig = false;
        }
    }

    /** Re-evaluates the M29 flag after a config load/reload. */
    public static void refreshConfig() {
        if (enabled() && kubeJsLoaded()) {
            install();
        } else {
            uninstall();
        }
    }

    public static boolean isInstalled() {
        return installed;
    }

    private static boolean enabled() {
        try {
            if (AtmMemOptConfig.isSpecLoaded()) {
                return AtmMemOptConfig.ENABLE_IO_OPTIMIZATIONS.get()
                        && AtmMemOptConfig.ENABLE_KUBEJS_SKIP_LOG_OPT.get();
            }
        } catch (IllegalStateException ignored) {
            // Spec exists but is not populated yet - fall through to the early file read.
        }
        return AtmMemOptConfig.getEarlyBoolean("enableIoOptimizations", true)
                && AtmMemOptConfig.getEarlyBoolean("enableKubeJsSkipLogOpt", true);
    }

    private static boolean kubeJsLoaded() {
        ModList modList = ModList.get();
        return modList != null && modList.isLoaded("kubejs");
    }

    /** Pure matching logic, kept separate so it can be unit tested without a Log4j context. */
    static boolean matches(String loggerName, Level level, String message) {
        return LOGGER_NAME.equals(loggerName)
                && Level.INFO.equals(level)
                && message != null
                && message.startsWith(PREFIX)
                && message.endsWith(SUFFIX);
    }

    @Override
    public Result filter(LogEvent event) {
        if (event == null) {
            return Result.NEUTRAL;
        }
        // Fast reject on level and logger name BEFORE formatting the Log4j2 message.
        if (!Level.INFO.equals(event.getLevel()) || !LOGGER_NAME.equals(event.getLoggerName())) {
            return Result.NEUTRAL;
        }
        String message;
        try {
            message = event.getMessage() == null ? null : event.getMessage().getFormattedMessage();
        } catch (Throwable t) {
            // Same guard as StartupLogSpamFilter: a malformed Message must never throw
            // out of a Log4j2 filter and disrupt logging. Treat it as a non-match.
            return Result.NEUTRAL;
        }
        if (message == null || !message.startsWith(PREFIX) || !message.endsWith(SUFFIX)) {
            return Result.NEUTRAL;
        }
        KubeJsSkipLogHelper.recordSuppressedConditions();
        return Result.DENY;
    }
}
