package me.mzy.tawami.simulation.physics;

import java.util.List;
import java.util.stream.IntStream;

/**
 * Collision pipeline shared by every vehicle in a {@link PhysicsWorld}.
 *
 * Owns the concrete algorithms that were previously spread across the physics
 * world scheduler and the per-vehicle class:
 * <ul>
 *     <li>soft-body contact candidate generation (triangle vs node, fed by the
 *     chunk broad-phase),</li>
 *     <li>the batched resolution of cached soft-body contacts (former
 *     {@code PhysicsWorld.solveCachedContacts}/{@code resolveSingleContact}), and</li>
 *     <li>Minecraft environment collision resolution from a {@link VoxelSnapshot}.</li>
 * </ul>
 *
 * The per-vehicle methods are invoked by {@code PhysicsWorld} inside its
 * per-vehicle parallel phases, so this pipeline must not keep per-vehicle
 * scratch state; candidate tasks own their reusable buffers.
 * No Minecraft world access happens here, which keeps
 * these calls safe on the pure-physics thread.
 */
public final class CollisionPipeline {
    static final float SOFT_CONTACT_THICKNESS = 0.025f;
    static final double SOFT_BROADPHASE_MARGIN = SOFT_CONTACT_THICKNESS + PhysicsWorld.KINDA_SMALL_NUMBER;
    private static final float SOFT_CONTACT_BARYCENTRIC_TOLERANCE = 0.01f;
    static final int NARROW_STAT_BITS = 21;
    static final long NARROW_STAT_MASK = (1L << NARROW_STAT_BITS) - 1L;

    /** Smooth S-curve ramp climb: peak lift speed, bounded acceleration, tracking gain and drag. */
    private static final double RAMP_LIFT_MAX_SPEED = 6.0;
    private static final double RAMP_LIFT_MAX_ACCEL = 80.0;
    private static final double RAMP_LIFT_STIFFNESS = 40.0;
    private static final double RAMP_LIFT_HORIZONTAL_DRAG = 4.0;
    private static final double RAMP_LIFT_CLEARANCE = 0.002;

    private final VoxelSnapshot voxelSnapshot;
    private final SoftBodyCollisionManager collisionManager;
    private final SoftContactMode softContactMode;
    // Owned by the entire soft-contact stage, not by a per-vehicle/candidate task.
    private final SoftContactResults contactResults;
    private final boolean honorAttachedCouplers;
    private SoftContactDiagnostics contactDiagnostics;
    private volatile float contactRelaxation = 1.0f;

    public float contactRelaxation() {
        return contactRelaxation;
    }

    public void setContactRelaxation(float relaxation) {
        if (Float.isFinite(relaxation)) {
            contactRelaxation = Math.max(0.05f, Math.min(1.0f, relaxation));
        }
    }
    private boolean observeInterVehicleResponses;
    private int observedInterVehicleResponses;
    private boolean observedParallelDetection;

    enum SoftContactMode {
        COLORED(0), BUFFERED_SERIAL(0), BUFFERED_PARALLEL_512(512), BUFFERED_PARALLEL_1024(1024);

        final int blockSize;

        SoftContactMode(int blockSize) {
            this.blockSize = blockSize;
        }

        static SoftContactMode configured() {
            return switch (System.getProperty("tawami.collisionSolver", "parallel512")) {
                case "baseline" -> COLORED;
                case "serial" -> BUFFERED_SERIAL;
                case "parallel512" -> BUFFERED_PARALLEL_512;
                case "parallel1024" -> BUFFERED_PARALLEL_1024;
                default -> throw new IllegalArgumentException("Unknown tawami.collisionSolver mode");
            };
        }
    }

    public CollisionPipeline(VoxelSnapshot voxelSnapshot,
                             SoftBodyCollisionManager collisionManager) {
        this(voxelSnapshot, collisionManager, SoftContactMode.configured());
    }

    CollisionPipeline(VoxelSnapshot voxelSnapshot, SoftBodyCollisionManager collisionManager,
                      SoftContactMode softContactMode) {
        this(voxelSnapshot, collisionManager, softContactMode, true);
    }

    /** The opt-out exists only for diagnostic comparison with the pre-fix resolver. */
    CollisionPipeline(VoxelSnapshot voxelSnapshot, SoftBodyCollisionManager collisionManager,
                      SoftContactMode softContactMode, boolean honorAttachedCouplers) {
        this.voxelSnapshot = voxelSnapshot;
        this.collisionManager = collisionManager;
        this.softContactMode = softContactMode;
        this.honorAttachedCouplers = honorAttachedCouplers;
        this.contactResults = softContactMode == SoftContactMode.COLORED ? null : new SoftContactResults();
    }

    boolean requiresContactColoring() {
        return softContactMode == SoftContactMode.COLORED;
    }

    /** Configure only at a quiescent stage boundary; disabled in ordinary play. */
    void setContactDiagnostics(SoftContactDiagnostics diagnostics) {
        contactDiagnostics = diagnostics;
    }

    void observeInterVehicleResponses(boolean enabled) {
        observeInterVehicleResponses = enabled;
    }

    int observedInterVehicleResponses() { return observedInterVehicleResponses; }
    boolean observedParallelDetection() { return observedParallelDetection; }

    /**
     * Evaluate cached soft-body contacts batch by batch, then commit the
     * accumulated node deltas once so every contact observes the same state.
     */
    public long solveSoftBodyContacts(List<SoftBodyVehicle> activeVehicles, float dt) {
        if (honorAttachedCouplers) {
            for (SoftBodyVehicle vehicle : activeVehicles) vehicle.couplers.prepareSelfCollisionMask();
        }
        if (contactDiagnostics != null) contactDiagnostics.beginStep(collisionManager.contactCount.get());
        if (!requiresContactColoring()) return solveBufferedContacts(activeVehicles, dt);
        final int PARALLEL_THRESHOLD = 1024;
        long narrowStats = 0L;

        for (SoftBodyVehicle vehicle : activeVehicles) {
            vehicle.nodes.clearCollisionDeltas();
        }

        for (int b = 0; b < collisionManager.activeBatchCount; b++) {
            int currentBatchSize = collisionManager.batchSize[b];
            if (currentBatchSize == 0) continue;

            final int batchIndex = b;

            if (!canSolveBatchInParallel(b, currentBatchSize, PARALLEL_THRESHOLD)) {
                for (int idx = 0; idx < currentBatchSize; idx++) {
                    int contactId = collisionManager.batches[batchIndex][idx];
                    narrowStats += packNarrowResult(resolveSingleContact(contactId, dt));
                }
            } else {
                narrowStats += IntStream.range(0, currentBatchSize).parallel().mapToLong(idx -> {
                    int contactId = collisionManager.batches[batchIndex][idx];
                    return packNarrowResult(resolveSingleContact(contactId, dt));
                }).sum();
            }
        }
        for (SoftBodyVehicle vehicle : activeVehicles) {
            vehicle.nodes.applyCollisionDeltas();
        }
        return narrowStats;
    }

    private long solveBufferedContacts(List<SoftBodyVehicle> activeVehicles, float dt) {
        int count = collisionManager.contactCount.get();
        if (count < 0 || count > SoftBodyCollisionManager.MAX_CONTACTS) {
            throw new IllegalStateException("Invalid soft-contact count: " + count);
        }
        long stats;
        int blockSize = softContactMode.blockSize;
        if (observeInterVehicleResponses) {
            observedInterVehicleResponses = 0;
            observedParallelDetection = blockSize != 0 && count >= 2048;
        }
        if (blockSize == 0 || count < 2048) {
            stats = detectContactRange(0, count, dt);
        } else {
            int taskCount = (count + blockSize - 1) / blockSize;
            stats = IntStream.range(0, taskCount).parallel().mapToLong(task ->
                    detectContactRange(task * blockSize, Math.min(count, (task + 1) * blockSize), dt)).sum();
        }
        // Detection must finish successfully before any shared node delta is touched.
        for (SoftBodyVehicle vehicle : activeVehicles) vehicle.nodes.clearCollisionDeltas();
        int swept = 0;
        for (int id = 0; id < count; id++) {
            if (contactResults.result[id] != 2) continue;
            if (observeInterVehicleResponses && collisionManager.contactNodeVeh[id] != collisionManager.contactTriVeh[id]) {
                observedInterVehicleResponses++;
            }
            contactResults.accumulate(id, collisionManager);
            if (contactResults.swept[id]) swept++;
        }
        collisionManager.sweptResolvedCount.addAndGet(swept);
        for (SoftBodyVehicle vehicle : activeVehicles) vehicle.nodes.applyCollisionDeltas();
        return stats;
    }

