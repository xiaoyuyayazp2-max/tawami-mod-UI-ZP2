package me.mzy.tawami.simulation.physics;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RampSmoothClimbTest {
    private static final float DT = 0.0005f;
    private static final double MAX_STEP_RISE = 6.0 * DT + 1e-6;
    private static final double MAX_STEP_ACCEL = 80.0 * DT + 1e-6;

    @Test
    void embeddedNodeEscapesStepAlongBoundedCurve() {
        VoxelSnapshot snapshot = rampSnapshot();
        SoftBodyVehicle vehicle = singleNode(0.05f, 0.45f, 0.5f, 0.05f, 0.40f, 0.5f);
        CollisionPipeline pipeline = new CollisionPipeline(snapshot, new SoftBodyCollisionManager());
        assertTrue(snapshot.isSolid(0.05, 0.45, 0.5), "test node must start embedded in the ramp");

        float previousY = vehicle.nodes.posY[0];
        float previousVelY = vehicle.nodes.velY[0];
        for (int step = 0; step < 600; step++) {
            pipeline.solveEnvironmentCollisions(vehicle, DT);
            double deltaY = vehicle.nodes.posY[0] - previousY;
            double deltaVel = vehicle.nodes.velY[0] - previousVelY;
            assertTrue(deltaY >= -1e-6 && deltaY <= MAX_STEP_RISE,
                    "lift step must stay within smooth speed bound: " + deltaY);
            assertTrue(deltaVel <= MAX_STEP_ACCEL,
                    "lift acceleration must stay bounded: " + deltaVel);
            previousY = vehicle.nodes.posY[0];
            previousVelY = vehicle.nodes.velY[0];
        }
        assertFalse(snapshot.isSolid(vehicle.nodes.posX[0], vehicle.nodes.posY[0], vehicle.nodes.posZ[0]),
                "embedded node must be extracted from the step");
        assertTrue(vehicle.nodes.posY[0] >= 0.5, "node should reach the slab top");
    }

    @Test
    void approachingRampClimbsWithoutSpuriousVelocitySpike() {
        VoxelSnapshot snapshot = rampSnapshot();
        SoftBodyVehicle vehicle = singleNode(0.90f, 0.01f, 0.5f, 0.90f, 0.01f, 0.5f);
        vehicle.nodes.velX[0] = 5.0f;
        CollisionPipeline pipeline = new CollisionPipeline(snapshot, new SoftBodyCollisionManager());

        float previousY = vehicle.nodes.posY[0];
        float previousVelY = vehicle.nodes.velY[0];
        int liftSteps = 0;
        for (int step = 0; step < 1200; step++) {
            vehicle.nodes.prevPosX[0] = vehicle.nodes.posX[0];
            vehicle.nodes.prevPosY[0] = vehicle.nodes.posY[0];
            vehicle.nodes.prevPosZ[0] = vehicle.nodes.posZ[0];
            vehicle.nodes.posX[0] += vehicle.nodes.velX[0] * DT;
            pipeline.solveEnvironmentCollisions(vehicle, DT);
            double deltaY = vehicle.nodes.posY[0] - previousY;
            double deltaVel = vehicle.nodes.velY[0] - previousVelY;
            assertTrue(deltaY <= MAX_STEP_RISE, "ramp lift must not teleport: " + deltaY);
            assertTrue(deltaVel <= MAX_STEP_ACCEL, "ramp lift must not spike acceleration: " + deltaVel);
            if (deltaY > 1e-5) liftSteps++;
            previousY = vehicle.nodes.posY[0];
            previousVelY = vehicle.nodes.velY[0];
        }
        assertTrue(liftSteps > 20, "smooth climb should span many substeps, not a single jump");
        assertFalse(snapshot.isSolid(vehicle.nodes.posX[0], vehicle.nodes.posY[0], vehicle.nodes.posZ[0]),
                "climbing node must not end up embedded");
    }

    @Test
    void rampCellsAreMarkedForDebugOverlay() {
        VoxelSnapshot snapshot = rampSnapshot();
        List<Long> rampCells = new ArrayList<>();
        snapshot.forEachRampCell((pos, aabbs) -> rampCells.add(pos));
        assertEquals(1, rampCells.size());
        assertEquals(VoxelSnapshot.asLong(0, 0, 0), rampCells.get(0));
        snapshot.cacheBlock(VoxelSnapshot.asLong(4, 0, 0), VoxelSnapshot.TYPE_COMPLEX, new float[6]);
        rampCells.clear();
        snapshot.forEachRampCell((pos, aabbs) -> rampCells.add(pos));
        assertEquals(1, rampCells.size(), "ordinary complex blocks must not be marked as ramps");
    }

    private static VoxelSnapshot rampSnapshot() {
        VoxelSnapshot snapshot = new VoxelSnapshot();
        snapshot.setStepClimbHeight(0.5);
        float[][] cells = VoxelRampGeometry.buildCells(0.5, 15.0, 1, 0);
        snapshot.cacheRampBlock(VoxelSnapshot.asLong(0, 0, 0), cells[0]);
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
