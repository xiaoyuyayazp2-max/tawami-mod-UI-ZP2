package me.mzy.tawami.minecraft.client.physics;

import me.mzy.tawami.simulation.physics.SoftBodyVehicle;
import me.mzy.tawami.simulation.physics.VoxelSnapshot;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.shape.VoxelShape;
import net.minecraft.world.World;

import java.util.ArrayList;
import java.util.List;

/**
 * Reads Minecraft collision shapes into the physics world's reusable voxel snapshot.
 *
 * <p>Vehicle-only invisible ramps: a ground-level half slab / bottom stair block
 * adjacent to a solid block one level lower gets a stepped ramp in its place.
 * Only this sampler feeds the vehicle physics, so players, block physics and
 * the rendered world keep seeing the original vanilla blocks.
 */
public final class MinecraftVoxelSampler implements SoftBodyVehicle.VoxelBlockSampler {
    private static final int RAMP_SEGMENTS = 8;
    private static final double EPS = 0.01;
    private static final double STEP_MIN_HEIGHT = 0.40;
    private static final double STEP_MAX_HEIGHT = 0.55;
    private static final double MIN_STEP_FOOTPRINT = 0.45;
    private static final int[][] DIRECTIONS = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};

    private World world;
    private VoxelSnapshot snapshot;
    private BlockPos.Mutable mutablePos;

    public void capture(World world, SoftBodyVehicle vehicle, VoxelSnapshot snapshot,
                        BlockPos.Mutable mutablePos, double dt) {
        this.world = world;
        this.snapshot = snapshot;
        this.mutablePos = mutablePos;
        try {
            vehicle.scanVoxelSnapshot(dt, this);
        } finally {
            this.world = null;
            this.snapshot = null;
            this.mutablePos = null;
        }
    }

    @Override
    public void sampleBlock(int x, int y, int z) {
        sampleBlock(x, y, z, true);
    }

    private void sampleBlock(int x, int y, int z, boolean allowRamp) {
        long posLong = VoxelSnapshot.asLong(x, y, z);
        if (snapshot.hasCache(posLong)) return;

        mutablePos.set(x, y, z);
        VoxelShape shape = world.getBlockState(mutablePos).getCollisionShape(world, mutablePos);
        if (shape.isEmpty()) {
            snapshot.cacheBlock(posLong, VoxelSnapshot.TYPE_AIR, null);
            return;
        }

        List<Box> boxes = shape.getBoundingBoxes();
        if (isFullBox(boxes)) {
            snapshot.cacheBlock(posLong, VoxelSnapshot.TYPE_FULL, null);
            return;
        }

        float[] aabbs = null;
        double stepHeight = groundStepHeight(boxes);
        if (allowRamp && stepHeight > 0.0) {
            aabbs = buildRampAabbs(x, y, z, stepHeight);
        }
        if (aabbs == null) {
            aabbs = toAabbs(boxes);
        }
        snapshot.cacheBlock(posLong, VoxelSnapshot.TYPE_COMPLEX, aabbs);
    }

    /** Height of a ground-level half-slab / bottom-stair collision box, or 0 if not one. */
    private static double groundStepHeight(List<Box> boxes) {
        for (Box box : boxes) {
            double height = box.maxY - box.minY;
            double spanX = box.maxX - box.minX;
            double spanZ = box.maxZ - box.minZ;
            if (box.minY <= EPS
                    && height >= STEP_MIN_HEIGHT && height <= STEP_MAX_HEIGHT
                    && spanX >= MIN_STEP_FOOTPRINT && spanZ >= MIN_STEP_FOOTPRINT) {
                return box.maxY;
            }
        }
        return 0.0;
    }

    /** Builds stepped AABBs descending from {@code height} to 0 toward each lower solid neighbour. */
    private float[] buildRampAabbs(int x, int y, int z, double height) {
        List<float[]> segments = new ArrayList<>();
        for (int[] dir : DIRECTIONS) {
            int dx = dir[0];
            int dz = dir[1];
            int nx = x + dx;
            int nz = z + dz;
            if (isObstructed(nx, y, nz)) continue;
            if (!isFullSupport(nx, y - 1, nz)) continue;

            for (int i = 0; i < RAMP_SEGMENTS; i++) {
                double t0 = (double) i / RAMP_SEGMENTS;
                double t1 = (double) (i + 1) / RAMP_SEGMENTS;
                float top = (float) (height * (1.0 - t0));
                float x0, x1, z0, z1;
                if (dx != 0) {
                    x0 = (float) (dx > 0 ? t0 : 1.0 - t1);
                    x1 = (float) (dx > 0 ? t1 : 1.0 - t0);
                    z0 = 0.0f;
                    z1 = 1.0f;
                } else {
                    z0 = (float) (dz > 0 ? t0 : 1.0 - t1);
                    z1 = (float) (dz > 0 ? t1 : 1.0 - t0);
                    x0 = 0.0f;
                    x1 = 1.0f;
                }
                segments.add(new float[]{x0, 0.0f, z0, x1, top, z1});
            }
        }
        if (segments.isEmpty()) return null;

        float[] aabbs = new float[segments.size() * 6];
        int ptr = 0;
        for (float[] segment : segments) {
            System.arraycopy(segment, 0, aabbs, ptr, 6);
            ptr += 6;
        }
        return aabbs;
    }

    private boolean isObstructed(int x, int y, int z) {
        mutablePos.set(x, y, z);
        return !world.getBlockState(mutablePos).getCollisionShape(world, mutablePos).isEmpty();
    }

    private boolean isFullSupport(int x, int y, int z) {
        mutablePos.set(x, y, z);
        VoxelShape shape = world.getBlockState(mutablePos).getCollisionShape(world, mutablePos);
        boolean full = isFullBox(shape.getBoundingBoxes());
        if (full) {
            // Ensure the physics snapshot has this neighbour cached too.
            sampleBlock(x, y, z, false);
        }
        return full;
    }

    private static boolean isFullBox(List<Box> boxes) {
        return boxes.size() == 1
                && boxes.get(0).minX <= EPS && boxes.get(0).minY <= EPS && boxes.get(0).minZ <= EPS
                && boxes.get(0).maxX >= 1.0 - EPS && boxes.get(0).maxY >= 1.0 - EPS
                && boxes.get(0).maxZ >= 1.0 - EPS;
    }

    private static float[] toAabbs(List<Box> boxes) {
        float[] aabbs = new float[boxes.size() * 6];
        int ptr = 0;
        for (Box box : boxes) {
            aabbs[ptr++] = (float) box.minX;
            aabbs[ptr++] = (float) box.minY;
            aabbs[ptr++] = (float) box.minZ;
            aabbs[ptr++] = (float) box.maxX;
            aabbs[ptr++] = (float) box.maxY;
            aabbs[ptr++] = (float) box.maxZ;
        }
        return aabbs;
    }
}