    private long detectContactRange(int start, int end, float dt) {
        long stats = 0L;
        for (int id = start; id < end; id++) {
            int result = resolveSingleContact(id, dt, contactResults);
            contactResults.result[id] = (byte) result;
            stats += packNarrowResult(result);
        }
        return stats;
    }

    static boolean canSolveBatchInParallel(int batchIndex, int batchSize, int parallelThreshold) {
        return batchIndex != SoftBodyCollisionManager.OVERFLOW_BATCH_INDEX
                && batchSize >= parallelThreshold;
    }

    /** Detect only the completed historical segment. The worker owns contact state and batch slots. */
    long prepareDelayedContacts(CollisionGeometrySnapshot snapshot, DelayedContactBatch batch,
                                 float dt, long step) {
        if (requiresContactColoring()) throw new IllegalStateException("Delayed prototype requires buffered mode");
        int count = collisionManager.contactCount.get();
        batch.beginStep(count, step);
        batch.candidateGeneration = collisionManager.delayedCandidateGeneration;
        if (count < 2048) return prepareDelayedRange(0, count, snapshot, batch, dt);
        int tasks = (count + 511) / 512;
        return IntStream.range(0, tasks).parallel().mapToLong(task -> prepareDelayedRange(
                task * 512, Math.min(count, (task + 1) * 512), snapshot, batch, dt)).sum();
    }

    private long prepareDelayedRange(int start, int end, CollisionGeometrySnapshot snapshot,
                                      DelayedContactBatch batch, float dt) {
        long stats = 0;
        for (int id = start; id < end; id++) stats += packNarrowResult(
                resolveSingleContact(id, dt, null, snapshot, batch));
        return stats;
    }

    /** Only previously discovered contacts are visited; there is no live all-candidate detection pass. */
    long applyDelayedContacts(List<SoftBodyVehicle> vehicles, DelayedContactBatch batch,
                               float dt, long step) {
        if (requiresContactColoring()) throw new IllegalStateException("Delayed prototype requires buffered mode");
        if (!batch.consume(step)) return 0L;
        if (batch.candidateGeneration != collisionManager.delayedCandidateGeneration
                || batch.count != collisionManager.contactCount.get()) {
            throw new IllegalStateException("Candidates changed between historical detection and application");
        }
        collisionManager.sweptResolvedCount.set(0);
        for (SoftBodyVehicle vehicle : vehicles) {
            vehicle.couplers.prepareSelfCollisionMask();
            vehicle.nodes.clearCollisionDeltas();
        }
        long stats = 0;
        int swept = 0;
        for (int id = 0; id < batch.count; id++) {
            if (!batch.active[id]) continue;
            SoftBodyVehicle point = collisionManager.contactNodeVeh[id], triangle = collisionManager.contactTriVeh[id];
            int p = collisionManager.contactNodeId[id];
            int a = collisionManager.contactTriA[id], b = collisionManager.contactTriB[id], c = collisionManager.contactTriC[id];
            if (point.collisionResetRevision != batch.pointRevision[id]
                    || triangle.collisionResetRevision != batch.triangleRevision[id]
                    || p >= point.nodes.count || a >= triangle.nodes.count || b >= triangle.nodes.count || c >= triangle.nodes.count
                    || (honorAttachedCouplers && point == triangle && point.couplers.suppressesSelfCollision(p))) {
                batch.invalidCount++;
                batch.active[id] = false;
                collisionManager.clearContactState(id);
                continue;
            }
            NodeContainer tn = triangle.nodes;
            float bx = tn.posX[b] - tn.posX[a], by = tn.posY[b] - tn.posY[a], bz = tn.posZ[b] - tn.posZ[a];
            float cx = tn.posX[c] - tn.posX[a], cy = tn.posY[c] - tn.posY[a], cz = tn.posZ[c] - tn.posZ[a];
            float nx = by * cz - bz * cy, ny = bz * cx - bx * cz, nz = bx * cy - by * cx;
            float lengthSq = nx * nx + ny * ny + nz * nz;
            if (!(lengthSq >= PhysicsWorld.KINDA_SMALL_NUMBER) || !Float.isFinite(lengthSq)) {
                batch.invalidCount++; batch.active[id] = false; collisionManager.clearContactState(id); continue;
            }
            float scale = batch.side[id] / (float) Math.sqrt(lengthSq);
            nx *= scale; ny *= scale; nz *= scale;
            // A severely turned/folded face cannot safely reuse its historical side.
            // Drop this one active constraint; do not trigger a global live search.
            if (nx * batch.nx[id] + ny * batch.ny[id] + nz * batch.nz[id] < 0.0f) {
                batch.invalidCount++; batch.active[id] = false; collisionManager.clearContactState(id); continue;
            }
            batch.nx[id] = nx; batch.ny[id] = ny; batch.nz[id] = nz;

            // Preparation found a contact on the historical segment. Internal
            // integration and earlier contact projections can move its point
            // tangentially, so ordinary contacts must qualify on the current
            // finite face and impulses must act at its current projected point.
            NodeContainer pn = point.nodes;
            float px = (float) (point.entityX - triangle.entityX) + pn.posX[p] - tn.posX[a];
            float py = (float) (point.entityY - triangle.entityY) + pn.posY[p] - tn.posY[a];
            float pz = (float) (point.entityZ - triangle.entityZ) + pn.posZ[p] - tn.posZ[a];
            float d00 = bx * bx + by * by + bz * bz;
            float d01 = bx * cx + by * cy + bz * cz;
            float d11 = cx * cx + cy * cy + cz * cz;
            float denom = d00 * d11 - d01 * d01;
            if (!(denom >= PhysicsWorld.KINDA_SMALL_NUMBER) || !Float.isFinite(denom)) {
                batch.invalidCount++; batch.active[id] = false; collisionManager.clearContactState(id); continue;
            }
            // Dot products with the edges already remove the normal component.
            float d20 = px * bx + py * by + pz * bz;
            float d21 = px * cx + py * cy + pz * cz;
            float invDenom = 1.0f / denom;
            float wB = (d11 * d20 - d01 * d21) * invDenom;
            float wC = (d00 * d21 - d01 * d20) * invDenom;
            float wA = 1.0f - wB - wC;
            if (!Float.isFinite(wA) || !Float.isFinite(wB) || !Float.isFinite(wC)) {
                batch.invalidCount++; batch.active[id] = false; collisionManager.clearContactState(id); continue;
            }
            float tolerance = -SOFT_CONTACT_BARYCENTRIC_TOLERANCE;
            if (wA >= tolerance && wB >= tolerance && wC >= tolerance) {
                batch.weightA[id] = wA; batch.weightB[id] = wB; batch.weightC[id] = wC;
            } else if (!batch.swept[id]) {
                batch.invalidCount++; batch.active[id] = false; collisionManager.clearContactState(id); continue;
            }
            // A historical swept hit can leave the finite face before apply.
            // Preserve its TOI weights as the existing CCD fallback: rejecting
            // it would lose a proven crossing. This fallback still has the
            // historical lever-arm limitation; do not extrapolate negative
            // material/mass weights beyond the current triangle instead.
            float penetration = delayedPenetration(id, batch);
            if (!Float.isFinite(penetration)) {
                batch.invalidCount++;
                batch.active[id] = false;
                collisionManager.clearContactState(id);
                continue;
            }
            if (penetration <= 0.0f) { contactResults.result[id] = 1; continue; }
            int result = resolveContactResponse(id, dt, contactResults, batch.nx[id], batch.ny[id], batch.nz[id],
                    batch.side[id], penetration, batch.weightA[id], batch.weightB[id], batch.weightC[id], batch.swept[id]);
            contactResults.result[id] = (byte) result;
            stats += packNarrowResult(result);
            if (result == 2) {
                batch.appliedCount++;
                if (batch.swept[id]) swept++;
                batch.maxPush = Math.max(batch.maxPush, batch.swept[id] ? penetration : Math.min(penetration, 0.17f));
                // Only the active contact is projected. Later contacts observe these
                // updated positions/velocities instead of summing stale full pushes.
                contactResults.accumulate(id, collisionManager);
                point.nodes.applyCollisionDelta(p);
                triangle.nodes.applyCollisionDelta(a);
                triangle.nodes.applyCollisionDelta(b);
                triangle.nodes.applyCollisionDelta(c);
            }
        }
        collisionManager.sweptResolvedCount.addAndGet(swept);
        if (batch.collectMetrics) {
            for (int id = 0; id < batch.count; id++) if (batch.active[id]) {
                batch.maxResidual = Math.max(batch.maxResidual, Math.max(0.0f, delayedPenetration(id, batch)));
            }
        }
        return stats;
    }

