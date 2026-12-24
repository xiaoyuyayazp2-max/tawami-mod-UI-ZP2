package me.mzy.tawami.minecraft.client;

import me.mzy.tawami.assets.cache.VehicleCachePolicy;
import me.mzy.tawami.assets.cache.VehicleLoadFailureCache;
import me.mzy.tawami.assets.cache.VehicleMemoryEstimator;
import me.mzy.tawami.minecraft.Tawami;
import me.mzy.tawami.minecraft.client.config.TawamiConfigManager;
import me.mzy.tawami.assets.debug.LoadTiming;
import me.mzy.tawami.assets.material.MaterialLibrary;
import me.mzy.tawami.visuals.model.DaeMeshLoader;
import me.mzy.tawami.visuals.model.FlexbodyBindingUtil;
import me.mzy.tawami.simulation.physics.FlexbodyContainer;
import me.mzy.tawami.simulation.physics.LatchTrigger;
import me.mzy.tawami.assets.jbeam.JBeamAssembler;
import me.mzy.tawami.assets.jbeam.JBeamLoader;
import me.mzy.tawami.simulation.physics.NodeContainer;
import me.mzy.tawami.simulation.physics.SoftBodyVehicle;
import me.mzy.tawami.simulation.physics.PropRuntime;
import me.mzy.tawami.simulation.physics.WheelVisualInterpolation;
import me.mzy.tawami.minecraft.client.render.ComputeSkinningPipeline;
import me.mzy.tawami.minecraft.client.render.FlexbodyGpuStore;
import me.mzy.tawami.minecraft.entity.PhysicsVehicleEntity;
import me.mzy.tawami.simulation.util.Utility;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderEvents;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.entity.Entity;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.chunk.ChunkStatus;
import org.joml.Vector3d;

import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

public final class ClientVehicleManager {

    private static final double MIN_INTERACTION_BOUNDS_SIDE = 0.75;
    private static final double MIN_RENDER_BOUNDS_SPAN = 4.0;
    private static final double RENDER_DEFORMATION_MARGIN = 2.0;
    private static float[] boundsScratch = new float[NodeContainer.INIT_NODE_CAP];

    static record BoundsProfile(double interactionSide, double renderMaxSpan) {}

    private static final Map<SoftBodyVehicle, ManagedVehicle> BY_SIMULATION = new java.util.IdentityHashMap<>();

    public static PhysicsVehicleEntity entityFor(SoftBodyVehicle vehicle) {
        ManagedVehicle managed = BY_SIMULATION.get(vehicle);
        return managed == null ? null : managed.entity;
    }

    private static final Map<Integer, ManagedVehicle> TRACKED_VEHICLES = new HashMap<>();
    private static final Map<UUID, ManagedVehicle> RETAINED_VEHICLES = new HashMap<>();
    private static final VehicleLoadFailureCache LOAD_FAILURES = new VehicleLoadFailureCache();
    private static ClientWorld managedWorld;

    private static final class ManagedVehicle {
        final UUID uuid;
        final String rootPart;
        final String pcFile;
        final SoftBodyVehicle softBody;
        PhysicsVehicleEntity entity;
        boolean active;
        boolean simulating;
        long estimatedRetainedBytes;
        long lastUseOrder;

        ManagedVehicle(PhysicsVehicleEntity entity, SoftBodyVehicle softBody) {
            this.uuid = entity.getUuid();
            this.rootPart = entity.getRootPartName();
            this.pcFile = entity.getPcFileName();
            this.entity = entity;
            this.softBody = softBody;
        }

        boolean matches(PhysicsVehicleEntity candidate) {
            return uuid.equals(candidate.getUuid())
                    && rootPart.equals(candidate.getRootPartName())
                    && pcFile.equals(candidate.getPcFileName());
        }
    }

    // Reused for every vehicle because each upload is completed before the next
    // vehicle overwrites these interpolation arrays.
    private static float[] sharedInterpX = new float[NodeContainer.INIT_NODE_CAP];
    private static float[] sharedInterpY = new float[NodeContainer.INIT_NODE_CAP];
    private static float[] sharedInterpZ = new float[NodeContainer.INIT_NODE_CAP];
    private static long cacheUseSequence;
    private static long renderFrameSequence;

    private ClientVehicleManager() {
    }

