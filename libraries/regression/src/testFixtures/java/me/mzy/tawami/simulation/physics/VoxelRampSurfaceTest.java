package me.mzy.tawami.simulation.physics;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
}