    private float delayedPenetration(int id, DelayedContactBatch batch) {
        SoftBodyVehicle point = collisionManager.contactNodeVeh[id], triangle = collisionManager.contactTriVeh[id];
        int p = collisionManager.contactNodeId[id];
        int a = collisionManager.contactTriA[id], b = collisionManager.contactTriB[id], c = collisionManager.contactTriC[id];
        NodeContainer pn = point.nodes, tn = triangle.nodes;
        float px = (float) (point.entityX - triangle.entityX) + pn.posX[p] - tn.posX[a]
                - batch.weightB[id] * (tn.posX[b] - tn.posX[a]) - batch.weightC[id] * (tn.posX[c] - tn.posX[a]);
        float py = (float) (point.entityY - triangle.entityY) + pn.posY[p] - tn.posY[a]
                - batch.weightB[id] * (tn.posY[b] - tn.posY[a]) - batch.weightC[id] * (tn.posY[c] - tn.posY[a]);
        float pz = (float) (point.entityZ - triangle.entityZ) + pn.posZ[p] - tn.posZ[a]
                - batch.weightB[id] * (tn.posZ[b] - tn.posZ[a]) - batch.weightC[id] * (tn.posZ[c] - tn.posZ[a]);
        float thickness = batch.swept[id] ? SOFT_CONTACT_THICKNESS : collisionManager.contactThickness[id];
        return thickness - (px * batch.nx[id] + py * batch.ny[id] + pz * batch.nz[id]);
    }

    private static long packNarrowResult(int result) {
        long aabbPassed = result == 1 || result == 2 ? 1L : 0L;
        long resolved = result == 2 ? 1L : 0L;
        long certificateSkipped = result == 3 ? 1L : 0L;
        return (certificateSkipped << (NARROW_STAT_BITS * 2))
                | (resolved << NARROW_STAT_BITS)
                | aabbPassed;
    }

    /**
     * Resolve one node-vs-triangle soft-body contact in triangle-local coordinates.
     */
    private int resolveSingleContact(int contactId, float dt) {
        return resolveSingleContact(contactId, dt, null);
    }

    private int resolveSingleContact(int contactId, float dt, SoftContactResults output) {
        return resolveSingleContact(contactId, dt, output, null, null);
    }

