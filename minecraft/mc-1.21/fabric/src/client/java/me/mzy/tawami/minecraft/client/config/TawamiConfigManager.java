package me.mzy.tawami.minecraft.client.config;

import me.mzy.tawami.assets.config.TawamiConfig;
import java.io.File;
import java.nio.file.Path;
import java.util.List;

/** Owns the single loaded config instance shared by client subsystems. */
public final class TawamiConfigManager {
    private static volatile TawamiConfig current;
    private static volatile List<File> assetRoots = List.of();
    private static volatile Path configDirectory;

    private TawamiConfigManager() {
    }

    public static TawamiConfig initialize(Path configDir, File gameDir) {
        configDirectory = configDir;
        TawamiConfig loaded = TawamiConfig.load(configDir);
        current = loaded;
        assetRoots = List.copyOf(loaded.resolveAssetRoots(gameDir));
        return loaded;
    }

    public static boolean isInitialized() {
        return current != null;
    }

    public static TawamiConfig get() {
        TawamiConfig config = current;
        if (config == null) {
            throw new IllegalStateException("Tawami config has not been initialized");
        }
        return config;
    }

    public static List<File> assetRoots() {
        get();
        return assetRoots;
    }

    /** Writes the live config instance back to {@code config/tawami.json}. */
    public static boolean save() {
        return TawamiConfig.save(configDirectory, current);
    }
}
