package me.mzy.tawami.simulation.physics;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RampSmoothClimbTest {
    private static final float DT = 0.0005f;
    private static final double MAX_LIFT = 0.025 + 1e-6;

    @Test
    void embeddedNodeEscapesStepInSmallBoundedIncrements() {
        VoxelSnapshot snapshot = rampSnapshot();
        SoftBodyVehicle vehicle = singleNode(0.05f, 0.45f, 0.5f, 0.05f, 0.40f, 0.5f);
        CollisionPipeline pipeline = new CollisionPipeline(snapshot, new SoftBodyCollisionManager());
        assertTrue(snapshot.isSolid(0.05, 0.45, 0.5), "test node must start embedded in the ramp");

        float previousY = vehicle.nodes.posY[0];
        int liftSteps = 0;
        for (int step = 0; step < 600; step++) {
            pipeline.solveEnvironmentCollisions(vehicle, DT);
            double deltaY = vehicle.nodes.posY[0] - previousY;
            assertTrue(deltaY >= -1e-6 && deltaY <= MAX_LIFT,
                    "single contact correction must stay tiny: " + deltaY);
            assertEquals(0.0f, vehicle.nodes.velY[0],
                    "ramp correction must not impose an upward velocity");
            if (deltaY > 1e-6) liftSteps++;
            previousY = vehicle.nodes.posY[0];
        }
        assertTrue(liftSteps > 1, "embedded extraction must be gradual, not a teleport");
        assertFalse(snapshot.isSolid(vehicle.nodes.posX[0], vehicle.nodes.posY[0], vehicle.nodes.posZ[0]),
                "embedded node must be extracted from the step");
        assertTrue(vehicle.nodes.posY[0] >= 0.5, "node should reach the slab top");
    }

    @Test
    void approachingRampClimbsWithoutImposingVelocityOrDrag() {
        VoxelSnapshot snapshot = rampSnapshot();
        SoftBodyVehicle vehicle = singleNode(1.60f, 0.01f, 0.5f, 1.60f, 0.01f, 0.5f);
        vehicle.nodes.velX[0] = -5.0f;
        CollisionPipeline pipeline = new CollisionPipeline(snapshot, new SoftBodyCollisionManager());

        float previousY = vehicle.nodes.posY[0];
        float maxY = previousY;
        int liftSteps = 0;
        for (int step = 0; step < 600; step++) {
            vehicle.nodes.prevPosX[0] = vehicle.nodes.posX[0];
            vehicle.nodes.prevPosY[0] = vehicle.nodes.posY[0];
            vehicle.nodes.prevPosZ[0] = vehicle.nodes.posZ[0];
            vehicle.nodes.velY[0] += PhysicsWorld.GRAVITY * DT;
            vehicle.nodes.posX[0] += vehicle.nodes.velX[0] * DT;
            vehicle.nodes.posY[0] += vehicle.nodes.velY[0] * DT;
            float velXBefore = vehicle.nodes.velX[0];
            float velYBefore = vehicle.nodes.velY[0];
            pipeline.solveEnvironmentCollisions(vehicle, DT);
            double deltaY = vehicle.nodes.posY[0] - previousY;
            assertTrue(deltaY <= MAX_LIFT, "ramp lift must not teleport: " + deltaY);
            if (deltaY > 1e-6) {
                assertEquals(velYBefore, vehicle.nodes.velY[0],
                        "ramp correction must not inject upward velocity");
                assertEquals(velXBefore, vehicle.nodes.velX[0],
                        "ramp correction must not apply horizontal drag");
                liftSteps++;
            }
            previousY = vehicle.nodes.posY[0];
            maxY = Math.max(maxY, previousY);
        }
        assertTrue(liftSteps > 8, "climb should be spread across many contact substeps");
        assertTrue(maxY > 0.30, "node should have climbed the ramp, maxY=" + maxY);
    }

    @Test
    void nodeLeavingRampFallsNormallyUnderGravity() {
        VoxelSnapshot snapshot = rampSnapshot();
        snapshot.cacheBlock(VoxelSnapshot.asLong(3, -1, 0), VoxelSnapshot.TYPE_FULL, null);
        SoftBodyVehicle vehicle = singleNode(3.5f, 0.6f, 0.5f, 3.5f, 0.6f, 0.5f);
        vehicle.nodes.velY[0] = -0.5f;
        CollisionPipeline pipeline = new CollisionPipeline(snapshot, new SoftBodyCollisionManager());

        for (int step = 0; step < 1200; step++) {
            vehicle.nodes.prevPosX[0] = vehicle.nodes.posX[0];
            vehicle.nodes.prevPosY[0] = vehicle.nodes.posY[0];
            vehicle.nodes.prevPosZ[0] = vehicle.nodes.posZ[0];
            vehicle.nodes.velY[0] += PhysicsWorld.GRAVITY * DT;
            vehicle.nodes.posY[0] += vehicle.nodes.velY[0] * DT;
            pipeline.solveEnvironmentCollisions(vehicle, DT);
        }
        assertEquals(0.0f, vehicle.nodes.posY[0], 0.02,
                "node outside the ramp must fall to the ground, not hover");
    }

    @Test
    void rampCellsAreMarkedForDebugOverlay() {
        VoxelSnapshot snapshot = rampSnapshot();
        List<Long> rampCells = new ArrayList<>();
        snapshot.forEachRampCell((pos, aabbs) -> rampCells.add(pos));
        assertEquals(2, rampCells.size());
        assertEquals(VoxelSnapshot.asLong(0, 0, 0), rampCells.get(0));
        assertEquals(VoxelSnapshot.asLong(1, 0, 0), rampCells.get(1));
        snapshot.cacheBlock(VoxelSnapshot.asLong(4, 0, 0), VoxelSnapshot.TYPE_COMPLEX, new float[6]);
        rampCells.clear();
        snapshot.forEachRampCell((pos, aabbs) -> rampCells.add(pos));
        assertEquals(2, rampCells.size(), "ordinary complex blocks must not be marked as ramps");
    }

    private static VoxelSnapshot rampSnapshot() {
        VoxelSnapshot snapshot = new VoxelSnapshot();
        snapshot.setStepClimbHeight(0.5);
        float[][] cells = VoxelRampGeometry.buildCells(0.5, 15.0, 1, 0);
        snapshot.cacheRampBlock(VoxelSnapshot.asLong(0, 0, 0), cells[0]);
        snapshot.cacheRampBlock(VoxelSnapshot.asLong(1, 0, 0), cells[1]);
        snapshot.cacheBlock(VoxelSnapshot.asLong(1, -1, 0), VoxelSnapshot.TYPE_FULL, null);
        return snapshot;
    }

    private static SoftBodyVehicle singleNode(float x, float y, float z,
                                              float prevX, float prevY, float prevZ) {
        SoftBodyVehicle vehicle = new SoftBodyVehicle(null);
        vehicle.nodes.count = 1;
        vehicle.nodes.mass[0] = 1.0f;
        vehicle.nodes.friction[0] = 1.0f;
        vehicle.nodes.slidingFriction[0] = 1.0f;
        vehicle.nodes.collision[0] = true;
        vehicle.nodes.posX[0] = x;
        vehicle.nodes.posY[0] = y;
        vehicle.nodes.posZ[0] = z;
        vehicle.nodes.prevPosX[0] = prevX;
        vehicle.nodes.prevPosY[0] = prevY;
        vehicle.nodes.prevPosZ[0] = prevZ;
        return vehicle;
    }
}
