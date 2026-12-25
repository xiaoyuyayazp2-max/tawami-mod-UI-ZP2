package me.mzy.tawami.simulation.physics;

// 引入 Minecraft 内置的 Fastutil 库
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;

public class VoxelSnapshot {
    public static final byte TYPE_AIR = 0;
    public static final byte TYPE_FULL = 1;
    public static final byte TYPE_COMPLEX = 2;

    public static class VoxelCell {
        public final byte type;
        public final float[] aabbs;
        /** True for vehicle-only invisible ramp steps, used by the debug overlay. */
        public final boolean ramp;
        public VoxelCell(byte type, float[] aabbs) {
            this(type, aabbs, false);
        }
        public VoxelCell(byte type, float[] aabbs, boolean ramp) {
            this.type = type;
            this.aabbs = aabbs;
            this.ramp = ramp;
        }
    }

    // 使用无装箱的基本类型 Map
    private final Long2ObjectMap<VoxelCell> cache = new Long2ObjectOpenHashMap<>();
    private volatile double stepClimbHeight = 0.10;

    private static final VoxelCell CELL_AIR = new VoxelCell(TYPE_AIR, null);
    private static final VoxelCell CELL_FULL = new VoxelCell(TYPE_FULL, null);

    public void clear() {
        cache.clear();
    }

    /** Maximum per-step vertical rise the collision solver treats as a climbable step. */
    public void setStepClimbHeight(double height) {
        if (Double.isFinite(height) && height >= 0.0 && height <= 3.0) {
            stepClimbHeight = height;
        }
    }

    public double stepClimbHeight() {
        return stepClimbHeight;
    }

    /** True when an invisible ramp may occupy this cell (uncached or cached as air). */
    public boolean canWriteRamp(long posLong) {
        VoxelCell cell = cache.get(posLong);
        return cell == null || cell.type == TYPE_AIR;
    }

    public boolean hasCache(long posLong) {
        return cache.containsKey(posLong); // 这里的 posLong 不会触发自动装箱
    }

    public void cacheBlock(long posLong, byte type, float[] complexAabbs) {
        cacheBlock(posLong, type, complexAabbs, false);
    }

    /** Caches vehicle-only invisible ramp steps so a debug overlay can draw them. */
    public void cacheRampBlock(long posLong, float[] complexAabbs) {
        cacheBlock(posLong, TYPE_COMPLEX, complexAabbs, true);
    }

    private void cacheBlock(long posLong, byte type, float[] complexAabbs, boolean ramp) {
        if (type == TYPE_AIR) {
            cache.put(posLong, CELL_AIR);
        } else if (type == TYPE_FULL) {
            cache.put(posLong, CELL_FULL);
        } else {
            cache.put(posLong, new VoxelCell(TYPE_COMPLEX, complexAabbs, ramp));
        }
    }

    /** Iterates cached invisible ramp cells as (packed block position, local AABBs). */
    public void forEachRampCell(java.util.function.BiConsumer<Long, float[]> consumer) {
        for (var entry : cache.long2ObjectEntrySet()) {
            VoxelCell cell = entry.getValue();
            if (cell.ramp && cell.aabbs != null) {
                consumer.accept(entry.getLongKey(), cell.aabbs);
            }
        }
    }

    public boolean isSolid(double worldX, double worldY, double worldZ) {
        int bx = (int) Math.floor(worldX);
        int by = (int) Math.floor(worldY);
        int bz = (int) Math.floor(worldZ);

        long posLong = asLong(bx, by, bz);

        // Fastutil 的 get 为 O(1)
        VoxelCell cell = cache.get(posLong);

        if (cell == null || cell.type == TYPE_AIR) return false;
        if (cell.type == TYPE_FULL) return true;

        double fracX = worldX - bx;
        double fracY = worldY - by;
        double fracZ = worldZ - bz;

        float[] aabbs = cell.aabbs;
        for (int i = 0; i < aabbs.length; i += 6) {
            if (fracX >= aabbs[i] && fracX <= aabbs[i+3] &&
                    fracY >= aabbs[i+1] && fracY <= aabbs[i+4] &&
                    fracZ >= aabbs[i+2] && fracZ <= aabbs[i+5]) {
                return true;
            }
        }
        return false;
    }

    /**
     * Highest solid surface Y below {@code maxY} at the given (X, Z) column,
     * considering only cached cells from {@code minY} to {@code maxY}.
     * Returns {@link Double#NaN} when there is no solid surface in that range.
     */
    public double surfaceTop(double worldX, double worldZ, double minY, double maxY) {
        int bx = (int) Math.floor(worldX);
        int bz = (int) Math.floor(worldZ);
        int byMin = (int) Math.floor(minY);
        int byMax = (int) Math.floor(maxY);
        double fracX = worldX - bx;
        double fracZ = worldZ - bz;
        double best = Double.NaN;
        for (int y = byMin; y <= byMax; y++) {
            VoxelCell cell = cache.get(asLong(bx, y, bz));
            if (cell == null || cell.type == TYPE_AIR) continue;
            if (cell.type == TYPE_FULL) {
                best = y + 1.0;
                continue;
            }
            float[] aabbs = cell.aabbs;
            for (int i = 0; i < aabbs.length; i += 6) {
                if (fracX >= aabbs[i] && fracX <= aabbs[i + 3]
                        && fracZ >= aabbs[i + 2] && fracZ <= aabbs[i + 5]) {
                    double top = y + aabbs[i + 4];
                    if (Double.isNaN(best) || top > best) best = top;
                }
            }
        }
        return best;
    }

    public static long asLong(int x, int y, int z) {
        long l = 0L;
        l |= ((long) x & 0x3FFFFFFL) << 38;
        l |= ((long) y & 0xFFFL);
        l |= ((long) z & 0x3FFFFFFL) << 12;
        return l;
    }
}