    public static void update(MinecraftClient client) {
        if (client.world == null) {
            clearVehicles();
            managedWorld = null;
            return;
        }
        if (managedWorld != client.world) {
            clearVehicles();
            managedWorld = client.world;
        }

        Set<Integer> seenEntityIds = new HashSet<>();
        for (Entity entity : client.world.getEntities()) {
            if (!(entity instanceof PhysicsVehicleEntity vehicleEntity)) {
                continue;
            }

            int entityId = vehicleEntity.getId();
            seenEntityIds.add(entityId);
            // A spawn packet can briefly expose the entity before its tracked
            // setup strings arrive. Do not mistake that transient empty setup
            // for a replacement of a retained vehicle with the same UUID.
            if (vehicleEntity.getRootPartName().isEmpty()) {
                continue;
            }
            LOAD_FAILURES.removeStale(entityId, vehicleEntity.getUuid());

            ManagedVehicle managed = RETAINED_VEHICLES.get(vehicleEntity.getUuid());
            if (managed != null && !managed.matches(vehicleEntity)) {
                destroyVehicle(managed);
                managed = null;
            }
            if (managed == null && LOAD_FAILURES.shouldAttempt(
                    entityId,
                    vehicleEntity.getUuid(),
                    vehicleEntity.getRootPartName(),
                    vehicleEntity.getPcFileName())) {
                managed = createVehicle(client, vehicleEntity);
                if (managed != null) {
                    RETAINED_VEHICLES.put(managed.uuid, managed);
                }
            }
            if (managed == null) {
                continue;
            }

            bindTrackedEntity(managed, vehicleEntity);
            managed.lastUseOrder = ++cacheUseSequence;
            TRACKED_VEHICLES.put(entityId, managed);
            updateEntityBounds(managed.softBody);
            setActive(managed, hasRequiredChunks(client.world, managed.softBody));
            setSimulating(managed, managed.active && !isRemotelyDriven(managed.entity, client.player));
        }

        // Leaving vanilla's tracking view must not destroy the expensive client
        // soft body. Keep it by UUID and detach its temporary client entity.
        for (Map.Entry<Integer, ManagedVehicle> entry : new ArrayList<>(TRACKED_VEHICLES.entrySet())) {
            ManagedVehicle managed = entry.getValue();
            Entity current = client.world.getEntityById(entry.getKey());
            if (seenEntityIds.contains(entry.getKey()) && current == managed.entity) {
                continue;
            }
            TRACKED_VEHICLES.remove(entry.getKey(), managed);
            setActive(managed, false);
            setSimulating(managed, false);
            if (managed.entity != null && managed.entity.getId() == entry.getKey()) {
                managed.entity = null;

            }
        }
        enforceCacheBudget();
    }

    public static void configureFailureCache(Path configDir) {
        LOAD_FAILURES.configureBlacklist(configDir);
    }

    public static void clearFailureBlacklist() {
        LOAD_FAILURES.clearBlacklist();
    }

