package me.mzy.tawami.assets.cache;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VehicleLoadFailureCacheTest {

    @Test
    void suppressesOnlyTheSameFailedSetup() {
        VehicleLoadFailureCache cache = new VehicleLoadFailureCache();
        UUID entityUuid = UUID.randomUUID();

        assertTrue(cache.shouldAttempt(6, entityUuid, "etk800", "846x_ttsport_plus_DCT.pc"));
        cache.recordFailure(6, entityUuid, "etk800", "846x_ttsport_plus_DCT.pc");

        assertFalse(cache.shouldAttempt(6, entityUuid, "etk800", "846x_ttsport_plus_DCT.pc"));
        assertTrue(cache.shouldAttempt(6, entityUuid, "etk800", "another.pc"));
        assertTrue(cache.shouldAttempt(6, UUID.randomUUID(), "etk800", "846x_ttsport_plus_DCT.pc"));
    }

    @Test
    void clearingWorldAllowsRetry() {
        VehicleLoadFailureCache cache = new VehicleLoadFailureCache();
        UUID entityUuid = UUID.randomUUID();
        cache.recordFailure(6, entityUuid, "etk800", "broken.pc");

        cache.clear();

        assertTrue(cache.shouldAttempt(6, entityUuid, "etk800", "broken.pc"));
    }

    @Test
    void persistentBlacklistSurvivesRestart(@TempDir Path configDir) {
        VehicleLoadFailureCache cache = new VehicleLoadFailureCache();
        cache.configureBlacklist(configDir);
        assertFalse(cache.isBlacklisted("huge_truck", "default.pc"));

        cache.recordPermanentFailure("huge_truck", "default.pc");
        assertTrue(cache.isBlacklisted("huge_truck", "default.pc"));
        assertFalse(cache.isBlacklisted("etk800", "default.pc"));

        VehicleLoadFailureCache restarted = new VehicleLoadFailureCache();
        restarted.configureBlacklist(configDir);
        assertTrue(restarted.isBlacklisted("huge_truck", "default.pc"));

        // Switching worlds clears transient failures but must keep the blacklist.
        restarted.clear();
        assertTrue(restarted.isBlacklisted("huge_truck", "default.pc"));

        restarted.clearBlacklist();
        assertFalse(restarted.isBlacklisted("huge_truck", "default.pc"));
    }
}
