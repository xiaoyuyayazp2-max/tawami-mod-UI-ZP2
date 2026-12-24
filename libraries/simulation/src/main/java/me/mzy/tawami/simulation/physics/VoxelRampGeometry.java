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
}
