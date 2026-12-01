package com.atmmemopt.opt.startup;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/**
 * Module 46: per-reload cache of pre-parsed data-map files.
 *
 * <p>Units are keyed by the registry key and the data-map type instance, and are only
 * replayed when the exact {@code List<Resource>} contents (same size, same element
 * references, same order) match what was pre-parsed. Any mismatch returns {@code null}
 * and the caller runs the stock sequential {@code readData}. This is deliberately a
 * pure cache and never a filter.
 *
 * <p>Wave 30: supports per-file partial replay. A unit's {@code parsed} array may contain
 * {@code null} slots for files that must fall back to vanilla {@code readData} (e.g.
 * condition-bearing, guard-tripped, malformed, or worker-failed files) while replaying
 * all clean sibling slots in exact original order. Units with zero clean files are not
 * registered so vanilla executes the whole stack in one call.
 *
 * <p>No Minecraft types are referenced here so the identity/ordering contract can be
 * unit-tested without a game bootstrap.
 */
public final class DataMapPreparseSession {
    /**
     * Matched replay plan for a single {@code (registryKey, attachmentType)} unit.
     * Non-null slots are pre-parsed values; {@code null} slots must be executed by vanilla
     * {@code readData} at that exact position.
     */
    public static final class ReplayPlan {
        private final Object[] slots;
        private final int replayedCount;

        private ReplayPlan(Object[] slots, int replayedCount) {
            this.slots = slots;
            this.replayedCount = replayedCount;
        }

        public int size() {
            return slots.length;
        }

        public int replayedCount() {
            return replayedCount;
        }

        public int fallbackCount() {
            return slots.length - replayedCount;
        }

        public boolean isPartial() {
            return replayedCount < slots.length;
        }

        public Object slot(int index) {
            return slots[index];
        }

        /**
         * Returns a fresh mutable list of all slots. Intended for full replays
         * ({@code !isPartial()}), matching vanilla {@code readData}'s mutable list return.
         */
        public List<Object> toMutableList() {
            List<Object> copy = new ArrayList<>(slots.length);
            Collections.addAll(copy, slots);
            return copy;
        }
    }

    private static final class Unit {
        private final Object[] resources;
        private final Object[] parsed;
        private final int replayedCount;

        private Unit(Object[] resources, Object[] parsed, int replayedCount) {
            this.resources = resources;
            this.parsed = parsed;
            this.replayedCount = replayedCount;
        }
    }

    private final Map<Object, IdentityHashMap<Object, Unit>> units = new HashMap<>();

    private int hookCalls;
    private int replayedFiles;
    private int partialUnits;
    private int partialReplayedFiles;
    private int partialFallbackFiles;
    private int misses;

    public void recordHookCall() {
        hookCalls++;
    }

    public void recordReplay(int count) {
        replayedFiles += Math.max(0, count);
    }

    public void recordPartialReplay(int replayedCount, int fallbackCount) {
        partialUnits++;
        int replayed = Math.max(0, replayedCount);
        int fallback = Math.max(0, fallbackCount);
        replayedFiles += replayed;
        partialReplayedFiles += replayed;
        partialFallbackFiles += fallback;
    }

    public void recordMiss() {
        misses++;
    }

    public int hookCalls() {
        return hookCalls;
    }

    public int replayedFiles() {
        return replayedFiles;
    }

    public int partialUnits() {
        return partialUnits;
    }

    public int partialReplayedFiles() {
        return partialReplayedFiles;
    }

    public int partialFallbackFiles() {
        return partialFallbackFiles;
    }

    public int misses() {
        return misses;
    }

    /**
     * Registers a full or partial unit. {@code identityKeys} must be stable tokens for
     * the exact resource stack (in production, the shared {@code PackResources} instances),
     * not freshly-created wrappers. {@code null} elements in {@code parsed} mark per-file
     * vanilla fallback slots. Returns false (and stores nothing) when the two lists are not
     * the same size, are empty, or have zero non-null pre-parsed entries.
     */
    public boolean register(Object registryKey, Object attachmentType, List<?> identityKeys, List<?> parsed) {
        if (registryKey == null || attachmentType == null || identityKeys == null || parsed == null
                || identityKeys.isEmpty() || identityKeys.size() != parsed.size()) {
            return false;
        }
        Object[] slots = parsed.toArray();
        int replayedCount = 0;
        for (Object slot : slots) {
            if (slot != null) {
                replayedCount++;
            }
        }
        if (replayedCount == 0) {
            return false;
        }
        Unit unit = new Unit(identityKeys.toArray(), slots, replayedCount);
        units.computeIfAbsent(registryKey, ignored -> new IdentityHashMap<>()).put(attachmentType, unit);
        return true;
    }

    /**
     * Returns the replay plan (full or partial) when the caller's resource stack identity
     * tokens are identity- and order-identical to the pre-parsed unit; otherwise {@code null}.
     */
    public ReplayPlan findReplayPlan(Object registryKey, Object attachmentType, List<?> identityKeys) {
        if (registryKey == null || attachmentType == null || identityKeys == null) {
            return null;
        }
        IdentityHashMap<Object, Unit> byAttachment = units.get(registryKey);
        if (byAttachment == null) {
            return null;
        }
        Unit unit = byAttachment.get(attachmentType);
        if (unit == null || unit.resources.length != identityKeys.size()) {
            return null;
        }
        for (int i = 0; i < unit.resources.length; i++) {
            if (unit.resources[i] != identityKeys.get(i)) {
                return null;
            }
        }
        return new ReplayPlan(unit.parsed, unit.replayedCount);
    }

    /**
     * Returns a fresh mutable list of pre-parsed values only when the unit is identity- and
     * order-identical AND every file in the unit succeeded (full replay). Returns {@code null}
     * on a miss or when the unit requires partial vanilla fallback.
     */
    public List<?> findReplay(Object registryKey, Object attachmentType, List<?> identityKeys) {
        ReplayPlan plan = findReplayPlan(registryKey, attachmentType, identityKeys);
        if (plan == null || plan.isPartial()) {
            return null;
        }
        return plan.toMutableList();
    }

    /** Diagnostic: stored identity-token count for a unit, or -1 when absent. */
    public int unitIdentitySize(Object registryKey, Object attachmentType) {
        IdentityHashMap<Object, Unit> byAttachment = units.get(registryKey);
        if (byAttachment == null) {
            return -1;
        }
        Unit unit = byAttachment.get(attachmentType);
        return unit == null ? -1 : unit.resources.length;
    }

    public int unitCount() {
        int count = 0;
        for (IdentityHashMap<Object, Unit> byAttachment : units.values()) {
            count += byAttachment.size();
        }
        return count;
    }
}