    private static ManagedVehicle createVehicle(MinecraftClient client, PhysicsVehicleEntity vehicleEntity) {
        String rootPart = vehicleEntity.getRootPartName();
        if (rootPart.isEmpty()) {
            return null;
        }
        String pcFile = vehicleEntity.getPcFileName();
        if (LOAD_FAILURES.isBlacklisted(rootPart, pcFile)) {
            Tawami.LOGGER.warn("Skipping vehicle {} ({}/{}): previously crashed the client; "
                    + "delete config/tawami-load-failures.txt to retry",
                    vehicleEntity.getId(), rootPart, pcFile);
            return null;
        }

        SoftBodyVehicle softBody = null;
        boolean materialsAcquired = false;
        boolean meshesAcquired = false;
        long totalStart = LoadTiming.start();
        try {
            Runtime runtime = Runtime.getRuntime();
            long availableHeap = runtime.maxMemory() - (runtime.totalMemory() - runtime.freeMemory());
            if (availableHeap < 256L * 1024L * 1024L) {
                enforceCacheBudget();
            }

            softBody = new SoftBodyVehicle(rootPart);
            softBody.setWorldOrigin(vehicleEntity.getX(), vehicleEntity.getY(), vehicleEntity.getZ());
            softBody.setCollisionSoftness((float) TawamiConfigManager.get().collision.softness);
            Map<String, com.google.gson.JsonObject> localRegistry = new HashMap<>();
            List<File> assetRoots = TawamiConfigManager.assetRoots();

            long phaseStart = LoadTiming.start();
            var localConfig = JBeamLoader.loadConfiguration(
                    assetRoots, rootPart, pcFile, localRegistry);
            if (localConfig == null) {
                // The named .pc could not be resolved. Stopping here is the point: an
                // empty userConfig assembles every slot from its default part, so
                // carrying on would produce a vehicle other than the one that was asked
                // for, with nothing reported.
                LOAD_FAILURES.recordFailure(
                        vehicleEntity.getId(), vehicleEntity.getUuid(), rootPart, pcFile);
                System.err.println("Vehicle load failed for entity " + vehicleEntity.getId());
                return null;
            }
            LoadTiming.log("[load 1/4] JBeam scan + parse", phaseStart);

            // Assembly comes before the mesh import because the flexbody table it builds
            // is what names the meshes this vehicle needs. Importing by name is what keeps
            // the load off the ~615 MB of common assets the vehicle never touches.
            phaseStart = LoadTiming.start();
            boolean assembled = new JBeamAssembler(assetRoots).assembleVehicle(
                    rootPart, localConfig, localRegistry, softBody);
            if (!assembled) {
                // Nothing has been acquired yet here, so there is nothing to release —
                // releasing would unbalance a live sibling instance's ref count.
                LOAD_FAILURES.recordFailure(
                        vehicleEntity.getId(), vehicleEntity.getUuid(), rootPart, pcFile);
                System.err.println("Vehicle assembly failed for entity " + vehicleEntity.getId());
                return null;
            }
            LoadTiming.log("[load 2/4] assembly", phaseStart);

            phaseStart = LoadTiming.start();
            // Both resource loaders retain the namespace before doing their
            // potentially failing scan/import work, so mark ownership first.
            materialsAcquired = true;
            MaterialLibrary.requireMaterials(assetRoots, rootPart);
            LoadTiming.log("[load 3/4] material index", phaseStart);

            phaseStart = LoadTiming.start();
            meshesAcquired = true;
            DaeMeshLoader.requireMeshes(assetRoots, rootPart, flexbodyMeshNames(softBody));
            LoadTiming.log("[load 4/4] mesh import", phaseStart);

            // Binding and texture upload run during first render, after this asset phase.
            LoadTiming.log("[load assets] JBeam + materials + meshes (" + rootPart + ")", totalStart);

            BoundsProfile boundsProfile = computeBoundsProfile(softBody.nodes);
            softBody.interactionBoundsSide = boundsProfile.interactionSide();
            softBody.renderBoundsMaxSpan = boundsProfile.renderMaxSpan();

            float playerYaw = client.player != null ? client.player.getYaw() : 0.0f;
            me.mzy.tawami.minecraft.client.minecraft.MinecraftVehicleTransforms.rotateNodes(softBody.nodes, playerYaw, 0, 0);
            int initialNodeCount = softBody.nodes.count;
            softBody.nodes.writeRenderBuffer();
            System.arraycopy(softBody.nodes.renderSnapCurrX, 0, softBody.nodes.renderSnapPrevX, 0, initialNodeCount);
            System.arraycopy(softBody.nodes.renderSnapCurrY, 0, softBody.nodes.renderSnapPrevY, 0, initialNodeCount);
            System.arraycopy(softBody.nodes.renderSnapCurrZ, 0, softBody.nodes.renderSnapPrevZ, 0, initialNodeCount);
            LOAD_FAILURES.recordSuccess(vehicleEntity.getId());
            ManagedVehicle managed = new ManagedVehicle(vehicleEntity, softBody);
            BY_SIMULATION.put(softBody, managed);
            managed.estimatedRetainedBytes = VehicleMemoryEstimator.estimateRetainedBytes(softBody);
            managed.lastUseOrder = ++cacheUseSequence;
            return managed;
        } catch (Throwable failure) {
            releaseFailedLoad(softBody, rootPart, meshesAcquired, materialsAcquired);
            if (failure instanceof Error) {
                // OutOfMemoryError / StackOverflowError from an oversized vehicle:
                // blacklist it so reopening this world skips it instead of crashing again.
                if (failure instanceof OutOfMemoryError) System.gc();
                LOAD_FAILURES.recordPermanentFailure(rootPart, pcFile);
            }
            LOAD_FAILURES.recordFailure(
                    vehicleEntity.getId(), vehicleEntity.getUuid(), rootPart, pcFile);
            Tawami.LOGGER.error("Vehicle load failed for entity {} ({}/{}); skipping safely",
                    vehicleEntity.getId(), rootPart, pcFile, failure);
            return null;
        }
    }

    private static void releaseFailedLoad(SoftBodyVehicle softBody, String rootPart,
                                          boolean meshesAcquired, boolean materialsAcquired) {
        try {
            if (softBody != null) softBody.clear();
            if (meshesAcquired) DaeMeshLoader.releaseVehicleModels(rootPart);
            if (materialsAcquired) MaterialLibrary.releaseMaterials(rootPart);
        } catch (Throwable cleanupFailure) {
            Tawami.LOGGER.warn("Cleanup after failed vehicle load ({}) encountered an error",
                    rootPart, cleanupFailure);
        }
    }