    private int resolveSingleContact(int contactId, float dt, SoftContactResults output,
                                      CollisionGeometrySnapshot snapshot, DelayedContactBatch delayed) {
        SoftBodyVehicle nVeh = collisionManager.contactNodeVeh[contactId];
        int nHit = collisionManager.contactNodeId[contactId];

        SoftBodyVehicle tVeh = collisionManager.contactTriVeh[contactId];
        if (honorAttachedCouplers && nVeh == tVeh && (snapshot == null
                ? nVeh.couplers.suppressesSelfCollision(nHit) : snapshot.suppressesSelfCollision(nVeh, nHit))) {
            collisionManager.clearContactState(contactId);
            return 0;
        }
        int nA = collisionManager.contactTriA[contactId];
        int nB = collisionManager.contactTriB[contactId];
        int nC = collisionManager.contactTriC[contactId];

        NodeContainer nNodes = snapshot == null ? nVeh.nodes : snapshot.nodes(nVeh);
        NodeContainer tNodes = snapshot == null ? tVeh.nodes : snapshot.nodes(tVeh);
        float entityDeltaX = (float) (snapshot == null ? nVeh.entityX - tVeh.entityX
                : snapshot.entityX(nVeh) - snapshot.entityX(tVeh));
        float entityDeltaY = (float) (snapshot == null ? nVeh.entityY - tVeh.entityY
                : snapshot.entityY(nVeh) - snapshot.entityY(tVeh));
        float entityDeltaZ = (float) (snapshot == null ? nVeh.entityZ - tVeh.entityZ
                : snapshot.entityZ(nVeh) - snapshot.entityZ(tVeh));

        float ax = tNodes.posX[nA], ay = tNodes.posY[nA], az = tNodes.posZ[nA];
        float bx = tNodes.posX[nB], by = tNodes.posY[nB], bz = tNodes.posZ[nB];
        float cx = tNodes.posX[nC], cy = tNodes.posY[nC], cz = tNodes.posZ[nC];

        float pX = entityDeltaX + nNodes.posX[nHit];
        float pY = entityDeltaY + nNodes.posY[nHit];
        float pZ = entityDeltaZ + nNodes.posZ[nHit];

        float pax = pX - ax, pay = pY - ay, paz = pZ - az;
        float bax = bx - ax, bay = by - ay, baz = bz - az;
        float cax = cx - ax, cay = cy - ay, caz = cz - az;
        if (collisionManager.separationCertificateStillValid(contactId,
                pax, pay, paz, bax, bay, baz, cax, cay, caz)
                && (snapshot == null || collisionManager.separationCertificateStillValid(contactId,
                entityDeltaX + nNodes.prevPosX[nHit] - tNodes.prevPosX[nA],
                entityDeltaY + nNodes.prevPosY[nHit] - tNodes.prevPosY[nA],
                entityDeltaZ + nNodes.prevPosZ[nHit] - tNodes.prevPosZ[nA],
                tNodes.prevPosX[nB] - tNodes.prevPosX[nA],
                tNodes.prevPosY[nB] - tNodes.prevPosY[nA],
                tNodes.prevPosZ[nB] - tNodes.prevPosZ[nA],
                tNodes.prevPosX[nC] - tNodes.prevPosX[nA],
                tNodes.prevPosY[nC] - tNodes.prevPosY[nA],
                tNodes.prevPosZ[nC] - tNodes.prevPosZ[nA]))) {
            return 3;
        }

        float abx = bax, aby = bay, abz = baz;
        float acx = cax, acy = cay, acz = caz;
        float nx = aby * acz - abz * acy;
        float ny = abz * acx - abx * acz;
        float nz = abx * acy - aby * acx;

        float nLenSq = nx * nx + ny * ny + nz * nz;
        if (nLenSq < PhysicsWorld.KINDA_SMALL_NUMBER) {
            collisionManager.invalidateSeparationCertificate(contactId);
            return 1;
        }

        float prevAx = tNodes.prevPosX[nA], prevAy = tNodes.prevPosY[nA], prevAz = tNodes.prevPosZ[nA];
        float prevAbx = tNodes.prevPosX[nB] - prevAx;
        float prevAby = tNodes.prevPosY[nB] - prevAy;
        float prevAbz = tNodes.prevPosZ[nB] - prevAz;
        float prevAcx = tNodes.prevPosX[nC] - prevAx;
        float prevAcy = tNodes.prevPosY[nC] - prevAy;
        float prevAcz = tNodes.prevPosZ[nC] - prevAz;
        float prevNx = prevAby * prevAcz - prevAbz * prevAcy;
        float prevNy = prevAbz * prevAcx - prevAbx * prevAcz;
        float prevNz = prevAbx * prevAcy - prevAby * prevAcx;
        float prevApx = entityDeltaX + nNodes.prevPosX[nHit] - prevAx;
        float prevApy = entityDeltaY + nNodes.prevPosY[nHit] - prevAy;
        float prevApz = entityDeltaZ + nNodes.prevPosZ[nHit] - prevAz;
        float prevSignedVolume = prevApx * prevNx + prevApy * prevNy + prevApz * prevNz;
        float currentSignedVolume = pax * nx + pay * ny + paz * nz;
        float storedSide = snapshot == null ? collisionManager.contactSide(contactId)
                : collisionManager.contactSide(contactId, snapshot.resetRevision(nVeh), snapshot.resetRevision(tVeh));
        float pushDir = storedSide != 0.0f
                ? storedSide
                : (prevSignedVolume != 0.0f
                ? (prevSignedVolume > 0.0f ? 1.0f : -1.0f)
                : (currentSignedVolume >= 0.0f ? 1.0f : -1.0f));
        boolean crossedChosenSide = prevSignedVolume * pushDir > 0.0f
                && currentSignedVolume * pushDir <= 0.0f;

        float queryThickness = delayed == null ? SOFT_CONTACT_THICKNESS : SOFT_CONTACT_THICKNESS + 0.005f;
        float minX = Math.min(ax, Math.min(bx, cx)) - queryThickness;
        float maxX = Math.max(ax, Math.max(bx, cx)) + queryThickness;
        float minY = Math.min(ay, Math.min(by, cy)) - queryThickness;
        float maxY = Math.max(ay, Math.max(by, cy)) + queryThickness;
        float minZ = Math.min(az, Math.min(bz, cz)) - queryThickness;
        float maxZ = Math.max(az, Math.max(bz, cz)) + queryThickness;
        boolean currentAabbPassed = pX >= minX && pX <= maxX
                && pY >= minY && pY <= maxY && pZ >= minZ && pZ <= maxZ;
        float sweptHitTime = -1.0f;
        if (!currentAabbPassed || crossedChosenSide) {
            sweptHitTime = sweptPointTriangleHitTime(
                    entityDeltaX + nNodes.prevPosX[nHit],
                    entityDeltaY + nNodes.prevPosY[nHit],
                    entityDeltaZ + nNodes.prevPosZ[nHit],
                    tNodes.prevPosX[nA], tNodes.prevPosY[nA], tNodes.prevPosZ[nA],
                    tNodes.prevPosX[nB], tNodes.prevPosY[nB], tNodes.prevPosZ[nB],
                    tNodes.prevPosX[nC], tNodes.prevPosY[nC], tNodes.prevPosZ[nC],
                    pX, pY, pZ, ax, ay, az, bx, by, bz, cx, cy, cz);
        }
        if (!currentAabbPassed && sweptHitTime < 0.0f) {
            float aabbSlack = Math.max(
                    Math.max(Math.max(minX - pX, pX - maxX), Math.max(minY - pY, pY - maxY)),
                    Math.max(minZ - pZ, pZ - maxZ));
            collisionManager.recordSeparationCertificate(contactId, aabbSlack,
                    pax, pay, paz, bax, bay, baz, cax, cay, caz);
            return 0;
        }

        float invNLen = 1.0f / (float) Math.sqrt(nLenSq);
        nx *= invNLen; ny *= invNLen; nz *= invNLen;

        float apx = pax, apy = pay, apz = paz;
        float distCurr = apx * nx + apy * ny + apz * nz;

        float signedDist = distCurr * pushDir;
        // A proven crossing still returns the point to the full clearance on its original side.
        float thickness = sweptHitTime >= 0.0f ? SOFT_CONTACT_THICKNESS : collisionManager.contactThickness[contactId];
        float penetration = thickness - signedDist;
        if (penetration <= 0.0f && (delayed == null || signedDist > thickness + 0.005f)) {
            recordGeometricSeparation(contactId, apx, apy, apz, abx, aby, abz, acx, acy, acz);
            return 1;
        }

        // Most cached candidates fail the plane-distance test above. Delay the
        // barycentric Gram matrix until a contact can actually penetrate.
        float d00 = abx * abx + aby * aby + abz * abz;
        float d01 = abx * acx + aby * acy + abz * acz;
        float d11 = acx * acx + acy * acy + acz * acz;
        float denom = d00 * d11 - d01 * d01;
        if (denom < PhysicsWorld.KINDA_SMALL_NUMBER) {
            collisionManager.invalidateSeparationCertificate(contactId);
            return 1;
        }
        float invDenom = 1.0f / denom;

        float ppx = apx - distCurr * nx;
        float ppy = apy - distCurr * ny;
        float ppz = apz - distCurr * nz;

        float d20 = ppx * abx + ppy * aby + ppz * abz;
        float d21 = ppx * acx + ppy * acy + ppz * acz;

        float wB = (d11 * d20 - d01 * d21) * invDenom;
        float wC = (d00 * d21 - d01 * d20) * invDenom;
        float wA = 1.0f - wB - wC;

        if (sweptHitTime >= 0.0f) {
            float hitAx = lerp(prevAx, ax, sweptHitTime);
            float hitAy = lerp(prevAy, ay, sweptHitTime);
            float hitAz = lerp(prevAz, az, sweptHitTime);
            float hitBx = lerp(tNodes.prevPosX[nB], bx, sweptHitTime);
            float hitBy = lerp(tNodes.prevPosY[nB], by, sweptHitTime);
            float hitBz = lerp(tNodes.prevPosZ[nB], bz, sweptHitTime);
            float hitCx = lerp(tNodes.prevPosX[nC], cx, sweptHitTime);
            float hitCy = lerp(tNodes.prevPosY[nC], cy, sweptHitTime);
            float hitCz = lerp(tNodes.prevPosZ[nC], cz, sweptHitTime);
            float hitPx = lerp(entityDeltaX + nNodes.prevPosX[nHit], pX, sweptHitTime);
            float hitPy = lerp(entityDeltaY + nNodes.prevPosY[nHit], pY, sweptHitTime);
            float hitPz = lerp(entityDeltaZ + nNodes.prevPosZ[nHit], pZ, sweptHitTime);
            float hitAbx = hitBx - hitAx, hitAby = hitBy - hitAy, hitAbz = hitBz - hitAz;
            float hitAcx = hitCx - hitAx, hitAcy = hitCy - hitAy, hitAcz = hitCz - hitAz;
            float hitApx = hitPx - hitAx, hitApy = hitPy - hitAy, hitApz = hitPz - hitAz;
            float hitD00 = hitAbx * hitAbx + hitAby * hitAby + hitAbz * hitAbz;
            float hitD01 = hitAbx * hitAcx + hitAby * hitAcy + hitAbz * hitAcz;
            float hitD11 = hitAcx * hitAcx + hitAcy * hitAcy + hitAcz * hitAcz;
            float hitD20 = hitApx * hitAbx + hitApy * hitAby + hitApz * hitAbz;
            float hitD21 = hitApx * hitAcx + hitApy * hitAcy + hitApz * hitAcz;
            float hitDenom = hitD00 * hitD11 - hitD01 * hitD01;
            if (hitDenom >= PhysicsWorld.KINDA_SMALL_NUMBER) {
                float hitInvDenom = 1.0f / hitDenom;
                wB = (hitD11 * hitD20 - hitD01 * hitD21) * hitInvDenom;
                wC = (hitD00 * hitD21 - hitD01 * hitD20) * hitInvDenom;
                wA = 1.0f - wB - wC;
            }
        }

        final float TOLERANCE = -SOFT_CONTACT_BARYCENTRIC_TOLERANCE;
        if (!(wA >= TOLERANCE && wB >= TOLERANCE && wC >= TOLERANCE)) {
            recordGeometricSeparation(contactId, apx, apy, apz, abx, aby, abz, acx, acy, acz);
            return 1;
        }

        if (delayed != null) {
            delayed.record(contactId, nx * pushDir, ny * pushDir, nz * pushDir,
                    wA, wB, wC, pushDir, sweptHitTime >= 0.0f,
                    snapshot.resetRevision(nVeh), snapshot.resetRevision(tVeh));
            collisionManager.rememberContactSide(contactId, pushDir,
                    snapshot.resetRevision(nVeh), snapshot.resetRevision(tVeh));
            collisionManager.invalidateSeparationCertificate(contactId);
            return 2;
        }
        collisionManager.rememberContactSide(contactId, pushDir);

        float effNx = nx * pushDir, effNy = ny * pushDir, effNz = nz * pushDir;

        return resolveContactResponse(contactId, dt, output, effNx, effNy, effNz,
                pushDir, penetration, wA, wB, wC, sweptHitTime >= 0.0f);
    }


