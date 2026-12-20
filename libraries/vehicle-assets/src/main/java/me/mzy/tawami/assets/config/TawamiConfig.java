package me.mzy.tawami.assets.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import me.mzy.tawami.assets.vehicle.ConflictPolicy;
import me.mzy.tawami.assets.vehicle.ConflictStrategy;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** User configuration loaded from {@code <gameDir>/config/tawami.json}. */
public final class TawamiConfig {

    public static final String FILE_NAME = "tawami.json";
    private static final String LEGACY_FILE_NAME = "beamcraft.json";
    public static final String DEFAULT_ROOT = "mods/tawami/vehicles";
    private static final String LEGACY_DEFAULT_ROOT = "mods/beamcraft/vehicles";

    /** Asset roots in load order; the first entry is the historical default. */
    public List<String> assetRoots = new ArrayList<>(List.of(DEFAULT_ROOT));

    /** UI language code: "zh_cn" (default) or "en_us". */
    public String language = "zh_cn";

    public Conflict conflict = new Conflict();
    public Input input = new Input();
    public Diagnostics diagnostics = new Diagnostics();
    public VehicleCache vehicleCache = new VehicleCache();

    public static final class Conflict {
        public boolean notify = false;
        /** One of {@code newer}, {@code later-root}, or {@code earlier-root}. */
        public String strategy = "later-root";
    }

    public static final class Diagnostics {
        /** Enable the manual start/stop substep trace recorder. */
        public boolean physicsEventTrace = false;
        /** Optional Minecraft key translation name; null/blank uses key.keyboard.f8. */
        public String physicsTraceKey;
        /** Collect stage timings outside recordings. Total step timing is always retained. */
        public boolean physicsDetailedTimings = false;
    }

    public static final class VehicleCache {
        /** Approximate combined heap/GPU budget for untracked sleeping vehicles. */
        public int sleepingMemoryMiB = 512;
        /** Emergency eviction starts when the JVM heap reaches this fraction. */
        public double heapHighWatermark = 0.85;
    }

    /**
     * Optional physical input overrides consumed by the client input handler. Missing or
     * empty values use runtime defaults and are deliberately not written into the config.
     * Continuous actions may define linear keyboard ramp times in seconds.
     */
    public static final class Input {
        public KeyBinding exitVehicle;
        public AxisBinding steering;
        public AxisBinding throttle;
        public AxisBinding brake;
        public AxisBinding clutch;
        public KeyBinding starter;
        public KeyBinding shiftUp;
        public KeyBinding shiftDown;
        public KeyBinding shiftModeToggle;
        public KeyBinding autoClutchToggle;
        /** Null uses the transmission's default mode. */
        public Boolean sportMode;
        public Boolean autoClutch;
        public Boolean autoRevMatch;
        public Boolean autoUpshiftLift;
        public KeyBinding rangeBoxToggle;
        public KeyBinding resetVehicle;
        /** In-game UI binding: opens the unified menu (garage + keybindings tabs). */
        public KeyBinding menu;

        /** Runtime defaults; these are deliberately not serialized into a new config file. */
        public static Input defaults() {
            Input defaults = new Input();
            defaults.exitVehicle = new KeyBinding("key.keyboard.left.shift");
            defaults.steering = new AxisBinding(1.0 / 1.6, 1.0 / 2.2,
                    new AxisKey("key.keyboard.left", -1.0),
                    new AxisKey("key.keyboard.right", 1.0));
            defaults.throttle = new AxisBinding(0.15, 0.25,
                    new AxisKey("key.keyboard.up", 1.0));
            defaults.brake = new AxisBinding(0.05, 0.15,
                    new AxisKey("key.keyboard.down", 1.0));
            defaults.clutch = new AxisBinding(0.10, 0.10,
                    new AxisKey("key.keyboard.c", 1.0));
            defaults.starter = new KeyBinding("key.keyboard.v");
            defaults.shiftUp = new KeyBinding("key.keyboard.x");
            defaults.shiftDown = new KeyBinding("key.keyboard.z");
            defaults.shiftModeToggle = new KeyBinding("key.keyboard.m");
            defaults.autoClutchToggle = new KeyBinding("key.keyboard.n");
            defaults.rangeBoxToggle = new KeyBinding("key.keyboard.b");
            defaults.resetVehicle = new KeyBinding("key.keyboard.g");
            defaults.menu = new KeyBinding("key.keyboard.y");
            return defaults;
        }
    }