    private static void bindTrackedEntity(ManagedVehicle managed, PhysicsVehicleEntity entity) {
        if (managed.entity == entity) {
            return;
        }
        if (managed.entity != null) {
            TRACKED_VEHICLES.remove(managed.entity.getId(), managed);
        }
        managed.entity = entity;
        managed.softBody.setWorldOrigin(entity.getX(), entity.getY(), entity.getZ());
    }

    private static void setActive(ManagedVehicle managed, boolean active) {
        active &= managed.entity != null;
        if (managed.active == active) {
            return;
        }
        managed.active = active;
        if (!active) {
            managed.estimatedRetainedBytes = VehicleMemoryEstimator.estimateRetainedBytes(managed.softBody);
        }
    }

    private static boolean isRemotelyDriven(PhysicsVehicleEntity entity, Entity localPlayer) {
        return entity != null && entity.hasPassengers()
                && (localPlayer == null || !entity.hasPassenger(localPlayer));
    }

    private static void setSimulating(ManagedVehicle managed, boolean simulate) {
        simulate &= managed.entity != null && managed.active;
        if (managed.simulating == simulate) {
            return;
        }
        managed.simulating = simulate;
        if (simulate) {
            TawamiClient.PHYSICS_WORLD.addVehicle(managed.softBody);
        } else {
            TawamiClient.PHYSICS_WORLD.suspendVehicle(managed.softBody);
        }
    }

    private static void enforceCacheBudget() {
        List<VehicleCachePolicy.Candidate<ManagedVehicle>> candidates = new ArrayList<>();
        for (ManagedVehicle managed : RETAINED_VEHICLES.values()) {
            // A tracked vehicle waiting for neighbouring chunks cannot be evicted:
            // doing so would reload and evict it again every tick. Only genuinely
            // untracked sleeping vehicles belong to the retained cache budget.
            if (!managed.active && managed.entity == null) {
                candidates.add(new VehicleCachePolicy.Candidate<>(
                        managed,
                        managed.estimatedRetainedBytes,
                        managed.lastUseOrder
                ));
            }
        }
        if (candidates.isEmpty()) {
            return;
        }

        var cacheConfig = TawamiConfigManager.get();
        Runtime runtime = Runtime.getRuntime();
        long heapUsed = runtime.totalMemory() - runtime.freeMemory();
        List<ManagedVehicle> evictions = VehicleCachePolicy.selectEvictions(
                candidates,
                cacheConfig.sleepingVehicleCacheBytes(),
                heapUsed,
                runtime.maxMemory(),
                cacheConfig.vehicleCache.heapHighWatermark
        );
        for (ManagedVehicle managed : evictions) {
            Tawami.LOGGER.info(
                    "Evicting sleeping vehicle {} ({}) from client cache; estimated {} MiB",
                    managed.uuid,
                    managed.rootPart,
                    Math.max(1L, managed.estimatedRetainedBytes / (1024L * 1024L))
            );
            destroyVehicle(managed);
        }
    }

    private static boolean hasRequiredChunks(ClientWorld world, SoftBodyVehicle vehicle) {
        PhysicsVehicleEntity entity = entityFor(vehicle);
        if (entity == null) {
            return false;
        }
        return hasRequiredChunks(
                entity.getBoundingBox(),
                (chunkX, chunkZ) -> world.getChunkManager().getChunk(
                        chunkX, chunkZ, ChunkStatus.FULL, false) != null
        );
    }

    @FunctionalInterface
    interface ChunkAvailability {
        boolean isLoaded(int chunkX, int chunkZ);
    }

    /**
     * Only the entity's interaction AABB determines chunk availability, not
     * the positions or velocities of detached physics nodes.
     */
    static boolean hasRequiredChunks(
            Box bounds,
            ChunkAvailability availability
    ) {
        if (!Double.isFinite(bounds.minX) || !Double.isFinite(bounds.maxX)
                || !Double.isFinite(bounds.minZ) || !Double.isFinite(bounds.maxZ)) {
            return false;
        }
        int minChunkX = MathHelper.floor(bounds.minX) >> 4;
        int minChunkZ = MathHelper.floor(bounds.minZ) >> 4;
        // Merely touching a chunk at the exclusive maximum is not overlap.
        int maxChunkX = MathHelper.floor(Math.max(bounds.minX, Math.nextDown(bounds.maxX))) >> 4;
        int maxChunkZ = MathHelper.floor(Math.max(bounds.minZ, Math.nextDown(bounds.maxZ))) >> 4;
        for (int chunkX = minChunkX; chunkX <= maxChunkX; chunkX++) {
            for (int chunkZ = minChunkZ; chunkZ <= maxChunkZ; chunkZ++) {
                if (!availability.isLoaded(chunkX, chunkZ)) {
                    return false;
                }
            }
        }
        return true;
    }