    private int resolveContactResponse(int contactId, float dt, SoftContactResults output,
                                       float effNx, float effNy, float effNz, float pushDir,
                                       float penetration, float wA, float wB, float wC, boolean swept) {
        final float MAX_POS_PUSH = 0.17f, RESTITUTION = 0.0f;
        final float PBD_RELAXATION = contactRelaxation;
        final float invDt = 1.0f / dt;
        SoftBodyVehicle nVeh = collisionManager.contactNodeVeh[contactId];
        SoftBodyVehicle tVeh = collisionManager.contactTriVeh[contactId];
        int nHit = collisionManager.contactNodeId[contactId];
        int nA = collisionManager.contactTriA[contactId];
        int nB = collisionManager.contactTriB[contactId];
        int nC = collisionManager.contactTriC[contactId];
        float massNode = nVeh.nodes.mass[nHit];
        float massA = tVeh.nodes.mass[nA], massB = tVeh.nodes.mass[nB], massC = tVeh.nodes.mass[nC];

        float wTotal = (1.0f / massNode) + (wA * wA / massA) + (wB * wB / massB) + (wC * wC / massC);
        if (wTotal < PhysicsWorld.KINDA_SMALL_NUMBER) {
            collisionManager.invalidateSeparationCertificate(contactId);
            return 1;
        }
        float invWTotal = 1.0f / wTotal;

        float pushAmount = penetration * PBD_RELAXATION;
        // A swept crossing must return completely to its chosen side. Applying
        // the ordinary penetration cap here can leave the node behind the
        // triangle, after which the next substep would accept the wrong side.
        if (!swept && pushAmount > MAX_POS_PUSH) pushAmount = MAX_POS_PUSH;
        float posImpulse = pushAmount * invWTotal;
        float dpX = posImpulse * effNx;
        float dpY = posImpulse * effNy;
        float dpZ = posImpulse * effNz;

        float dvX = 0.0f, dvY = 0.0f, dvZ = 0.0f;

        float exactTriVx = wA * tVeh.nodes.velX[nA] + wB * tVeh.nodes.velX[nB] + wC * tVeh.nodes.velX[nC];
        float exactTriVy = wA * tVeh.nodes.velY[nA] + wB * tVeh.nodes.velY[nB] + wC * tVeh.nodes.velY[nC];
        float exactTriVz = wA * tVeh.nodes.velZ[nA] + wB * tVeh.nodes.velZ[nB] + wC * tVeh.nodes.velZ[nC];

        float relVx = nVeh.nodes.velX[nHit] - exactTriVx;
        float relVy = nVeh.nodes.velY[nHit] - exactTriVy;
        float relVz = nVeh.nodes.velZ[nHit] - exactTriVz;

        float approachSpeed = relVx * effNx + relVy * effNy + relVz * effNz;
        float jn = 0.0f;

        if (approachSpeed < 0.0f) {
            float deltaRelVel = -(1.0f + RESTITUTION) * approachSpeed;
            jn = deltaRelVel * invWTotal;
            dvX += jn * effNx;
            dvY += jn * effNy;
            dvZ += jn * effNz;
        }

        float equivalentJn = jn;
        if (penetration > 0.0f && approachSpeed >= -1e-4f) {
            equivalentJn += (pushAmount * invDt) * invWTotal;
        }

        if (equivalentJn > 0.0f) {
            float tangentVx = relVx - (approachSpeed * effNx);
            float tangentVy = relVy - (approachSpeed * effNy);
            float tangentVz = relVz - (approachSpeed * effNz);

            float vtLen = (float) Math.sqrt(tangentVx * tangentVx + tangentVy * tangentVy + tangentVz * tangentVz);

            float triMuS = wA * tVeh.nodes.friction[nA] + wB * tVeh.nodes.friction[nB] + wC * tVeh.nodes.friction[nC];
            float triMuK = wA * tVeh.nodes.slidingFriction[nA] + wB * tVeh.nodes.slidingFriction[nB] + wC * tVeh.nodes.slidingFriction[nC];

            float muS;
            float muK;

            int wIdx = nVeh.nodes.wheelId[nHit];
            if (wIdx >= 0 && wIdx < nVeh.wheels.count) {
                float staticBase = nVeh.wheels.frictionCoef[wIdx];
                float slidingBase = nVeh.wheels.slidingFrictionCoef[wIdx];
                float noLoad = nVeh.wheels.noLoadCoef[wIdx];
                float fullLoad = nVeh.wheels.fullLoadCoef[wIdx];
                float slope = nVeh.wheels.loadSensitivitySlope[wIdx];

                float equivalentLoadN = equivalentJn * invDt;
                float loadFactor = noLoad - (slope * equivalentLoadN);
                if (loadFactor < fullLoad) loadFactor = fullLoad;

                float stribeckVel = nVeh.wheels.stribeckVelMult[wIdx];
                float exponent = nVeh.wheels.stribeckExponent[wIdx];
                float speedFactor = 1.0f;
                if (vtLen > 1e-4f && stribeckVel > 1e-4f) {
                    float velRatio = vtLen / stribeckVel;
                    speedFactor = (float) Math.exp(-Math.pow(velRatio, exponent));
                }

                float dynamicMuMultiplier = slidingBase + (staticBase - slidingBase) * speedFactor;
                float treadCoef = nVeh.wheels.treadCoef[wIdx];

                muS = (staticBase * loadFactor * treadCoef) * triMuS;
                muK = (dynamicMuMultiplier * loadFactor * treadCoef) * triMuK;
            } else {
                muS = nVeh.nodes.friction[nHit] * triMuS;
                muK = nVeh.nodes.slidingFriction[nHit] * triMuK;
            }

            if (vtLen > 1e-8f) {
                float jtMax = vtLen * invWTotal;
                float frictionImpulse = (jtMax <= muS * equivalentJn) ? jtMax : muK * equivalentJn;

                float invVtLen = 1.0f / vtLen;
                float tDirX = tangentVx * invVtLen;
                float tDirY = tangentVy * invVtLen;
                float tDirZ = tangentVz * invVtLen;

                dvX -= frictionImpulse * tDirX;
                dvY -= frictionImpulse * tDirY;
                dvZ -= frictionImpulse * tDirZ;
            }
        }

        if (contactDiagnostics != null) {
            contactDiagnostics.record(contactId, penetration, pushDir, effNx, effNy, effNz,
                    approachSpeed, jn, equivalentJn, dpX, dpY, dpZ, dvX, dvY, dvZ,
                    wA, wB, wC, swept);
        }
        if (output != null) {
            output.store(contactId, dpX, dpY, dpZ, dvX, dvY, dvZ,
                    wA, wB, wC, swept);
        } else {
            nVeh.nodes.accumulateCollisionDelta(nHit,
                    dpX / massNode, dpY / massNode, dpZ / massNode,
                    dvX / massNode, dvY / massNode, dvZ / massNode);

            tVeh.nodes.accumulateCollisionDelta(nA,
                    -dpX * (wA / massA), -dpY * (wA / massA), -dpZ * (wA / massA),
                    -dvX * (wA / massA), -dvY * (wA / massA), -dvZ * (wA / massA));

            tVeh.nodes.accumulateCollisionDelta(nB,
                    -dpX * (wB / massB), -dpY * (wB / massB), -dpZ * (wB / massB),
                    -dvX * (wB / massB), -dvY * (wB / massB), -dvZ * (wB / massB));

            tVeh.nodes.accumulateCollisionDelta(nC,
                    -dpX * (wC / massC), -dpY * (wC / massC), -dpZ * (wC / massC),
                    -dvX * (wC / massC), -dvY * (wC / massC), -dvZ * (wC / massC));
        }
        collisionManager.invalidateSeparationCertificate(contactId);
        if (output == null && swept) collisionManager.sweptResolvedCount.incrementAndGet();
        return 2;
    }

    /**
     * Generates candidates through a node-chunk SAP followed by a small node
     * SAP inside each overlapping triangle-meshlet/node-chunk pair. Chunk
     * membership is unique, so the same node-triangle pair cannot be emitted
     * by two different chunk pairs.
     */
    public void generateChunkCollisionCandidates(SoftBodyVehicle triangleVehicle,
                                                 List<SoftBodyVehicle> activeVehicles) {
        CollisionCandidateBuffer buffer = new CollisionCandidateBuffer();
        generateChunkCollisionCandidates(
                triangleVehicle, activeVehicles, 0,
                triangleVehicle.collisionChunks.triangleMeshletCount(), buffer);
        int stored = collisionManager.appendContacts(buffer);
        clearCandidateStats(triangleVehicle);
        applyCandidateStats(buffer, stored, buffer.dropped + buffer.count - stored);
    }