    public static class KeyBinding {
        public List<String> keys;

        public KeyBinding() {
        }

        public KeyBinding(String... keys) {
            this.keys = new ArrayList<>(List.of(keys));
        }
    }

    public static class DirectionalBinding {
        public List<AxisKey> keys;

        public DirectionalBinding() {
        }

        public DirectionalBinding(AxisKey... keys) {
            this.keys = new ArrayList<>(List.of(keys));
        }
    }

    public static final class AxisBinding extends DirectionalBinding {
        public Double riseTime;
        public Double fallTime;

        public AxisBinding() {
        }

        public AxisBinding(double riseTime, double fallTime, AxisKey... keys) {
            super(keys);
            this.riseTime = riseTime;
            this.fallTime = fallTime;
        }
    }

    public static final class AxisKey {
        public String key = "";
        public double value = 0.0;

        public AxisKey() {
        }

        public AxisKey(String key, double value) {
            this.key = key;
            this.value = value;
        }
    }

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    TawamiConfig() {
    }

    /**
     * Loads the config and creates it when absent. Missing default fields are
     * merged back into an existing JSON object without discarding unknown keys.
     */
    public static TawamiConfig load(Path configDir) {
        if (configDir == null) {
            return new TawamiConfig();
        }

        Path file = configDir.resolve(FILE_NAME);
        try {
            Files.createDirectories(configDir);
            JsonObject json;
            if (Files.notExists(file)) {
                Path legacyFile = configDir.resolve(LEGACY_FILE_NAME);
                if (Files.isRegularFile(legacyFile)) {
                    try {
                        json = JsonParser.parseString(Files.readString(legacyFile, StandardCharsets.UTF_8))
                                .getAsJsonObject();
                    } catch (Exception malformedLegacy) {
                        System.err.println("[Tawami] Legacy config is malformed; preserving it at "
                                + legacyFile + ": " + malformedLegacy.getMessage());
                        json = GSON.toJsonTree(new TawamiConfig()).getAsJsonObject();
                    }
                } else {
                    json = GSON.toJsonTree(new TawamiConfig()).getAsJsonObject();
                }
            } else {
                JsonElement parsed = JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8));
                json = parsed.getAsJsonObject();
            }

            boolean changed = resetInvalidInputSection(json);
            changed |= mergeMissing(json, GSON.toJsonTree(new TawamiConfig()).getAsJsonObject());
            if (Files.notExists(file) || changed) {
                writeAtomically(file, GSON.toJson(json));
            }

