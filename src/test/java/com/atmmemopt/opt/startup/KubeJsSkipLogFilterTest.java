package com.atmmemopt.opt.startup;

import org.apache.logging.log4j.Level;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class KubeJsSkipLogFilterTest {

    @Test
    void matchesOnlyTheExactKubeJsServerInfoSkipMessage() {
        assertTrue(KubeJsSkipLogFilter.matches(
                "KubeJS Server", Level.INFO, "Skipping recipe atm10:foo, conditions not met"));
        assertTrue(KubeJsSkipLogFilter.matches(
                "KubeJS Server", Level.INFO,
                "Skipping recipe bibliowoods:color/red/wood/fancy_seat_back, conditions not met"));
    }

    @Test
    void doesNotMatchOtherLoggersLevelsOrSkipReasons() {
        assertFalse(KubeJsSkipLogFilter.matches(
                "RecipeManager", Level.INFO, "Skipping recipe atm10:foo, conditions not met"));
        assertFalse(KubeJsSkipLogFilter.matches(
                "KubeJS Server", Level.WARN, "Skipping recipe atm10:foo, conditions not met"));
        assertFalse(KubeJsSkipLogFilter.matches(
                "KubeJS Server", Level.ERROR, "Skipping recipe atm10:foo, conditions not met"));
        assertFalse(KubeJsSkipLogFilter.matches(
                "KubeJS Server", Level.DEBUG, "Skipping recipe atm10:foo, conditions not met"));
        assertFalse(KubeJsSkipLogFilter.matches(
                "KubeJS Server", Level.INFO, "Skipping recipe atm10:foo, filename starts with _"));
        assertFalse(KubeJsSkipLogFilter.matches(
                "KubeJS Server", Level.INFO, "Skipping recipe atm10:foo, not a json object"));
        assertFalse(KubeJsSkipLogFilter.matches(
                "KubeJS Server", Level.INFO, "Skipping recipe atm10:foo, missing 'type' field"));
        assertFalse(KubeJsSkipLogFilter.matches(
                "KubeJS Server", Level.INFO, "Skipping recipe atm10:foo, unknown type: kubejs:shaped"));
        assertFalse(KubeJsSkipLogFilter.matches(
                "KubeJS Server", Level.INFO, "Skipping recipe atm10:foo, error parsing conditions: bad"));
        assertFalse(KubeJsSkipLogFilter.matches(
                "KubeJS Server", Level.INFO, "Skipping recipe atm10:foo, conditions not met!"));
        assertFalse(KubeJsSkipLogFilter.matches(
                "KubeJS Server", Level.INFO, "prefix Skipping recipe atm10:foo, conditions not met"));
        assertFalse(KubeJsSkipLogFilter.matches("KubeJS Server", Level.INFO, null));
    }
}
