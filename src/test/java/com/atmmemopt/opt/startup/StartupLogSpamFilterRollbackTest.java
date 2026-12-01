package com.atmmemopt.opt.startup;

import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.core.config.DefaultConfiguration;
import org.apache.logging.log4j.core.config.LoggerConfig;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Regression test for Wave 34 F-03: StartupLogSpamFilter.install() must roll back
 * using the local attached/created lists when a mid-loop failure occurs.
 */
class StartupLogSpamFilterRollbackTest {

    @AfterEach
    void tearDown() {
        StartupLogSpamFilter.uninstall();
    }

    @Test
    void midLoopFailureRollsBackAttachedAndCreatedLoggers() {
        DefaultConfiguration config = new DefaultConfiguration() {
            @Override
            public LoggerConfig getLoggerConfig(String name) {
                if (StartupLogSpamFilter.LOGGER_SOUND_ENGINE.equals(name)) {
                    throw new RuntimeException("simulated mid-loop Log4j2 failure");
                }
                return super.getLoggerConfig(name);
            }
        };

        // Pre-create the 1st target logger so install attaches directly to it;
        // the 2nd target logger will be newly created by installInto before the 3rd throws.
        LoggerConfig existingFirst = new LoggerConfig(
                StartupLogSpamFilter.LOGGER_POTIONSMASTER, Level.INFO, true);
        config.addLogger(StartupLogSpamFilter.LOGGER_POTIONSMASTER, existingFirst);

        boolean installed = StartupLogSpamFilter.installInto(null, config);

        assertFalse(installed, "installInto must return false on mid-loop failure");
        assertFalse(StartupLogSpamFilter.isInstalled(), "filter must not be marked installed");
        assertNull(existingFirst.getFilter(),
                "pre-existing logger attached before failure must have filter removed on rollback");
        assertFalse(config.getLoggers().containsKey(StartupLogSpamFilter.LOGGER_JEI_ADVANCED_REGISTRATION),
                "logger created before failure must be removed from configuration on rollback");
    }
}
