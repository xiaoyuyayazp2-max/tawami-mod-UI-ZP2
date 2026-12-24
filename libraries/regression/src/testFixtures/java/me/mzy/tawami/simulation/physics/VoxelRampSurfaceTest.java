package me.mzy.tawami.simulation.physics;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VoxelRampSurfaceTest {

    @Test
    void surfaceTopFollowsSteppedRampAndLowerFullBlock() {
        VoxelSnapshot snapshot = new VoxelSnapshot();
        float[] aabbs = new float[8 * 6];
        for (int i = 0; i < 8; i++) {
            double t0 = (double) i / 8.0;
            double t1 = (double) (i + 1) / 8.0;
            aabbs[i * 6] = (float) t0;
            aabbs[i * 6 + 1] = 0.0f;
            aabbs[i * 6 + 2] = 0.0f;
            aabbs[i * 6 + 3] = (float) t1;
            aabbs[i * 6 + 4] = (float) (0.5 * (1.0 - t0));
            aabbs[i * 6 + 5] = 1.0f;
        }
        snapshot.cacheBlock(VoxelSnapshot.asLong(0, 0, 0), VoxelSnapshot.TYPE_COMPLEX, aabbs);
        snapshot.cacheBlock(VoxelSnapshot.asLong(1, -1, 0), VoxelSnapshot.TYPE_FULL, null);

        assertEquals(0.5, snapshot.surfaceTop(0.05, 0.5, -0.1, 0.6), 1e-4);
        assertEquals(0.375, snapshot.surfaceTop(0.30, 0.5, -0.1, 0.6), 1e-4);
        assertEquals(0.0625, snapshot.surfaceTop(0.95, 0.5, -0.1, 0.6), 1e-4);
        assertEquals(0.0, snapshot.surfaceTop(1.5, 0.5, -0.1, 0.6), 1e-4);
        assertTrue(Double.isNaN(snapshot.surfaceTop(5.5, 5.5, -0.1, 0.6)));

        assertTrue(snapshot.isSolid(0.05, 0.4, 0.5));
        assertFalse(snapshot.isSolid(0.95, 0.2, 0.5));
    }

    @Test
    void smallerAngleGivesGentlerLongerRamp() {
        double run15 = VoxelRampGeometry.horizontalRun(0.5, 15.0);
        double run35 = VoxelRampGeometry.horizontalRun(0.5, 35.0);
        double run5 = VoxelRampGeometry.horizontalRun(0.5, 5.0);
        assertEquals(0.5 / Math.tan(Math.toRadians(15.0)), run15, 1e-6);
        assertTrue(run35 < run15);
        assertTrue(run15 < run5);
        assertTrue(run5 > 5.0 && run5 <= VoxelRampGeometry.MAX_RUN_CELLS);

        float[][] gentle = VoxelRampGeometry.buildCells(0.5, 15.0, 1, 0);
        assertNotNull(gentle[0]);
        assertNotNull(gentle[1]);
        assertNull(gentle[2]);

        float[][] steep = VoxelRampGeometry.buildCells(0.5, 35.0, 1, 0);
        assertNotNull(steep[0]);
        assertNull(steep[1]);
    }

    @Test
    void steppedRampDescendsAcrossCellsWithinClimbLimit() {
        float[][] cells = VoxelRampGeometry.buildCells(0.5, 15.0, 1, 0);
        VoxelSnapshot snapshot = new VoxelSnapshot();
        snapshot.setStepClimbHeight(0.5);
        for (int k = 0; k < cells.length && cells[k] != null; k++) {
            snapshot.cacheBlock(VoxelSnapshot.asLong(k, 0, 0), VoxelSnapshot.TYPE_COMPLEX, cells[k]);
            float[] aabbs = cells[k];
            float prevTop = Float.NaN;
            for (int i = 0; i < aabbs.length; i += 6) {
                float top = aabbs[i + 4];
                if (!Float.isNaN(prevTop)) {
                    assertTrue(prevTop - top <= snapshot.stepClimbHeight() + 1e-5,
                            "step height exceeds configured climb limit");
                }
                prevTop = top;
            }
        }
        assertEquals(0.5, snapshot.surfaceTop(0.05, 0.5, -0.1, 0.6), 1e-4);
        double middle = snapshot.surfaceTop(1.05, 0.5, -0.1, 0.6);
        assertTrue(middle > 0.0 && middle < 0.35, "ramp should continue descending into next cell");
        assertTrue(Double.isNaN(snapshot.surfaceTop(2.5, 0.5, -0.1, 0.6)));
        assertTrue(snapshot.canWriteRamp(VoxelSnapshot.asLong(9, 0, 0)));
        snapshot.cacheBlock(VoxelSnapshot.asLong(9, 0, 0), VoxelSnapshot.TYPE_AIR, null);
        assertTrue(snapshot.canWriteRamp(VoxelSnapshot.asLong(9, 0, 0)));
        snapshot.cacheBlock(VoxelSnapshot.asLong(9, 0, 0), VoxelSnapshot.TYPE_FULL, null);
        assertFalse(snapshot.canWriteRamp(VoxelSnapshot.asLong(9, 0, 0)));
    }
}