    void generateChunkCollisionCandidates(SoftBodyVehicle triangleVehicle,
                                          List<SoftBodyVehicle> activeVehicles,
                                          int meshletStart, int meshletEnd,
                                          CollisionCandidateBuffer buffer) {
        CollisionChunkIndex triangleChunks = triangleVehicle.collisionChunks;
        TriangleContainer triangles = triangleVehicle.triangles;
        buffer.reset(triangleVehicle);

        for (int meshlet = meshletStart; meshlet < meshletEnd; meshlet++) {
            if (!triangleChunks.meshletActive(meshlet)) continue;
            for (SoftBodyVehicle nodeVehicle : activeVehicles) {
                CollisionChunkIndex nodeChunks = nodeVehicle.collisionChunks;
                boolean self = nodeVehicle == triangleVehicle;
                if (!self && (triangleChunks.isolated() || nodeChunks.isolated())) continue;
                int firstNodeChunk = triangleChunks.firstNodeChunkCandidate(meshlet, nodeChunks);
                for (int sortedChunk = firstNodeChunk;
                     sortedChunk < nodeChunks.nodeChunkCount(); sortedChunk++) {
                    if (triangleChunks.nodeChunkStartsAfterMeshlet(meshlet, nodeChunks, sortedChunk)) break;
                    int nodeChunk = triangleChunks.sortedNodeChunkAt(nodeChunks, sortedChunk);
                    if (self && !nodeChunks.nodeChunkHasSelfCollision(nodeChunk)) continue;
                    if (self && triangleChunks.sameKnownPart(meshlet, nodeChunks, nodeChunk)) continue;
                    buffer.chunkPairTests++;
                    if (!triangleChunks.chunksOverlap(meshlet, nodeChunks, nodeChunk)) continue;
                    buffer.chunkPairOverlaps++;
                    int localSweepAxis = triangleChunks.localSweepAxis(meshlet, nodeChunk, nodeChunks);
                    boolean productivePair = false;

                    for (int triangleMember = triangleChunks.triangleMeshletStart(meshlet);
                         triangleMember < triangleChunks.triangleMeshletEnd(meshlet); triangleMember++) {
                        int triangle = triangleChunks.triangleAt(triangleMember);
                        if (triangles.broken[triangle]) continue;
                        int nA = triangles.node1[triangle];
                        int nB = triangles.node2[triangle];
                        int nC = triangles.node3[triangle];
                        int trianglePart = triangles.partId[triangle];

                        int firstNode = triangleChunks.firstNodeCandidate(
                                triangle, nodeChunk, nodeChunks, localSweepAxis);
                        for (int sortedNode = firstNode;
                             sortedNode < triangleChunks.sortedNodeEnd(
                                     nodeChunk, nodeChunks, localSweepAxis); sortedNode++) {
                            if (triangleChunks.nodeStartsAfterTriangle(
                                    triangle, nodeChunks, sortedNode, localSweepAxis)) break;
                            int node = triangleChunks.sortedNodeAt(nodeChunks, sortedNode);
                            if (self && !nodeVehicle.nodes.selfCollision[node]) continue;
                            buffer.finePairTests++;
                            if (!triangleChunks.triangleOverlapsNode(triangle, nodeChunks, node)) continue;
                            productivePair = true;
                            buffer.rawHits++;

                            if (self && triangleVehicle.excludesSelfContact(node, nA, nB, nC, trianglePart)) continue;
                            float thickness = self ? triangleVehicle.selfContactClearance.thickness(triangle, node)
                                    : SOFT_CONTACT_THICKNESS;
                            buffer.add(nodeVehicle, node, triangleVehicle, nA, nB, nC, thickness);
                        }
                    }
                    if (productivePair) buffer.chunkPairProductive++;
                }
            }
        }

    }

    static void clearCandidateStats(SoftBodyVehicle vehicle) {
        vehicle.collisionCandidateSapHits = 0;
        vehicle.collisionCandidateStored = 0;
        vehicle.collisionCandidateDropped = 0;
        vehicle.collisionChunkPairTests = 0;
        vehicle.collisionChunkPairOverlaps = 0;
        vehicle.collisionChunkPairProductive = 0;
        vehicle.collisionFinePairTests = 0L;
    }

    static void applyCandidateStats(CollisionCandidateBuffer buffer, int stored, int dropped) {
        SoftBodyVehicle vehicle = buffer.triangleVehicle;
        vehicle.collisionCandidateSapHits += buffer.rawHits;
        vehicle.collisionCandidateStored += stored;
        vehicle.collisionCandidateDropped += dropped;
        vehicle.collisionChunkPairTests += buffer.chunkPairTests;
        vehicle.collisionChunkPairOverlaps += buffer.chunkPairOverlaps;
        vehicle.collisionChunkPairProductive += buffer.chunkPairProductive;
        vehicle.collisionFinePairTests += buffer.finePairTests;
    }

    private void recordGeometricSeparation(int contactId,
                                           float px, float py, float pz,
                                           float bx, float by, float bz,
                                           float cx, float cy, float cz) {
        float distanceSq = pointTriangleDistanceSquared(px, py, pz, bx, by, bz, cx, cy, cz);
        float abLength = (float) Math.sqrt(bx * bx + by * by + bz * bz);
        float acLength = (float) Math.sqrt(cx * cx + cy * cy + cz * cz);
        float contactEnvelope = SOFT_CONTACT_THICKNESS
                + SOFT_CONTACT_BARYCENTRIC_TOLERANCE * (abLength + acLength);
        float slack = (float) Math.sqrt(distanceSq) - contactEnvelope;
        collisionManager.recordSeparationCertificate(contactId, slack,
                px, py, pz, bx, by, bz, cx, cy, cz);
    }

    /** Squared distance from P to triangle (0, B, C). */
    static float pointTriangleDistanceSquared(float px, float py, float pz,
                                              float bx, float by, float bz,
                                              float cx, float cy, float cz) {
        float d1 = bx * px + by * py + bz * pz;
        float d2 = cx * px + cy * py + cz * pz;
        if (d1 <= 0.0f && d2 <= 0.0f) return px * px + py * py + pz * pz;

        float bpx = px - bx, bpy = py - by, bpz = pz - bz;
        float d3 = bx * bpx + by * bpy + bz * bpz;
        float d4 = cx * bpx + cy * bpy + cz * bpz;
        if (d3 >= 0.0f && d4 <= d3) return bpx * bpx + bpy * bpy + bpz * bpz;

        float vc = d1 * d4 - d3 * d2;
        if (vc <= 0.0f && d1 >= 0.0f && d3 <= 0.0f) {
            float v = d1 / (d1 - d3);
            float qx = px - v * bx, qy = py - v * by, qz = pz - v * bz;
            return qx * qx + qy * qy + qz * qz;
        }

        float cpx = px - cx, cpy = py - cy, cpz = pz - cz;
        float d5 = bx * cpx + by * cpy + bz * cpz;
        float d6 = cx * cpx + cy * cpy + cz * cpz;
        if (d6 >= 0.0f && d5 <= d6) return cpx * cpx + cpy * cpy + cpz * cpz;

        float vb = d5 * d2 - d1 * d6;
        if (vb <= 0.0f && d2 >= 0.0f && d6 <= 0.0f) {
            float w = d2 / (d2 - d6);
            float qx = px - w * cx, qy = py - w * cy, qz = pz - w * cz;
            return qx * qx + qy * qy + qz * qz;
        }

        float va = d3 * d6 - d5 * d4;
        if (va <= 0.0f && d4 - d3 >= 0.0f && d5 - d6 >= 0.0f) {
            float edgeX = cx - bx, edgeY = cy - by, edgeZ = cz - bz;
            float w = (d4 - d3) / ((d4 - d3) + (d5 - d6));
            float qx = bpx - w * edgeX, qy = bpy - w * edgeY, qz = bpz - w * edgeZ;
            return qx * qx + qy * qy + qz * qz;
        }

        float denom = 1.0f / (va + vb + vc);
        float v = vb * denom;
        float w = vc * denom;
        float qx = px - bx * v - cx * w;
        float qy = py - by * v - cy * w;
        float qz = pz - bz * v - cz * w;
        return qx * qx + qy * qy + qz * qz;
    }

