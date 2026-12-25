package me.mzy.tawami.minecraft.client.minecraft;

import java.util.List;
import me.mzy.tawami.assets.config.TawamiConfig;
import me.mzy.tawami.minecraft.client.ClientVehicleManager;
import me.mzy.tawami.minecraft.client.config.TawamiConfigManager;
import me.mzy.tawami.minecraft.entity.PhysicsVehicleEntity;
import me.mzy.tawami.minecraft.network.VehicleNodePayload;
import me.mzy.tawami.simulation.physics.*;
import me.mzy.tawami.assets.jbeam.*;
import me.mzy.tawami.minecraft.client.physics.*;
import me.mzy.tawami.minecraft.client.render.RampDebugRenderer;
import me.mzy.tawami.minecraft.network.VehicleSyncPayload;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.MinecraftClient;
import net.minecraft.entity.Entity;
import net.minecraft.util.math.BlockPos;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** Minecraft state is captured/published only at the caller-thread step barrier. */
public final class MinecraftPhysicsHost implements PhysicsStepHost {
    private static final int NODE_SYNC_INTERVAL = 4;
    private final MinecraftVoxelSampler sampler = new MinecraftVoxelSampler();
    private final BlockPos.Mutable blockPos = new BlockPos.Mutable();
    private final float[] riderAnchor = new float[3];
    private int nodeSyncCounter;

    @Override public void capture(List<SoftBodyVehicle> vehicles, VoxelSnapshot terrain, double dt) {
        if (TawamiConfigManager.isInitialized()) {
            TawamiConfig.Collision collision = TawamiConfigManager.get().collision;
            terrain.setStepClimbHeight(collision.maxClimbBlocks);
            MinecraftVoxelSampler.configure(collision.rampAngleDeg);
        }
        var world = MinecraftClient.getInstance().world;
        for (SoftBodyVehicle vehicle : vehicles) {
            var entity = ClientVehicleManager.entityFor(vehicle);
            if (entity == null || entity.isRemoved()) continue;
            vehicle.setWorldOrigin(entity.getX(), entity.getY(), entity.getZ());
            sampler.capture(world, vehicle, terrain, blockPos, dt);
        }
        RampDebugRenderer.publish(terrain);
    }

    @Override public void publish(List<SoftBodyVehicle> vehicles) {
        MinecraftClient client = MinecraftClient.getInstance();
        Entity ridden = client.player != null ? client.player.getVehicle() : null;
        for (SoftBodyVehicle vehicle : vehicles) {
            var entity = ClientVehicleManager.entityFor(vehicle);
            if (entity == null || entity.isRemoved()) continue;
            vehicle.nodes.writeRenderBuffer();
            entity.setVelocity(0, 0, 0);
            entity.setPos(vehicle.entityX + vehicle.localOriginShift[0],
                    vehicle.entityY + vehicle.localOriginShift[1],
                    vehicle.entityZ + vehicle.localOriginShift[2]);
            boolean isEye = vehicle.resolveRiderAnchor(riderAnchor);
            entity.setRiderAnchor(riderAnchor[0], riderAnchor[1], riderAnchor[2], isEye);
            if (ClientPlayNetworking.canSend(VehicleSyncPayload.ID)) {
                ClientPlayNetworking.send(new VehicleSyncPayload(entity.getId(),
                        entity.getX(), entity.getY(), entity.getZ(), entity.getYaw(),
                        new VehicleSyncPayload.RiderAnchor(riderAnchor[0], riderAnchor[1], riderAnchor[2], isEye)));
            }
            if (ridden == entity && ClientPlayNetworking.canSend(VehicleNodePayload.ID)
                    && (nodeSyncCounter++ % NODE_SYNC_INTERVAL) == 0) {
                sendNodeSnapshot(entity, vehicle);
            }
        }
    }

    private void sendNodeSnapshot(PhysicsVehicleEntity entity, SoftBodyVehicle vehicle) {
        NodeContainer nodes = vehicle.nodes;
        int count = nodes.count;
        if (count <= 0) {
            return;
        }
        ByteBuffer buffer = ByteBuffer.allocate(count * 6).order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < count; i++) {
            buffer.putShort(quantize(nodes.posX[i]));
            buffer.putShort(quantize(nodes.posY[i]));
            buffer.putShort(quantize(nodes.posZ[i]));
        }
        ClientPlayNetworking.send(new VehicleNodePayload(entity.getId(), buffer.array()));
    }

    private static short quantize(float value) {
        float scaled = Float.isFinite(value) ? value * VehicleNodePayload.QUANT_SCALE : 0.0f;
        if (scaled > 32767.0f) {
            scaled = 32767.0f;
        } else if (scaled < -32768.0f) {
            scaled = -32768.0f;
        }
        return (short) Math.round(scaled);
    }
}
