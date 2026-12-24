package me.mzy.tawami.assets.cache;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Prevents a permanently invalid or crash-inducing vehicle setup from being
 * rebuilt every client tick, and keeps a persistent blacklist of setups that
 * exhausted the JVM (so reopening the same world cannot loop into another crash).
 */
public final class VehicleLoadFailureCache {
    private static final String BLACKLIST_FILE = "tawami-load-failures.txt";

    private final Map<Integer, LoadKey> failures = new HashMap<>();
    private final Set<String> permanentFailures = new HashSet<>();
    private Path blacklistPath;

    public void configureBlacklist(Path configDir) {
        this.blacklistPath = configDir == null ? null : configDir.resolve(BLACKLIST_FILE);
        permanentFailures.clear();
        if (blacklistPath == null || !Files.isRegularFile(blacklistPath)) return;
        try {
            for (String line : Files.readAllLines(blacklistPath, StandardCharsets.UTF_8)) {
                String trimmed = line.trim();
                if (!trimmed.isEmpty()) permanentFailures.add(trimmed);
            }
        } catch (IOException ignored) {
            // A missing or unreadable blacklist simply means no entries are known.
        }
    }

    public boolean isBlacklisted(String rootPart, String pcFile) {
        return rootPart != null && pcFile != null && permanentFailures.contains(key(rootPart, pcFile));
    }

    public void recordPermanentFailure(String rootPart, String pcFile) {
        if (rootPart == null || pcFile == null) return;
        if (!permanentFailures.add(key(rootPart, pcFile))) return;
        saveBlacklist();
    }

    public void clearBlacklist() {
        permanentFailures.clear();
        saveBlacklist();
    }

    public boolean shouldAttempt(int entityId, UUID entityUuid, String rootPart, String pcFile) {
        return !new LoadKey(entityUuid, rootPart, pcFile).equals(failures.get(entityId));
    }

    public void recordFailure(int entityId, UUID entityUuid, String rootPart, String pcFile) {
        failures.put(entityId, new LoadKey(entityUuid, rootPart, pcFile));
    }

    public void recordSuccess(int entityId) {
        failures.remove(entityId);
    }

    public void removeStale(int entityId, UUID currentEntityUuid) {
        LoadKey failed = failures.get(entityId);
        if (failed != null && !failed.entityUuid.equals(currentEntityUuid)) {
            failures.remove(entityId);
        }
    }

    public void clear() {
        failures.clear();
    }

    private static String key(String rootPart, String pcFile) {
        return rootPart + "|" + pcFile;
    }

    private void saveBlacklist() {
        if (blacklistPath == null) return;
        try {
            Files.write(blacklistPath, permanentFailures, StandardCharsets.UTF_8);
        } catch (IOException ignored) {
            // Never let a blacklist write crash the client during recovery.
        }
    }

    private record LoadKey(UUID entityUuid, String rootPart, String pcFile) {
    }
}