    static float sweptPointTriangleHitTime(
            float p0x, float p0y, float p0z,
            float a0x, float a0y, float a0z,
            float b0x, float b0y, float b0z,
            float c0x, float c0y, float c0z,
            float p1x, float p1y, float p1z,
            float a1x, float a1y, float a1z,
            float b1x, float b1y, float b1z,
            float c1x, float c1y, float c1z) {
        float f0 = orientedVolume(p0x, p0y, p0z, a0x, a0y, a0z, b0x, b0y, b0z, c0x, c0y, c0z);
        float f1 = orientedVolume(p1x, p1y, p1z, a1x, a1y, a1z, b1x, b1y, b1z, c1x, c1y, c1z);
        if (!Float.isFinite(f0) || !Float.isFinite(f1) || f0 * f1 > 0.0f) return -1.0f;

        float low = 0.0f, high = 1.0f, lowValue = f0;
        for (int iteration = 0; iteration < 12; iteration++) {
            float middle = (low + high) * 0.5f;
            float value = orientedVolumeAt(middle,
                    p0x, p0y, p0z, a0x, a0y, a0z, b0x, b0y, b0z, c0x, c0y, c0z,
                    p1x, p1y, p1z, a1x, a1y, a1z, b1x, b1y, b1z, c1x, c1y, c1z);
            if (Math.abs(value) <= 1e-7f) {
                low = high = middle;
                break;
            }
            if ((lowValue <= 0.0f && value <= 0.0f) || (lowValue >= 0.0f && value >= 0.0f)) {
                low = middle;
                lowValue = value;
            } else {
                high = middle;
            }
        }

        float hitTime = (low + high) * 0.5f;
        float ax = lerp(a0x, a1x, hitTime), ay = lerp(a0y, a1y, hitTime), az = lerp(a0z, a1z, hitTime);
        float bx = lerp(b0x, b1x, hitTime), by = lerp(b0y, b1y, hitTime), bz = lerp(b0z, b1z, hitTime);
        float cx = lerp(c0x, c1x, hitTime), cy = lerp(c0y, c1y, hitTime), cz = lerp(c0z, c1z, hitTime);
        float px = lerp(p0x, p1x, hitTime) - ax;
        float py = lerp(p0y, p1y, hitTime) - ay;
        float pz = lerp(p0z, p1z, hitTime) - az;
        float abx = bx - ax, aby = by - ay, abz = bz - az;
        float acx = cx - ax, acy = cy - ay, acz = cz - az;
        float d00 = abx * abx + aby * aby + abz * abz;
        float d01 = abx * acx + aby * acy + abz * acz;
        float d11 = acx * acx + acy * acy + acz * acz;
        float d20 = px * abx + py * aby + pz * abz;
        float d21 = px * acx + py * acy + pz * acz;
        float denominator = d00 * d11 - d01 * d01;
        if (denominator < PhysicsWorld.KINDA_SMALL_NUMBER) return -1.0f;
        float inverse = 1.0f / denominator;
        float wB = (d11 * d20 - d01 * d21) * inverse;
        float wC = (d00 * d21 - d01 * d20) * inverse;
        float wA = 1.0f - wB - wC;
        float tolerance = -SOFT_CONTACT_BARYCENTRIC_TOLERANCE;
        return wA >= tolerance && wB >= tolerance && wC >= tolerance ? hitTime : -1.0f;
    }

    private static float orientedVolumeAt(float t,
                                          float p0x, float p0y, float p0z,
                                          float a0x, float a0y, float a0z,
                                          float b0x, float b0y, float b0z,
                                          float c0x, float c0y, float c0z,
                                          float p1x, float p1y, float p1z,
                                          float a1x, float a1y, float a1z,
                                          float b1x, float b1y, float b1z,
                                          float c1x, float c1y, float c1z) {
        return orientedVolume(
                lerp(p0x, p1x, t), lerp(p0y, p1y, t), lerp(p0z, p1z, t),
                lerp(a0x, a1x, t), lerp(a0y, a1y, t), lerp(a0z, a1z, t),
                lerp(b0x, b1x, t), lerp(b0y, b1y, t), lerp(b0z, b1z, t),
                lerp(c0x, c1x, t), lerp(c0y, c1y, t), lerp(c0z, c1z, t));
    }

    private static float orientedVolume(float px, float py, float pz,
                                        float ax, float ay, float az,
                                        float bx, float by, float bz,
                                        float cx, float cy, float cz) {
        float abx = bx - ax, aby = by - ay, abz = bz - az;
        float acx = cx - ax, acy = cy - ay, acz = cz - az;
        float apx = px - ax, apy = py - ay, apz = pz - az;
        float nx = aby * acz - abz * acy;
        float ny = abz * acx - abx * acz;
        float nz = abx * acy - aby * acx;
        return apx * nx + apy * ny + apz * nz;
    }

    private static float lerp(float from, float to, float t) {
        return from + (to - from) * t;
    }

