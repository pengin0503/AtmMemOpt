package com.atmmemopt.opt.startup;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Module 46: the replay cache must be identity-, order- and size-exact. */
class DataMapPreparseSessionTest {

    @Test
    void replaysInExactOrderAndPreservesConditionGatedValues() {
        DataMapPreparseSession session = new DataMapPreparseSession();
        List<Object> resources = new ArrayList<>(List.of(new Object(), new Object(), new Object()));
        List<Optional<String>> parsed = List.of(
                Optional.of("first"), Optional.empty(), Optional.of("third"));
        assertTrue(session.register("registry", "attachment", resources, parsed));

        List<?> replay = session.findReplay("registry", "attachment", resources);
        assertEquals(parsed, replay, "values and condition skips must be replayed unchanged");
        assertSame(parsed.get(0), replay.get(0));
    }

    @Test
    void differentResourceIdentityOrderOrSizeNeverReplays() {
        DataMapPreparseSession session = new DataMapPreparseSession();
        Object a = new Object();
        Object b = new Object();
        List<Object> resources = new ArrayList<>(List.of(a, b));
        assertTrue(session.register("registry", "attachment", resources, List.of("a", "b")));

        // Same size/order but a different resource instance: must not replay.
        assertNull(session.findReplay("registry", "attachment", List.of(a, new Object())));
        // Same instances but wrong order: must not replay.
        assertNull(session.findReplay("registry", "attachment", List.of(b, a)));
        // Same instances but different size: must not replay.
        assertNull(session.findReplay("registry", "attachment", List.of(a)));
        // Different registry/attachment: must not replay.
        assertNull(session.findReplay("other-registry", "attachment", resources));
        assertNull(session.findReplay("registry", "other-attachment", resources));
    }

    @Test
    void registrationRejectsMismatchedOrNullInputs() {
        DataMapPreparseSession session = new DataMapPreparseSession();
        assertFalse(session.register("registry", "attachment", List.of("r1", "r2"), List.of("v1")));
        assertFalse(session.register(null, "attachment", List.of(), List.of()));
        assertFalse(session.register("registry", null, List.of(), List.of()));
        assertEquals(0, session.unitCount());
    }

    @Test
    void multipleRegistriesKeepIndependentUnits() {
        DataMapPreparseSession session = new DataMapPreparseSession();
        List<Object> resources = List.of(new Object());
        assertTrue(session.register("r1", "a", resources, List.of("one")));
        assertTrue(session.register("r2", "a", resources, List.of("two")));
        assertEquals(2, session.unitCount());
        assertEquals(List.of("one"), session.findReplay("r1", "a", resources));
        assertEquals(List.of("two"), session.findReplay("r2", "a", resources));
    }

    @Test
    void findReplayReturnsFreshMutableListMatchingVanillaReadData() {
        DataMapPreparseSession session = new DataMapPreparseSession();
        List<Object> resources = List.of(new Object());
        assertTrue(session.register("r1", "a", resources, List.of("one")));

        @SuppressWarnings("unchecked")
        List<Object> first = (List<Object>) session.findReplay("r1", "a", resources);
        first.add("mutated");
        assertEquals(List.of("one", "mutated"), first);

        List<?> second = session.findReplay("r1", "a", resources);
        assertEquals(List.of("one"), second,
                "mutating a replayed list must not corrupt the cached unit");
    }

    @Test
    void partialUnitRegistersWithNullFallbackSlotsAndMatchesIdentity() {
        DataMapPreparseSession session = new DataMapPreparseSession();
        Object r0 = new Object();
        Object r1 = new Object();
        Object r2 = new Object();
        List<Object> resources = List.of(r0, r1, r2);
        List<Object> parsed = new ArrayList<>();
        parsed.add("clean-0");
        parsed.add(null);
        parsed.add("clean-2");

        assertTrue(session.register("reg", "att", resources, parsed));
        assertNull(session.findReplay("reg", "att", resources),
                "full-only findReplay must return null for partial units");

        DataMapPreparseSession.ReplayPlan plan = session.findReplayPlan("reg", "att", resources);
        assertTrue(plan != null && plan.isPartial());
        assertEquals(3, plan.size());
        assertEquals(2, plan.replayedCount());
        assertEquals(1, plan.fallbackCount());
        assertEquals("clean-0", plan.slot(0));
        assertNull(plan.slot(1));
        assertEquals("clean-2", plan.slot(2));

        // Wrong order or different identity must still return null.
        assertNull(session.findReplayPlan("reg", "att", List.of(r0, r2, r1)));
        assertNull(session.findReplayPlan("reg", "att", List.of(r0, new Object(), r2)));
    }

    @Test
    void allNullOrEmptyUnitIsNotRegistered() {
        DataMapPreparseSession session = new DataMapPreparseSession();
        List<Object> allNull = new ArrayList<>();
        allNull.add(null);
        allNull.add(null);
        assertFalse(session.register("reg", "att", List.of(new Object(), new Object()), allNull),
                "unit with zero clean files must not be registered");
        assertFalse(session.register("reg", "att", List.of(), List.of()),
                "empty unit must not be registered");
        assertEquals(0, session.unitCount());
    }
}
