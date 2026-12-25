package me.mzy.tawami.simulation.physics;

import java.util.Arrays;

/**
 * Pure geometry for the invisible vehicle-only stepped ramp.
 *
 * <p>A ramp starts at the far edge of a ground-level half slab / bottom stair
 * (height {@code rise}) and descends linearly over a horizontal run determined
 * by the configured angle: {@code run = rise / tan(angle)}. It is quantized into
 * flat AABB steps that can span multiple neighbouring blocks, so a gentler angle
 * produces a longer, smoother ramp without changing the vanilla blocks.
 */
public final class VoxelRampGeometry {
    public static final double MIN_ANGLE_DEG = 5.0;
    public static final double MAX_ANGLE_DEG = 35.0;
    public static final double DEFAULT_ANGLE_DEG = 15.0;
    /** Upper bound on ramp length in blocks to keep per-frame voxel sampling bounded. */
    public static final int MAX_RUN_CELLS = 6;
    private static final int SEGMENTS_PER_BLOCK = 8;

    /** Direction bits in the same order as MinecraftVoxelSampler.DIRECTIONS. */
    public static final int DIR_PX = 1;
    public static final int DIR_NX = 2;
    public static final int DIR_PZ = 4;
    public static final int DIR_NZ = 8;
    public static final int ALL_DIRS = DIR_PX | DIR_NX | DIR_PZ | DIR_NZ;
    private static final int[] DIR_DX = {1, -1, 0, 0};
    private static final int[] DIR_DZ = {0, 0, 1, -1};

    private VoxelRampGeometry() {
    }

    public static double clampAngle(double angleDeg) {
        if (!Double.isFinite(angleDeg)) return DEFAULT_ANGLE_DEG;
        return Math.max(MIN_ANGLE_DEG, Math.min(MAX_ANGLE_DEG, angleDeg));
    }

    /** Horizontal length of the ramp in blocks for the given rise and angle. */
    public static double horizontalRun(double rise, double angleDeg) {
        double tan = Math.tan(Math.toRadians(clampAngle(angleDeg)));
        return Math.min(MAX_RUN_CELLS, rise / tan);
    }

    /**
     * Builds the stepped AABBs for every block cell along direction {@code (dx, dz)}.
     *
     * <p>Index {@code k} corresponds to the cell {@code k} blocks from the slab's
     * far edge, in local block coordinates. Each float array holds packed
     * {@code x0, y0, z0, x1, y1, z1} steps; {@code null} means that cell is not
     * covered. The first cell ({@code k = 0}) is the half slab itself.
     */
    public static float[][] buildCells(double rise, double angleDeg, int dx, int dz) {
        float[][] cells = new float[MAX_RUN_CELLS][];
        if (!(rise > 0.0) || (dx == 0 && dz == 0)) return cells;

        double run = horizontalRun(rise, angleDeg);
        int segments = Math.max(8, (int) Math.ceil(run * SEGMENTS_PER_BLOCK));
        double stepD = run / segments;
        int cellsNeeded = Math.min(MAX_RUN_CELLS, (int) Math.ceil(run - 1e-9));

        for (int k = 0; k < cellsNeeded; k++) {
            double dMin = k;
            double dMax = Math.min(k + 1.0, run);
            if (dMin >= dMax) break;

            int first = Math.max(0, (int) Math.floor(dMin / stepD));
            int last = Math.min(segments - 1, (int) Math.ceil(dMax / stepD) - 1);
            float[] buffers = new float[Math.max(0, last - first + 1) * 6];
            int ptr = 0;
            for (int s = first; s <= last; s++) {
                double segD0 = s * stepD;
                double segD1 = (s + 1) * stepD;
                double a = Math.max(segD0, dMin);
                double b = Math.min(segD1, dMax);
                if (b - a <= 1e-6) continue;

                float top = (float) (rise * (1.0 - a / run));
                float localA = (float) (a - k);
                float localB = (float) (b - k);
                float x0, x1, z0, z1;
                if (dx != 0) {
                    x0 = dx > 0 ? localA : 1.0f - localB;
                    x1 = dx > 0 ? localB : 1.0f - localA;
                    z0 = 0.0f;
                    z1 = 1.0f;
                } else {
                    z0 = dz > 0 ? localA : 1.0f - localB;
                    z1 = dz > 0 ? localB : 1.0f - localA;
                    x0 = 0.0f;
                    x1 = 1.0f;
                }
                buffers[ptr++] = x0;
                buffers[ptr++] = 0.0f;
                buffers[ptr++] = z0;
                buffers[ptr++] = x1;
                buffers[ptr++] = top;
                buffers[ptr++] = z1;
            }
            cells[k] = ptr == 0 ? null : Arrays.copyOf(buffers, ptr);
        }
        return cells;
    }