    /**
     * Resolves Minecraft environment (block) collisions for one vehicle against
     * the prepared voxel snapshot. Only reads the snapshot; never the world.
     */
    public void solveEnvironmentCollisions(SoftBodyVehicle vehicle, float dt) {
        NodeContainer nodes = vehicle.nodes;
        WheelContainer wheels = vehicle.wheels;
        VoxelSnapshot snapshot = voxelSnapshot;
        double entityX = vehicle.entityX, entityY = vehicle.entityY, entityZ = vehicle.entityZ;
        vehicle.ensureRampLiftCapacity(nodes.count);
        double[] liftTargets = vehicle.rampLiftTargetY;
        int activeLifts = 0;

        for (int i = 0; i < nodes.count; i++) {
            if (!nodes.collision[i]) {
                liftTargets[i] = Double.NaN;
                continue;
            }

            double worldX = entityX + nodes.posX[i];
            double worldY = entityY + nodes.posY[i];
            double worldZ = entityZ + nodes.posZ[i];

            double targetLocalY = liftTargets[i];
            if (!Double.isNaN(targetLocalY)) {
                boolean targetClear = !snapshot.isSolid(worldX, entityY + targetLocalY, worldZ);
                if (targetClear && advanceRampLift(nodes, i, targetLocalY, dt)) {
                    activeLifts++;
                } else {
                    liftTargets[i] = Double.NaN;
                }
                continue;
            }

            boolean embedded = worldY < 320 && worldY > -70
                    && snapshot.isSolid(worldX, worldY, worldZ);
            if (embedded) {

                float oldLocalX = nodes.prevPosX[i];
                float oldLocalY = nodes.prevPosY[i];
                float oldLocalZ = nodes.prevPosZ[i];

                double oldWorldX = entityX + oldLocalX;
                double oldWorldY = entityY + oldLocalY;
                double oldWorldZ = entityZ + oldLocalZ;

                boolean hitX = snapshot.isSolid(worldX, oldWorldY, oldWorldZ);
                boolean hitY = snapshot.isSolid(oldWorldX, worldY, oldWorldZ);
                boolean hitZ = snapshot.isSolid(oldWorldX, oldWorldY, worldZ);

                // Finely stepped ramps lift the node along a smooth, acceleration-limited
                // S curve instead of teleporting it. Position and velocity advance together
                // so the beam solver on the next substep sees a continuous motion, not a
                // huge spurious strain that would tear the vehicle apart. The same path
                // also extracts nodes that are already embedded in a step face.
                double climbLimit = snapshot.stepClimbHeight();
                if (embedded || (hitX || hitZ) && !hitY) {
                    double searchMin = oldWorldY - 0.05;
                    double searchMax = Math.min(worldY + climbLimit + 0.10,
                            oldWorldY + climbLimit + 0.10);
                    double stepTop = snapshot.surfaceTop(worldX, worldZ, searchMin, searchMax);
                    double rise = stepTop - oldWorldY;
                    if (!Double.isNaN(stepTop) && rise > 0.0 && rise <= climbLimit + 0.02
                            && !snapshot.isSolid(worldX, stepTop + RAMP_LIFT_CLEARANCE, worldZ)) {
                        double localTarget = stepTop - entityY + RAMP_LIFT_CLEARANCE;
                        if (localTarget > nodes.posY[i]) {
                            liftTargets[i] = localTarget;
                            if (advanceRampLift(nodes, i, localTarget, dt)) activeLifts++;
                            else liftTargets[i] = Double.NaN;
                            continue;
                        }
                    }
                }

                if (hitY || hitX || hitZ) {
                    double invDt = 1.0 / dt;

                    double reboundCoef = PhysicsWorld.BLOCK_REBOUND;
                    double blockFriction = PhysicsWorld.BLOCK_FRICTION;

                    double gravityImpulse = nodes.mass[i] * Math.abs(PhysicsWorld.GRAVITY) * dt;

                    double pushX = hitX ? Math.abs(nodes.posX[i] - oldLocalX) : 0.0;
                    double pushY = hitY ? Math.abs(nodes.posY[i] - oldLocalY) : 0.0;
                    double pushZ = hitZ ? Math.abs(nodes.posZ[i] - oldLocalZ) : 0.0;

                    double totalNormalPush = Math.sqrt(pushX*pushX + pushY*pushY + pushZ*pushZ);

                    double equivalentLoadN = (nodes.mass[i] * totalNormalPush) * (invDt * invDt);
                    double minGravityLoad = nodes.mass[i] * Math.abs(PhysicsWorld.GRAVITY);
                    if (equivalentLoadN < minGravityLoad) equivalentLoadN = minGravityLoad;

                    double mu_s = nodes.friction[i] * blockFriction;
                    double mu_k = nodes.slidingFriction[i] * blockFriction;

                    int wIdx = nodes.wheelId[i];
                    if (0 <= wIdx && wIdx < wheels.count) {
                        double staticBase  = wheels.frictionCoef[wIdx];
                        double slidingBase = wheels.slidingFrictionCoef[wIdx];
                        double noLoad      = wheels.noLoadCoef[wIdx];
                        double fullLoad    = wheels.fullLoadCoef[wIdx];
                        double slope       = wheels.loadSensitivitySlope[wIdx];

                        double loadFactor = noLoad - (slope * equivalentLoadN);
                        if (loadFactor < fullLoad) loadFactor = fullLoad;

                        double vx = nodes.velX[i], vy = nodes.velY[i], vz = nodes.velZ[i];
                        double tVelSq = (hitX ? 0 : vx*vx) + (hitY ? 0 : vy*vy) + (hitZ ? 0 : vz*vz);
                        double vtLen = Math.sqrt(tVelSq);

                        double stribeckVel = wheels.stribeckVelMult[wIdx];
                        double exponent    = wheels.stribeckExponent[wIdx];
                        double speedFactor = 1.0;
                        if (vtLen > 1e-4 && stribeckVel > 1e-4) {
                            double velRatio = vtLen / stribeckVel;
                            speedFactor = Math.exp(-Math.pow(velRatio, exponent));
                        }

                        double dynamicMuMultiplier = slidingBase + (staticBase - slidingBase) * speedFactor;
                        // Tread interacts with surface roughness. Block contacts have no roughness model.
                        mu_s = staticBase * loadFactor * blockFriction;
                        mu_k = dynamicMuMultiplier * loadFactor * blockFriction;
                    }

                    if (hitY) {
                        // J = m * |v| * (1 + e) + m * |g| * dt
                        double jn = nodes.mass[i] * Math.abs(nodes.velY[i]) * (1.0 + reboundCoef) + gravityImpulse;

                        nodes.velY[i] *= -reboundCoef;
                        nodes.posY[i] = oldLocalY;

                        double vx = nodes.velX[i], vz = nodes.velZ[i];
                        double vtLen = Math.sqrt(vx*vx + vz*vz);
                        double jtReq = vtLen * nodes.mass[i];

                        double velKeepRatio = 0.0;
                        if (jtReq > 1e-8) {
                            if (jtReq <= mu_s * jn) {
                                nodes.velX[i] = 0.0f; nodes.velZ[i] = 0.0f;
                            } else {
                                double frictionImpulse = mu_k * jn;
                                velKeepRatio = Math.max(0.0, 1.0 - (frictionImpulse / jtReq));
                                nodes.velX[i] *= velKeepRatio;
                                nodes.velZ[i] *= velKeepRatio;
                            }
                        }

                        double creepX = nodes.posX[i] - oldLocalX, creepZ = nodes.posZ[i] - oldLocalZ;
                        double creepLen = Math.sqrt(creepX*creepX + creepZ*creepZ);
                        double posForceReq = (creepLen * nodes.mass[i]) * (invDt * invDt);

                        if (posForceReq <= mu_s * (jn * invDt)) {
                            nodes.posX[i] = oldLocalX; nodes.posZ[i] = oldLocalZ;
                        } else {
                            nodes.posX[i] = (float) (oldLocalX + creepX * velKeepRatio);
                            nodes.posZ[i] = (float) (oldLocalZ + creepZ * velKeepRatio);
                        }
                    }

                    if (hitX) {
                        double jn = nodes.mass[i] * Math.abs(nodes.velX[i]) * (1.0 + reboundCoef) + gravityImpulse;
                        nodes.velX[i] *= -reboundCoef;
                        nodes.posX[i] = oldLocalX;

                        double vy = nodes.velY[i], vz = nodes.velZ[i];
                        double vtLen = Math.sqrt(vy*vy + vz*vz);
                        double jtReq = vtLen * nodes.mass[i];

                        double velKeepRatio = 0.0;
                        if (jtReq > 1e-8) {
                            if (jtReq <= mu_s * jn) {
                                nodes.velY[i] = 0.0f; nodes.velZ[i] = 0.0f;
                            } else {
                                velKeepRatio = Math.max(0.0, 1.0 - ((mu_k * jn) / jtReq));
                                nodes.velY[i] *= velKeepRatio;
                                nodes.velZ[i] *= velKeepRatio;
                            }
                        }

                        double creepY = nodes.posY[i] - oldLocalY, creepZ = nodes.posZ[i] - oldLocalZ;
                        double creepLen = Math.sqrt(creepY*creepY + creepZ*creepZ);
                        double posForceReq = (creepLen * nodes.mass[i]) * (invDt * invDt);

                        if (posForceReq <= mu_s * (jn * invDt)) {
                            nodes.posY[i] = oldLocalY; nodes.posZ[i] = oldLocalZ;
                        } else {
                            nodes.posY[i] = (float) (oldLocalY + creepY * velKeepRatio);
                            nodes.posZ[i] = (float) (oldLocalZ + creepZ * velKeepRatio);
                        }
                    }

                    if (hitZ) {
                        double jn = nodes.mass[i] * Math.abs(nodes.velZ[i]) * (1.0 + reboundCoef) + gravityImpulse;
                        nodes.velZ[i] *= -reboundCoef;
                        nodes.posZ[i] = oldLocalZ;

                        double vx = nodes.velX[i], vy = nodes.velY[i];
                        double vtLen = Math.sqrt(vx*vx + vy*vy);
                        double jtReq = vtLen * nodes.mass[i];

                        double velKeepRatio = 0.0;
                        if (jtReq > 1e-8) {
                            if (jtReq <= mu_s * jn) {
                                nodes.velX[i] = 0.0f; nodes.velY[i] = 0.0f;
                            } else {
                                velKeepRatio = Math.max(0.0, 1.0 - ((mu_k * jn) / jtReq));
                                nodes.velX[i] *= velKeepRatio;
                                nodes.velY[i] *= velKeepRatio;
                            }
                        }

                        double creepX = nodes.posX[i] - oldLocalX, creepY = nodes.posY[i] - oldLocalY;
                        double creepLen = Math.sqrt(creepX*creepX + creepY*creepY);
                        double posForceReq = (creepLen * nodes.mass[i]) * (invDt * invDt);

                        if (posForceReq <= mu_s * (jn * invDt)) {
                            nodes.posX[i] = oldLocalX; nodes.posY[i] = oldLocalY;
                        } else {
                            nodes.posX[i] = (float) (oldLocalX + creepX * velKeepRatio);
                            nodes.posY[i] = (float) (oldLocalY + creepY * velKeepRatio);
                        }
                    }
                }
            }
        }
        vehicle.rampLiftActiveCount = activeLifts;
    }

    /**
     * Advances one node along a smooth, acceleration-limited climb toward
     * {@code targetLocalY}. Returns true while the climb is still in progress.
     */
    private static boolean advanceRampLift(NodeContainer nodes, int i, double targetLocalY, double dt) {
        double remaining = targetLocalY - nodes.posY[i];
        if (remaining <= 0.0) {
            nodes.posY[i] = (float) targetLocalY;
            nodes.velY[i] = 0.0f;
            return false;
        }
        double desiredVel = Math.min(RAMP_LIFT_MAX_SPEED, remaining * RAMP_LIFT_STIFFNESS);
        double dvMax = RAMP_LIFT_MAX_ACCEL * dt;
        double newVel = Math.max(nodes.velY[i] - dvMax, Math.min(nodes.velY[i] + dvMax, desiredVel));
        if (newVel < 0.0) newVel = 0.0;

        double step = Math.min(remaining, newVel * dt);
        nodes.posY[i] += (float) step;
        nodes.velY[i] = (float) (step / dt);
        double drag = Math.max(0.0, 1.0 - RAMP_LIFT_HORIZONTAL_DRAG * dt);
        nodes.velX[i] *= (float) drag;
        nodes.velZ[i] *= (float) drag;
        return remaining - step > 1e-5;
    }
}
