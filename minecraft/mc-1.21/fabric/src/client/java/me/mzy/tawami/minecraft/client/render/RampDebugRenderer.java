package me.mzy.tawami.minecraft.client.render;

import me.mzy.tawami.simulation.physics.VoxelSnapshot;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderEvents;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.render.RenderLayer;
import net.minecraft.client.render.VertexConsumer;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.util.math.Vec3d;
import org.joml.Matrix4f;

import java.util.ArrayList;
import java.util.List;

/**
 * Optional wireframe overlay for the vehicle-only invisible ramp steps.
 *
 * <p>Disabled by default; when toggled on in the Debug page, the physics host
 * publishes the actual ramp AABBs cached in the current {@link VoxelSnapshot}.
 * Nothing is added to the Minecraft world, so players and block physics are
 * unaffected and no textures or assets are required.
 */
public final class RampDebugRenderer {
    private static final int LINE_COLOR = 0x8800FFCC;
    private static volatile boolean enabled;
    private static volatile float[] boxes = new float[0];

    private RampDebugRenderer() {
    }

    public static boolean isEnabled() {
        return enabled;
    }

    public static void setEnabled(boolean value) {
        enabled = value;
        if (!value) boxes = new float[0];
    }

    /** Called on the physics host after sampling the voxel snapshot for a step. */
    public static void publish(VoxelSnapshot snapshot) {
        if (!enabled || snapshot == null) return;
        List<float[]> collected = new ArrayList<>();
        snapshot.forEachRampCell((posLong, aabbs) -> {
            int bx = decode(posLong >> 38, 26);
            int by = decode(posLong, 12);
            int bz = decode(posLong >> 12, 26);
            for (int i = 0; i < aabbs.length; i += 6) {
                collected.add(new float[]{
                        (float) (bx + aabbs[i]), (float) (by + aabbs[i + 1]), (float) (bz + aabbs[i + 2]),
                        (float) (bx + aabbs[i + 3]), (float) (by + aabbs[i + 4]), (float) (bz + aabbs[i + 5])
                });
            }
        });
        float[] packed = new float[collected.size() * 6];
        int ptr = 0;
        for (float[] box : collected) {
            System.arraycopy(box, 0, packed, ptr, 6);
            ptr += 6;
        }
        boxes = packed;
    }

    public static void register() {
        WorldRenderEvents.AFTER_ENTITIES.register(context -> {
            if (!enabled) return;
            float[] current = boxes;
            if (current.length == 0) return;
            MinecraftClient client = MinecraftClient.getInstance();
            if (client.world == null) return;

            Vec3d cameraPos = context.camera().getPos();
            MatrixStack stack = context.matrixStack();
            VertexConsumer lines = context.consumers().getBuffer(RenderLayer.getLines());
            stack.push();
            stack.translate(-cameraPos.x, -cameraPos.y, -cameraPos.z);
            Matrix4f matrix = stack.peek().getPositionMatrix();
            for (int i = 0; i < current.length; i += 6) {
                drawBox(lines, matrix, current[i], current[i + 1], current[i + 2],
                        current[i + 3], current[i + 4], current[i + 5]);
            }
            stack.pop();
        });
    }

    private static int decode(long packed, int bits) {
        int value = (int) (packed & ((1L << bits) - 1L));
        int sign = 1 << (bits - 1);
        return value >= sign ? value - (1 << bits) : value;
    }

    private static void drawBox(VertexConsumer lines, Matrix4f matrix,
                                float x0, float y0, float z0, float x1, float y1, float z1) {
        line(lines, matrix, x0, y0, z0, x1, y0, z0);
        line(lines, matrix, x1, y0, z0, x1, y0, z1);
        line(lines, matrix, x1, y0, z1, x0, y0, z1);
        line(lines, matrix, x0, y0, z1, x0, y0, z0);
        line(lines, matrix, x0, y1, z0, x1, y1, z0);
        line(lines, matrix, x1, y1, z0, x1, y1, z1);
        line(lines, matrix, x1, y1, z1, x0, y1, z1);
        line(lines, matrix, x0, y1, z1, x0, y1, z0);
        line(lines, matrix, x0, y0, z0, x0, y1, z0);
        line(lines, matrix, x1, y0, z0, x1, y1, z0);
        line(lines, matrix, x1, y0, z1, x1, y1, z1);
        line(lines, matrix, x0, y0, z1, x0, y1, z1);
    }

    private static void line(VertexConsumer lines, Matrix4f matrix,
                             float x0, float y0, float z0, float x1, float y1, float z1) {
        float dx = x1 - x0, dy = y1 - y0, dz = z1 - z0;
        float length = (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
        if (!(length > 0.0f) || !Float.isFinite(length)) return;
        dx /= length;
        dy /= length;
        dz /= length;
        lines.vertex(matrix, x0, y0, z0).color(LINE_COLOR).normal(dx, dy, dz);
        lines.vertex(matrix, x1, y1, z1).color(LINE_COLOR).normal(dx, dy, dz);
    }
}