    /** The mesh names the assembled vehicle's flexbodies resolve against. */
    private static List<String> flexbodyMeshNames(SoftBodyVehicle vehicle) {
        FlexbodyContainer flex = vehicle.flexbodies;
        List<String> names = new ArrayList<>(flex.meshCount);
        for (int mesh = 0; mesh < flex.meshCount; mesh++) {
            names.add(flex.meshName[mesh]);
        }
        return names;
    }

    private static void updateEntityBounds(SoftBodyVehicle vehicle) {
        NodeContainer nodes = vehicle.nodes;
        if (nodes.count == 0 || entityFor(vehicle) == null) {
            return;
        }

        double entityX = entityFor(vehicle).getX();
        double entityY = entityFor(vehicle).getY();
        double entityZ = entityFor(vehicle).getZ();
        Box interactionBounds = computeInteractionLocalBounds(vehicle);
        Box visibilityBounds = computeCappedRenderLocalBounds(nodes, vehicle.renderBoundsMaxSpan);
        entityFor(vehicle).setBoundingBox(interactionBounds.offset(entityX, entityY, entityZ));
        entityFor(vehicle).setVisibilityBoundingBox(visibilityBounds.offset(entityX, entityY, entityZ));
    }

    /**
     * Captures the two spawn-time dimensions that must not grow with deformation.
     * The shorter authored horizontal span is the interaction-square side.  The
     * full 3-D diagonal is a rotation-safe cap for the visibility AABB.
     */
    static BoundsProfile computeBoundsProfile(NodeContainer nodes) {
        double minX = Double.POSITIVE_INFINITY;
        double minY = Double.POSITIVE_INFINITY;
        double minZ = Double.POSITIVE_INFINITY;
        double maxX = Double.NEGATIVE_INFINITY;
        double maxY = Double.NEGATIVE_INFINITY;
        double maxZ = Double.NEGATIVE_INFINITY;
        for (int node = 0; node < nodes.count; node++) {
            double x = nodes.baseX[node];
            double y = nodes.baseY[node];
            double z = nodes.baseZ[node];
            if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)) continue;
            minX = Math.min(minX, x);
            minY = Math.min(minY, y);
            minZ = Math.min(minZ, z);
            maxX = Math.max(maxX, x);
            maxY = Math.max(maxY, y);
            maxZ = Math.max(maxZ, z);
        }
        if (!Double.isFinite(minX)) {
            return new BoundsProfile(MIN_INTERACTION_BOUNDS_SIDE, MIN_RENDER_BOUNDS_SPAN);
        }

        double spanX = maxX - minX;
        double spanY = maxY - minY;
        double spanZ = maxZ - minZ;
        double interactionSide = Math.max(MIN_INTERACTION_BOUNDS_SIDE, Math.min(spanX, spanZ));
        double diagonal = Math.sqrt(square(spanX) + square(spanY) + square(spanZ));
        double renderMaxSpan = Math.max(MIN_RENDER_BOUNDS_SPAN, diagonal + RENDER_DEFORMATION_MARGIN);
        return new BoundsProfile(interactionSide, renderMaxSpan);
    }

    /** Small, yaw-invariant interaction cube centred on the cabin when possible. */
    static Box computeInteractionLocalBounds(SoftBodyVehicle vehicle) {
        NodeContainer nodes = vehicle.nodes;
        ensureBoundsScratchCapacity(nodes.count);
        double medianX = NodeContainer.medianOfFinite(nodes.renderSnapCurrX, nodes.count, boundsScratch);
        double medianY = NodeContainer.medianOfFinite(nodes.renderSnapCurrY, nodes.count, boundsScratch);
        double medianZ = NodeContainer.medianOfFinite(nodes.renderSnapCurrZ, nodes.count, boundsScratch);
        double centerX = medianX;
        double centerY = medianY;
        double centerZ = medianZ;

        float[] eye = new float[3];
        if (vehicle.cameras.sampleDriver(nodes.renderSnapCurrX, nodes.renderSnapCurrY,
                nodes.renderSnapCurrZ, nodes.count, eye)) {
            centerX = eye[0];
            centerY = eye[1];
            centerZ = eye[2];

            var refs = vehicle.cameras.refNodes();
            if (refs != null && isFiniteNode(nodes, refs.ref()) && isFiniteNode(nodes, refs.left())) {
                double lateralX = nodes.renderSnapCurrX[refs.left()] - nodes.renderSnapCurrX[refs.ref()];
                double lateralZ = nodes.renderSnapCurrZ[refs.left()] - nodes.renderSnapCurrZ[refs.ref()];
                double lateralLength = Math.sqrt(square(lateralX) + square(lateralZ));
                if (lateralLength > 1.0e-8) {
                    lateralX /= lateralLength;
                    lateralZ /= lateralLength;
                    double lateralOffset = (medianX - centerX) * lateralX + (medianZ - centerZ) * lateralZ;
                    centerX += lateralOffset * lateralX;
                    centerZ += lateralOffset * lateralZ;
                }
            }
        }

        double half = Math.max(MIN_INTERACTION_BOUNDS_SIDE, vehicle.interactionBoundsSide) * 0.5;
        return new Box(centerX - half, centerY - half, centerZ - half,
                centerX + half, centerY + half, centerZ + half);
    }

    /**
     * Full-node visibility envelope, capped around the robust median so one
     * detached node cannot keep the complete vehicle renderable indefinitely.
     */
    static Box computeCappedRenderLocalBounds(NodeContainer nodes, double maxSpan) {
        ensureBoundsScratchCapacity(nodes.count);
        double centerX = NodeContainer.medianOfFinite(nodes.renderSnapCurrX, nodes.count, boundsScratch);
        double centerY = NodeContainer.medianOfFinite(nodes.renderSnapCurrY, nodes.count, boundsScratch);
        double centerZ = NodeContainer.medianOfFinite(nodes.renderSnapCurrZ, nodes.count, boundsScratch);

        double minX = Double.POSITIVE_INFINITY;
        double minY = Double.POSITIVE_INFINITY;
        double minZ = Double.POSITIVE_INFINITY;
        double maxX = Double.NEGATIVE_INFINITY;
        double maxY = Double.NEGATIVE_INFINITY;
        double maxZ = Double.NEGATIVE_INFINITY;
        for (int node = 0; node < nodes.count; node++) {
            double x = nodes.renderSnapCurrX[node];
            double y = nodes.renderSnapCurrY[node];
            double z = nodes.renderSnapCurrZ[node];
            if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)) {
                continue;
            }
            minX = Math.min(minX, x);
            minY = Math.min(minY, y);
            minZ = Math.min(minZ, z);
            maxX = Math.max(maxX, x);
            maxY = Math.max(maxY, y);
            maxZ = Math.max(maxZ, z);
        }

        if (!Double.isFinite(minX)) {
            minX = maxX = centerX;
            minY = maxY = centerY;
            minZ = maxZ = centerZ;
        }
        double half = Math.max(MIN_RENDER_BOUNDS_SPAN, maxSpan) * 0.5;
        if (maxX - minX > half * 2.0) { minX = centerX - half; maxX = centerX + half; }
        if (maxY - minY > half * 2.0) { minY = centerY - half; maxY = centerY + half; }
        if (maxZ - minZ > half * 2.0) { minZ = centerZ - half; maxZ = centerZ + half; }
        return new Box(minX, minY, minZ, maxX, maxY, maxZ);
    }

    private static boolean isFiniteNode(NodeContainer nodes, int node) {
        return 0 <= node && node < nodes.count
                && Float.isFinite(nodes.renderSnapCurrX[node])
                && Float.isFinite(nodes.renderSnapCurrY[node])
                && Float.isFinite(nodes.renderSnapCurrZ[node]);
    }

    private static void ensureBoundsScratchCapacity(int nodeCount) {
        if (boundsScratch.length < nodeCount) {
            boundsScratch = new float[Math.max(nodeCount, boundsScratch.length * 2)];
        }
    }

    private static double square(double value) {
        return value * value;
    }

    private static void clearVehicles() {
        LOAD_FAILURES.clear();
        if (RETAINED_VEHICLES.isEmpty()) {
            TRACKED_VEHICLES.clear();
            return;
        }

        for (ManagedVehicle managed : new ArrayList<>(RETAINED_VEHICLES.values())) {
            destroyVehicle(managed);
        }
        TRACKED_VEHICLES.clear();
        RETAINED_VEHICLES.clear();
    }

    private static void destroyVehicle(ManagedVehicle managed) {
        BY_SIMULATION.remove(managed.softBody);
        RETAINED_VEHICLES.remove(managed.uuid, managed);
        if (managed.entity != null) {
            TRACKED_VEHICLES.remove(managed.entity.getId(), managed);
        }
        managed.active = false;
        managed.simulating = false;
        SoftBodyVehicle vehicle = managed.softBody;
        DaeMeshLoader.releaseVehicleModels(vehicle.flexbodies.vehicleNamespace);
        MaterialLibrary.releaseMaterials(vehicle.flexbodies.vehicleNamespace);
        FlexbodyGpuStore.release(vehicle.flexbodies);
        TawamiClient.PHYSICS_WORLD.removeVehicle(vehicle);
        managed.entity = null;
    }

    public static SoftBodyVehicle getVehicle(int entityId) {
        ManagedVehicle managed = TRACKED_VEHICLES.get(entityId);
        return managed != null && managed.active ? managed.softBody : null;
    }

    /** Closest active tracked vehicle to {@code reference}, or null when none is in range. */
    public static SoftBodyVehicle nearestVehicle(Entity reference, double maxDistance) {
        if (reference == null || !(maxDistance > 0.0)) return null;
        double bestSquared = maxDistance * maxDistance;
        SoftBodyVehicle nearest = null;
        for (ManagedVehicle managed : TRACKED_VEHICLES.values()) {
            PhysicsVehicleEntity entity = managed.entity;
            if (!managed.active || entity == null || entity.isRemoved()
                    || entity.getWorld() != reference.getWorld()) continue;
            double distanceSquared = entity.squaredDistanceTo(reference);
            if (distanceSquared <= bestSquared) {
                bestSquared = distanceSquared;
                nearest = managed.softBody;
            }
        }
        return nearest;
    }

    public record LatchTarget(SoftBodyVehicle vehicle, SoftBodyVehicle.LatchHandle handle,
                              LatchTrigger.Volume volume, LatchTrigger trigger) {
        public void toggle() {
            if (trigger == null) vehicle.queueLatchToggle(handle);
            else vehicle.queueLatchToggle(trigger);
        }
    }

    public static List<LatchTarget> latchTargets(Entity player, float tickDelta) {
        List<LatchTarget> targets = new ArrayList<>();
        float[] position = new float[3];
        for (ManagedVehicle managed : TRACKED_VEHICLES.values()) {
            PhysicsVehicleEntity entity = managed.entity;
            if (!managed.active || entity == null || entity.isRemoved()
                    || entity.getWorld() != player.getWorld()
                    || (entity.hasPassengers() && !entity.hasPassenger(player))) continue;
            SoftBodyVehicle vehicle = managed.softBody;
            if (vehicle.latchHandles().isEmpty() && vehicle.latchTriggers().isEmpty()) continue;
            Vec3d origin = getRenderedEntityOrigin(entity, tickDelta);
            for (SoftBodyVehicle.LatchHandle handle : vehicle.latchHandles()) {
                Vector3d center = latchNodePosition(vehicle, entity, origin, handle.node(), tickDelta, position);
                targets.add(new LatchTarget(vehicle, handle, LatchTrigger.Volume.sphere(center, handle.radius(), null), null));
            }
            for (LatchTrigger trigger : vehicle.latchTriggers()) {
                var ref = latchNodePosition(vehicle, entity, origin, trigger.refNode(), tickDelta, position);
                var x = latchNodePosition(vehicle, entity, origin, trigger.xNode(), tickDelta, position);
                var y = latchNodePosition(vehicle, entity, origin, trigger.yNode(), tickDelta, position);
                var volume = trigger.volume(ref, x, y);
                if (volume != null) targets.add(new LatchTarget(vehicle, trigger.handle(), volume, trigger));
            }
        }
        return targets;
    }

    private static Vector3d latchNodePosition(SoftBodyVehicle vehicle, PhysicsVehicleEntity entity,
                                             Vec3d origin, int node, float tickDelta, float[] out) {
        if (vehicle.renderTimeline.sampleNodeAtTickDeltaRelativeTo(
                tickDelta, node, origin.x, origin.y, origin.z, out)) {
            return new Vector3d(origin.x + out[0], origin.y + out[1], origin.z + out[2]);
        }
        NodeContainer nodes = vehicle.nodes;
        return new Vector3d(
                entity.getX() + interpolate(nodes.renderSnapPrevX[node], nodes.renderSnapCurrX[node], tickDelta),
                entity.getY() + interpolate(nodes.renderSnapPrevY[node], nodes.renderSnapCurrY[node], tickDelta),
                entity.getZ() + interpolate(nodes.renderSnapPrevZ[node], nodes.renderSnapCurrZ[node], tickDelta));
    }

    public static void initRenderHooks() {
        // Iris renders its shadow map when vanilla enters renderSky(), before
        // Fabric's BEFORE_ENTITIES event. Prepare skinning at START so shadow
        // and main entity passes consume the same frame's node positions.
        WorldRenderEvents.START.register(context -> {
            MinecraftClient client = MinecraftClient.getInstance();
            if (client.world == null || TRACKED_VEHICLES.isEmpty()) {
                return;
            }

            float tickDelta = context.tickCounter().getTickDelta(true);
            // World time and tickDelta freeze when paused, but our physics
            // keeps publishing snapshots. Give each render frame a fresh key
            // so GPU skinning consumes them even while the world is paused.
            long renderMoment = ++renderFrameSequence;

            for (ManagedVehicle managed : TRACKED_VEHICLES.values()) {
                if (!managed.active) {
                    continue;
                }
                SoftBodyVehicle vehicle = managed.softBody;
                FlexbodyContainer flex = vehicle.flexbodies;
                NodeContainer nodes = vehicle.nodes;

                if (!flex.isSkinningBound) {
                    FlexbodyBindingUtil.performBinding(flex, vehicle);
                }
                if (flex.totalVertexCount == 0 || nodes.count == 0) {
                    continue;
                }
                int renderNodeCount = vehicle.props.renderNodeCount(nodes.count);
                ComputeSkinningPipeline skinning = FlexbodyGpuStore.pipelineFor(flex);
                if (!skinning.isReady() && !skinning.init(flex, renderNodeCount)) {
                    continue;
                }

                ensureInterpolationCapacity(renderNodeCount);
                Vec3d renderedEntityOrigin = getRenderedEntityOrigin(entityFor(vehicle), tickDelta);
                boolean sampledTimeline = vehicle.renderTimeline.sampleAtTickDeltaRelativeTo(
                        tickDelta,
                        renderedEntityOrigin.x,
                        renderedEntityOrigin.y,
                        renderedEntityOrigin.z,
                        sharedInterpX,
                        sharedInterpY,
                        sharedInterpZ,
                        nodes.count
                );
                if (!sampledTimeline) {
                    for (int node = 0; node < nodes.count; node++) {
                        sharedInterpX[node] = interpolate(
                                nodes.renderSnapPrevX[node],
                                nodes.renderSnapCurrX[node],
                                tickDelta
                        );
                        sharedInterpY[node] = interpolate(
                                nodes.renderSnapPrevY[node],
                                nodes.renderSnapCurrY[node],
                                tickDelta
                        );
                        sharedInterpZ[node] = interpolate(
                                nodes.renderSnapPrevZ[node],
                                nodes.renderSnapCurrZ[node],
                                tickDelta
                        );
                    }
                    WheelVisualInterpolation.applySeparate(
                            vehicle.wheels,
                            nodes.count,
                            nodes.renderSnapPrevX,
                            nodes.renderSnapPrevY,
                            nodes.renderSnapPrevZ,
                            nodes.renderSnapCurrX,
                            nodes.renderSnapCurrY,
                            nodes.renderSnapCurrZ,
                            tickDelta,
                            sharedInterpX,
                            sharedInterpY,
                            sharedInterpZ
                    );
                    offsetNodesFromCurrentToRenderedOrigin(
                            entityFor(vehicle).getPos(),
                            renderedEntityOrigin,
                            sharedInterpX,
                            sharedInterpY,
                            sharedInterpZ,
                            nodes.count
                    );
                }

                PropRuntime.appendRenderNodes(
                        vehicle.props, vehicle, sharedInterpX, sharedInterpY, sharedInterpZ, nodes.count);

                skinning.updateGpuSkinning(
                        sharedInterpX,
                        sharedInterpY,
                        sharedInterpZ,
                        renderNodeCount,
                        renderMoment
                );
            }
        });
    }

    private static float interpolate(double previous, double current, float tickDelta) {
        return (float) (previous + (current - previous) * tickDelta);
    }

    /**
     * Matches WorldRenderer.renderEntity exactly. Entity#getLerpedPos uses the
     * prevX/Y/Z fields instead, which are not the origin of the entity matrix.
     */
    public static Vec3d getRenderedEntityOrigin(Entity entity, float tickDelta) {
        return new Vec3d(
                MathHelper.lerp((double) tickDelta, entity.lastRenderX, entity.getX()),
                MathHelper.lerp((double) tickDelta, entity.lastRenderY, entity.getY()),
                MathHelper.lerp((double) tickDelta, entity.lastRenderZ, entity.getZ())
        );
    }

    private static void offsetNodesFromCurrentToRenderedOrigin(
            Vec3d currentOrigin,
            Vec3d renderedOrigin,
            float[] x,
            float[] y,
            float[] z,
            int count
    ) {
        float offsetX = (float) (currentOrigin.x - renderedOrigin.x);
        float offsetY = (float) (currentOrigin.y - renderedOrigin.y);
        float offsetZ = (float) (currentOrigin.z - renderedOrigin.z);
        for (int node = 0; node < count; node++) {
            x[node] += offsetX;
            y[node] += offsetY;
            z[node] += offsetZ;
        }
    }

    private static void ensureInterpolationCapacity(int nodeCount) {
        if (nodeCount <= sharedInterpX.length) {
            return;
        }
        sharedInterpX = Utility.expand(sharedInterpX, nodeCount);
        sharedInterpY = Utility.expand(sharedInterpY, nodeCount);
        sharedInterpZ = Utility.expand(sharedInterpZ, nodeCount);
    }
}