            TawamiConfig config = GSON.fromJson(json, TawamiConfig.class);
            return config == null ? new TawamiConfig() : config.normalize();
        } catch (Exception e) {
            System.err.println("[Tawami] Failed to load config " + file + ": " + e.getMessage());
            return new TawamiConfig();
        }
    }

    private TawamiConfig normalize() {
        if (assetRoots == null || assetRoots.isEmpty()) {
            assetRoots = new ArrayList<>(List.of(DEFAULT_ROOT));
        }
        if (language == null || language.isBlank()) {
            language = "zh_cn";
        } else {
            language = language.toLowerCase(Locale.ROOT);
            if (!language.equals("zh_cn") && !language.equals("en_us")) {
                language = "zh_cn";
            }
        }
        if (conflict == null) {
            conflict = new Conflict();
        }
        if (input == null) {
            input = new Input();
        }
        // The unified menu key must always resolve to a usable binding; a fresh
        // config serializes input as {} so it would otherwise be null at runtime.
        if (input.menu == null || input.menu.keys == null || input.menu.keys.isEmpty()) {
            input.menu = Input.defaults().menu;
        }
        if (diagnostics == null) {
            diagnostics = new Diagnostics();
        }
        if (vehicleCache == null) {
            vehicleCache = new VehicleCache();
        }
        vehicleCache.sleepingMemoryMiB = Math.max(0, vehicleCache.sleepingMemoryMiB);
        if (!Double.isFinite(vehicleCache.heapHighWatermark)
                || vehicleCache.heapHighWatermark < 0.5
                || vehicleCache.heapHighWatermark > 0.98) {
            vehicleCache.heapHighWatermark = new VehicleCache().heapHighWatermark;
        }
        return this;
    }

    public long sleepingVehicleCacheBytes() {
        return (long) vehicleCache.sleepingMemoryMiB * 1024L * 1024L;
    }

    private static boolean mergeMissing(JsonObject target, JsonObject defaults) {
        boolean changed = false;
        for (var entry : defaults.entrySet()) {
            String key = entry.getKey();
            JsonElement defaultValue = entry.getValue();
            if (!target.has(key) || target.get(key).isJsonNull()) {
                target.add(key, defaultValue.deepCopy());
                changed = true;
            } else if (target.get(key).isJsonObject() && defaultValue.isJsonObject()) {
                changed |= mergeMissing(target.getAsJsonObject(key), defaultValue.getAsJsonObject());
            }
        }
        return changed;
    }

    /** Keeps unrelated settings usable when the input section has an invalid schema. */
    private static boolean resetInvalidInputSection(JsonObject root) {
        JsonElement input = root.get("input");
        if (input == null || input.isJsonNull()) {
            return false;
        }
        try {
            GSON.fromJson(input, Input.class);
            return false;
        } catch (RuntimeException exception) {
            System.err.println("[Tawami] Invalid input config; resetting only the input section: "
                    + exception.getMessage());
            root.add("input", GSON.toJsonTree(new Input()));
            return true;
        }
    }

    public List<File> resolveAssetRoots(File gameDir) {
        List<File> out = new ArrayList<>();
        for (String root : assetRoots) {
            if (root == null || root.isBlank()) {
                continue;
            }
            Path path = Path.of(root.trim());
            Path resolved = path.isAbsolute() ? path : gameDir == null ? path : gameDir.toPath().resolve(path);
            out.add(resolved.toAbsolutePath().normalize().toFile());
        }
        // Keep installations using the historical default asset directory working
        // without rewriting user paths in migrated JSON.
        if (assetRoots != null && assetRoots.stream().anyMatch(root -> root != null
                && root.trim().replace('\\', '/').equals(DEFAULT_ROOT))) {
            Path legacy = Path.of(LEGACY_DEFAULT_ROOT);
            Path resolved = gameDir == null ? legacy : gameDir.toPath().resolve(legacy);
            File legacyFile = resolved.toAbsolutePath().normalize().toFile();
            if (!out.contains(legacyFile)) out.add(legacyFile);
        }
        return out;
    }

    /** Atomically writes this configuration to {@code <configDir>/tawami.json}. */
    public void save(Path configDir) {
        if (configDir == null) {
            return;
        }
        try {
            Files.createDirectories(configDir);
            writeAtomically(configDir.resolve(FILE_NAME), GSON.toJson(this));
        } catch (Exception e) {
            System.err.println("[Tawami] Failed to save config: " + e.getMessage());
        }
    }

    private static void writeAtomically(Path file, String contents) throws Exception {
        Path temporary = Files.createTempFile(file.getParent(), file.getFileName().toString(), ".tmp");
        try {
            Files.writeString(temporary, contents, StandardCharsets.UTF_8);
            try {
                Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException ignored) {
                Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    public ConflictStrategy strategy() {
        return ConflictStrategy.parse(conflict == null ? null : conflict.strategy);
    }

    public boolean notifyConflicts() {
        return conflict != null && conflict.notify;
    }

    public ConflictPolicy policy() {
        return new ConflictPolicy(strategy(), notifyConflicts());
    }
}