    /**
     * Chooses the 1 or 2 ramp faces closest to the vehicle among {@code validMask}.
     *
     * <p>{@code vx, vz} is the vehicle position relative to the centre of the slab
     * cell. A second (necessarily adjacent) face is added only when the vehicle is
     * near the diagonal, so the two faces genuinely point toward it. Unselected
     * faces produce no ramp and keep the full-height solid slab collision.
     */
    public static int selectDirections(double vx, double vz, int validMask) {
        int best = 0;
        double bestScore = Double.NEGATIVE_INFINITY;
        for (int i = 0; i < 4; i++) {
            int bit = 1 << i;
            if ((validMask & bit) == 0) continue;
            double score = vx * DIR_DX[i] + vz * DIR_DZ[i];
            if (score > bestScore) {
                bestScore = score;
                best = bit;
            }
        }
        if (best == 0) return 0;

        int bestIdx = Integer.numberOfTrailingZeros(best);
        int second = 0;
        double secondScore = Double.NEGATIVE_INFINITY;
        for (int i = 0; i < 4; i++) {
            int bit = 1 << i;
            if (bit == best || (validMask & bit) == 0) continue;
            if (DIR_DX[i] == DIR_DX[bestIdx] && DIR_DZ[i] == DIR_DZ[bestIdx]) continue;
            double score = vx * DIR_DX[i] + vz * DIR_DZ[i];
            if (score > secondScore) {
                secondScore = score;
                second = bit;
            }
        }
        if (second != 0 && secondScore > 0.0 && secondScore >= bestScore * 0.55) {
            return best | second;
        }
        return best;
    }

    /** Highest AABB top covering the local (x, z) point, or NaN if none. */
    public static double surfaceHeightAt(float[] aabbs, double x, double z) {
        if (aabbs == null) return Double.NaN;
        double best = Double.NaN;
        for (int i = 0; i + 5 < aabbs.length; i += 6) {
            if (x >= aabbs[i] && x <= aabbs[i + 3]
                    && z >= aabbs[i + 2] && z <= aabbs[i + 5]) {
                best = Double.isNaN(best) ? aabbs[i + 4] : Math.max(best, aabbs[i + 4]);
            }
        }
        return best;
    }

    /** Highest dot product of the vehicle vector with any selected ramp direction. */
    public static double directionScore(double vx, double vz, int dirMask) {
        double best = Double.NEGATIVE_INFINITY;
        for (int i = 0; i < 4; i++) {
            if ((dirMask & (1 << i)) == 0) continue;
            best = Math.max(best, vx * DIR_DX[i] + vz * DIR_DZ[i]);
        }
        return best;
    }

    public static int directionDx(int bitIndex) {
        return DIR_DX[bitIndex];
    }

    public static int directionDz(int bitIndex) {
        return DIR_DZ[bitIndex];
    }

    /**
     * Builds the stepped AABBs inside the slab cell itself for the selected faces.
     *
     * <p>One face uses its exact 1-D ramp profile. Two adjacent faces form a
     * conflict-free corner ramp {@code h = rise * (1 - max(t1, t2) / run)}, where
     * {@code t} is the distance from the far edge toward the selected face. Along
     * either selected face this matches the 1-D ramp exactly, so the neighbouring
     * extension cells join without a height jump, while the two unselected faces
     * stay at full slab height as solid collision volume.
     */
    public static float[] buildOwnCell(double rise, double angleDeg, int dirMask) {
        if (!(rise > 0.0) || dirMask == 0 || (dirMask & ~ALL_DIRS) != 0) return null;
        int count = Integer.bitCount(dirMask);
        if (count == 1) {
            int idx = Integer.numberOfTrailingZeros(dirMask);
            return buildCells(rise, angleDeg, DIR_DX[idx], DIR_DZ[idx])[0];
        }
        if (count != 2) return null;

        double run = horizontalRun(rise, angleDeg);
        int idx1 = Integer.numberOfTrailingZeros(dirMask);
        int idx2 = 31 - Integer.numberOfLeadingZeros(dirMask);
        int dx1 = DIR_DX[idx1], dz1 = DIR_DZ[idx1];
        int dx2 = DIR_DX[idx2], dz2 = DIR_DZ[idx2];
        // Adjacent faces share one axis; opposite faces would need a ridge profile.
        if (dx1 == -dx2 && dx1 != 0) return null;
        if (dz1 == -dz2 && dz1 != 0) return null;

        int segments = SEGMENTS_PER_BLOCK;
        float[] buffers = new float[segments * segments * 6];
        int ptr = 0;
        for (int ix = 0; ix < segments; ix++) {
            double x0 = (double) ix / segments;
            double x1 = (double) (ix + 1) / segments;
            double xc = (x0 + x1) * 0.5;
            for (int iz = 0; iz < segments; iz++) {
                double z0 = (double) iz / segments;
                double z1 = (double) (iz + 1) / segments;
                double zc = (z0 + z1) * 0.5;
                double t1 = dx1 != 0 ? (dx1 > 0 ? xc : 1.0 - xc) : (dz1 > 0 ? zc : 1.0 - zc);
                double t2 = dx2 != 0 ? (dx2 > 0 ? xc : 1.0 - xc) : (dz2 > 0 ? zc : 1.0 - zc);
                float top = (float) (rise * (1.0 - Math.max(t1, t2) / run));
                if (top <= 0.0f) continue;
                buffers[ptr++] = (float) x0;
                buffers[ptr++] = 0.0f;
                buffers[ptr++] = (float) z0;
                buffers[ptr++] = (float) x1;
                buffers[ptr++] = top;
                buffers[ptr++] = (float) z1;
            }
        }
        return ptr == 0 ? null : Arrays.copyOf(buffers, ptr);
    }
}
