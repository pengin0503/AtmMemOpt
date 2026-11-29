package com.atmmemopt.opt.tick;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** M-10: the segment-blocked predicate is tested with a stub, without a Level instance. */
class EntityMergeOptHelperTest {

    /** A solid wall filling the whole block column at x = 0. */
    private static final EntityMergeOptHelper.BlockCollisionProbe WALL_AT_X0 =
            (x, y, z) -> x == 0;

    @Test
    void segmentCrossingWallIsBlocked() {
        assertTrue(EntityMergeOptHelper.isSegmentBlocked(
                WALL_AT_X0, -0.8D, 1.25D, 0.0D, 0.8D, 1.25D, 0.0D));
        // Reverse direction must behave the same.
        assertTrue(EntityMergeOptHelper.isSegmentBlocked(
                WALL_AT_X0, 0.8D, 1.25D, 0.0D, -0.8D, 1.25D, 0.0D));
    }

    @Test
    void segmentEntirelyOnOneSideIsNotBlocked() {
        assertFalse(EntityMergeOptHelper.isSegmentBlocked(
                WALL_AT_X0, -0.9D, 1.25D, 0.0D, -0.2D, 1.25D, 0.0D));
        assertFalse(EntityMergeOptHelper.isSegmentBlocked(
                WALL_AT_X0, 1.2D, 1.25D, 0.0D, 1.9D, 1.25D, 0.0D));
        // Diagonal segment that stays in x = -1 the whole way.
        assertFalse(EntityMergeOptHelper.isSegmentBlocked(
                WALL_AT_X0, -0.9D, 1.1D, -0.9D, -0.1D, 1.9D, -0.1D));
    }

    @Test
    void wallOnlyBetweenEndpointsCountsNotWallBehindThem() {
        assertTrue(EntityMergeOptHelper.isSegmentBlocked(
                (x, y, z) -> x == 1, -0.2D, 1.25D, 0.0D, 1.2D, 1.25D, 0.0D));
        assertFalse(EntityMergeOptHelper.isSegmentBlocked(
                (x, y, z) -> x == 2, -0.2D, 1.25D, 0.0D, 0.2D, 1.25D, 0.0D));
    }

    @Test
    void startInsideSolidBlockIsBlockedAndNullProbeIsPermissive() {
        assertTrue(EntityMergeOptHelper.isSegmentBlocked(
                WALL_AT_X0, 0.1D, 1.25D, 0.0D, 0.9D, 1.25D, 0.0D));
        assertFalse(EntityMergeOptHelper.isSegmentBlocked(
                (EntityMergeOptHelper.BlockCollisionProbe) null,
                -0.8D, 1.25D, 0.0D, 0.8D, 1.25D, 0.0D));
    }

    @Test
    void verticalSegmentDetectsSolidFloor() {
        assertTrue(EntityMergeOptHelper.isSegmentBlocked(
                (x, y, z) -> y == 0, 0.5D, 1.2D, 0.5D, 0.5D, -0.2D, 0.5D));
    }
}
