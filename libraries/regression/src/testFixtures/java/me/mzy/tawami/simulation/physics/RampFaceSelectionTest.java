package me.mzy.tawami.simulation.physics;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RampFaceSelectionTest {

    @Test
    void selectsOnlyFacesClosestToVehicle() {
        int all = VoxelRampGeometry.ALL_DIRS;
        // Vehicle approaching from +X: only the +X face gets a ramp.
        assertEquals(VoxelRampGeometry.DIR_PX,
                VoxelRampGeometry.selectDirections(3.0, 0.0, all));
        // Vehicle approaching diagonally from +X/+Z: two adjacent faces.
        assertEquals(VoxelRampGeometry.DIR_PX | VoxelRampGeometry.DIR_PZ,
                VoxelRampGeometry.selectDirections(3.0, 3.0, all));
        // Skewed toward +X: fall back to a single face, no crossed slopes.
        assertEquals(VoxelRampGeometry.DIR_PX,
                VoxelRampGeometry.selectDirections(3.0, 1.0, all));
        // Never select an ineligible direction.
        assertEquals(VoxelRampGeometry.DIR_NZ,
                VoxelRampGeometry.selectDirections(3.0, 3.0, VoxelRampGeometry.DIR_NZ));
        // Vehicle directly above the slab: one stable face, never four.
        assertEquals(1, Integer.bitCount(VoxelRampGeometry.selectDirections(0.0, 0.0, all)));
    }

    @Test
    void singleFaceRampKeepsOriginalMonotonicProfile() {
        float[] aabbs = VoxelRampGeometry.buildOwnCell(0.5, 15.0, VoxelRampGeometry.DIR_PX);
        assertNotNull(aabbs);
        assertTrue(aabbs.length / 6 >= 8, "single face should be finely stepped");
        double run = VoxelRampGeometry.horizontalRun(0.5, 15.0);
        float prevTop = Float.NaN;
        for (int i = 0; i < aabbs.length; i += 6) {
            assertEquals(0.0f, aabbs[i + 2], 1e-6);
            assertEquals(1.0f, aabbs[i + 5], 1e-6);
            float top = aabbs[i + 4];
            if (!Float.isNaN(prevTop)) assertTrue(prevTop > top);
            prevTop = top;
        }
        assertEquals(0.5, VoxelRampGeometry.surfaceHeightAt(aabbs, 0.05, 0.5), 1e-3);
        assertTrue(VoxelRampGeometry.surfaceHeightAt(aabbs, 0.95, 0.5)
                < 0.5 * (1.0 - 0.5 / run) + 0.02);
    }

    @Test
    void twoAdjacentFacesFormConflictFreeCornerWithSolidBack() {
        int mask = VoxelRampGeometry.DIR_PX | VoxelRampGeometry.DIR_PZ;
        float[] corner = VoxelRampGeometry.buildOwnCell(0.5, 15.0, mask);
        assertNotNull(corner);
        assertEquals(64, corner.length / 6);

        // No overlapping AABBs, and every cell is a distinct 1/8 x 1/8 footprint.
        boolean[][] seen = new boolean[8][8];
        for (int i = 0; i < corner.length; i += 6) {
            int ix = (int) Math.round(corner[i] * 8.0);
            int iz = (int) Math.round(corner[i + 2] * 8.0);
            assertTrue(ix >= 0 && ix < 8 && iz >= 0 && iz < 8 && !seen[ix][iz]);
            seen[ix][iz] = true;
        }

        double run = VoxelRampGeometry.horizontalRun(0.5, 15.0);
        // Unselected back corner stays at full slab height (solid collision volume).
        assertEquals(0.5, VoxelRampGeometry.surfaceHeightAt(corner, 0.06, 0.06), 0.02);
        // Along either selected face the height matches the 1-D ramp profile,
        // so extension cells join seamlessly.
        float[] singleX = VoxelRampGeometry.buildOwnCell(0.5, 15.0, VoxelRampGeometry.DIR_PX);
        float[] singleZ = VoxelRampGeometry.buildOwnCell(0.5, 15.0, VoxelRampGeometry.DIR_PZ);
        for (double t : new double[]{0.06, 0.31, 0.56, 0.81, 0.94}) {
            assertEquals(VoxelRampGeometry.surfaceHeightAt(singleX, t, 0.06),
                    VoxelRampGeometry.surfaceHeightAt(corner, t, 0.06), 0.02);
            assertEquals(VoxelRampGeometry.surfaceHeightAt(singleZ, 0.06, t),
                    VoxelRampGeometry.surfaceHeightAt(corner, 0.06, t), 0.02);
        }
        // Near the vehicle-facing corner both profiles agree (h = rise * (1 - 1/run)).
        double nearCorner = 0.5 * (1.0 - 1.0 / run);
        assertEquals(nearCorner, VoxelRampGeometry.surfaceHeightAt(corner, 0.94, 0.94), 0.02);
    }
}
