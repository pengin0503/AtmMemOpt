package com.atmmemopt.opt.startup;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * M-04: reproduces the deferred-TOOLTIPS loss at helper level: the construction-time
 * snapshot is taken, {@code add()} calls arrive afterwards, and the built storage is
 * installed from the merged source. No JEI runtime is needed for the merge itself.
 */
class JeiFilterOptHelperDeferredMergeTest {

    @Test
    void deferredBuildIncludesEntriesAddedAfterSnapshot() {
        Object snapshotInfo = new Object();
        Object addedInfo = new Object();
        List<Object> snapshot = new ArrayList<>(List.of(snapshotInfo));
        List<Object> pendingFromAddCalls = new ArrayList<>();
        pendingFromAddCalls.add(addedInfo);
        // Same info added again: identity dedupe must not duplicate it in the built storage.
        pendingFromAddCalls.add(snapshotInfo);

        List<Object> builtSource = JeiFilterOptHelper.mergeDeferredSnapshot(snapshot, pendingFromAddCalls);

        assertEquals(2, builtSource.size());
        assertSame(snapshotInfo, builtSource.get(0));
        assertSame(addedInfo, builtSource.get(1), "post-snapshot add() must survive the deferred build");
        assertNotSame(snapshot, builtSource);
    }

    @Test
    void mergeDeduplicatesByIdentityNotByEquals() {
        String snapshotInfo = new String("same-text");
        String equalButDistinct = new String("same-text");
        String addedInfo = new String("other-text");
        List<Object> snapshot = new ArrayList<>(List.of(snapshotInfo));
        List<Object> pending = new ArrayList<>(List.of(equalButDistinct, addedInfo));

        List<Object> builtSource = JeiFilterOptHelper.mergeDeferredSnapshot(snapshot, pending);

        assertEquals(3, builtSource.size());
        assertSame(snapshotInfo, builtSource.get(0));
        assertSame(equalButDistinct, builtSource.get(1));
        assertSame(addedInfo, builtSource.get(2));
        assertTrue(builtSource.contains(snapshotInfo));
    }

    @Test
    void mergeWithNoPendingAddsKeepsSnapshotOrder() {
        Object first = new Object();
        Object second = new Object();
        List<Object> snapshot = new ArrayList<>(List.of(first, second));

        List<Object> builtSource = JeiFilterOptHelper.mergeDeferredSnapshot(snapshot, null);

        assertEquals(List.of(first, second), builtSource);
        assertSame(first, builtSource.get(0));
        assertSame(second, builtSource.get(1));
    }
}
