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
 * <p>No Minecraft types are referenced here so the identity/ordering contract can be
 * unit-tested without a game bootstrap.
 */
public final class DataMapPreparseSession {
    private static final class Unit {
        private final Object[] resources;
        private final List<?> parsed;

        private Unit(Object[] resources, List<?> parsed) {
            this.resources = resources;
            this.parsed = parsed;
        }
    }

    private final Map<Object, IdentityHashMap<Object, Unit>> units = new HashMap<>();

    private int hookCalls;
    private int replayedFiles;
    private int misses;

    public void recordHookCall() {
        hookCalls++;
    }

    public void recordReplay(int count) {
        replayedFiles += Math.max(0, count);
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

    public int misses() {
        return misses;
    }

    /**
     * Registers a fully successful unit. {@code identityKeys} must be stable tokens for
     * the exact resource stack (in production, the shared {@code PackResources} instances),
     * not freshly-created wrappers. Returns false (and stores nothing) when the two lists
     * are not the same size, which would make replay ambiguous.
     */
    public boolean register(Object registryKey, Object attachmentType, List<?> identityKeys, List<?> parsed) {
        if (registryKey == null || attachmentType == null || identityKeys == null || parsed == null
                || identityKeys.size() != parsed.size()) {
            return false;
        }
        // Null-tolerant copy: List.copyOf would throw on a null element, and a buggy
        // codec can legitimately decode to null. A null value is stored, never trusted
        // for replay without the caller's error checks.
        Unit unit = new Unit(identityKeys.toArray(),
                Collections.unmodifiableList(new ArrayList<>(parsed)));
        units.computeIfAbsent(registryKey, ignored -> new IdentityHashMap<>()).put(attachmentType, unit);
        return true;
    }

    /**
     * Returns the ordered pre-parsed list only when the caller's resource stack identity
     * tokens are identity- and order-identical to the unit that was pre-parsed; otherwise null.
     */
    public List<?> findReplay(Object registryKey, Object attachmentType, List<?> identityKeys) {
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
        return new ArrayList<>(unit.parsed);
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
