package me.mzy.tawami.minecraft.client.physics;

import me.mzy.tawami.simulation.physics.SoftBodyVehicle;
import me.mzy.tawami.simulation.physics.VoxelRampGeometry;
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
    private static volatile double rampAngleDeg = VoxelRampGeometry.DEFAULT_ANGLE_DEG;
    private static final double EPS = 0.01;
    private static final double STEP_MIN_HEIGHT = 0.40;
    private static final double STEP_MAX_HEIGHT = 0.55;
    private static final double MIN_STEP_FOOTPRINT = 0.45;
    private static final int[][] DIRECTIONS = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};

    private World world;
    private VoxelSnapshot snapshot;
    private BlockPos.Mutable mutablePos;

    /** Configures the invisible ramp slope in degrees (smaller = gentler). */
    public static void configure(double angleDeg) {
        rampAngleDeg = VoxelRampGeometry.clampAngle(angleDeg);
    }

    public static double rampAngleDeg() {
        return rampAngleDeg;
    }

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
            snapshot.cacheBlock(posLong, VoxelSnapshot.TYPE_COMPLEX, toAabbs(boxes));
        } else {
            snapshot.cacheRampBlock(posLong, aabbs);
        }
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

    /**
     * Builds stepped AABBs descending from {@code height} to 0 toward each lower
     * solid neighbour. With a gentler configured angle the ramp extends across
     * neighbouring air cells, which are cached into the vehicle-only snapshot as
     * well; the vanilla world and player collision remain untouched.
     */
    private float[] buildRampAabbs(int x, int y, int z, double height) {
        List<float[]> ownSegments = new ArrayList<>();
        for (int[] dir : DIRECTIONS) {
            int dx = dir[0];
            int dz = dir[1];
            int nx = x + dx;
            int nz = z + dz;
            if (isObstructed(nx, y, nz)) continue;
            if (!isFullSupport(nx, y - 1, nz)) continue;

            float[][] cells = VoxelRampGeometry.buildCells(height, rampAngleDeg, dx, dz);
            appendSegments(ownSegments, cells[0]);
            for (int k = 1; k < cells.length; k++) {
                float[] extension = cells[k];
                if (extension == null) break;
                int cx = x + dx * k;
                int cz = z + dz * k;
                long cellPos = VoxelSnapshot.asLong(cx, y, cz);
                if (!snapshot.canWriteRamp(cellPos)) break;
                if (isObstructed(cx, y, cz)) break;
                if (!isFullSupport(cx, y - 1, cz)) break;
                snapshot.cacheRampBlock(cellPos, extension);
            }
        }
        if (ownSegments.isEmpty()) return null;

        float[] aabbs = new float[ownSegments.size() * 6];
        int ptr = 0;
        for (float[] segment : ownSegments) {
            System.arraycopy(segment, 0, aabbs, ptr, 6);
            ptr += 6;
        }
        return aabbs;
    }

    private static void appendSegments(List<float[]> target, float[] packed) {
        if (packed == null) return;
        for (int i = 0; i < packed.length; i += 6) {
            target.add(new float[]{packed[i], packed[i + 1], packed[i + 2],
                    packed[i + 3], packed[i + 4], packed[i + 5]});
        }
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
