package me.mzy.tawami.assets.vehicle;

import java.io.File;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * Lightweight client-side index used by command completion and the in-game garage.
 *
 * <p>Only path names are inspected; JBeam and PC contents are not parsed. The
 * result is immutable and intended to be built once after asset roots have been
 * configured, rather than rescanning folders and archives for every Tab press.
 * Each vehicle's BeamNG default thumbnail ({@code vehicles/<name>/default.jpg})
 * is recorded so the garage screen can render the stock vehicle icon.
 */
public final class VehicleCatalog {
    private final Map<String, List<String>> pcFilesByVehicle;
    private final Map<String, ResolvedEntry> iconByVehicle;

    private VehicleCatalog(Map<String, List<String>> pcFilesByVehicle,
                           Map<String, ResolvedEntry> iconByVehicle) {
        this.pcFilesByVehicle = pcFilesByVehicle;
        this.iconByVehicle = iconByVehicle;
    }

    public static VehicleCatalog scan(List<File> roots) {
        Map<String, MutableVehicle> discovered = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        AssetDiscovery.visit(roots, entry -> collect(entry, discovered));

        Map<String, List<String>> result = new LinkedHashMap<>();
        Map<String, ResolvedEntry> icons = new LinkedHashMap<>();
        for (Map.Entry<String, MutableVehicle> entry : discovered.entrySet()) {
            MutableVehicle vehicle = entry.getValue();
            if (vehicle.hasJbeam) {
                result.put(entry.getKey(), List.copyOf(vehicle.pcFiles.values()));
                if (vehicle.icon != null) {
                    icons.put(entry.getKey(), vehicle.icon);
                }
            }
        }
        return new VehicleCatalog(
                Collections.unmodifiableMap(new LinkedHashMap<>(result)),
                Collections.unmodifiableMap(new LinkedHashMap<>(icons)));
    }

    public List<String> vehicleNames() {
        return List.copyOf(pcFilesByVehicle.keySet());
    }

    public List<String> pcFiles(String vehicleName) {
        if (vehicleName == null) {
            return List.of();
        }
        for (Map.Entry<String, List<String>> entry : pcFilesByVehicle.entrySet()) {
            if (entry.getKey().equalsIgnoreCase(vehicleName)) {
                return entry.getValue();
            }
        }
        return List.of();
    }

    /**
     * The BeamNG default thumbnail for a vehicle, or {@code null} when the asset
     * pack ships no icon. The entry can be read from a folder or a zip container
     * via {@link ResolvedEntry#readBytes()}.
     */
    public ResolvedEntry iconEntry(String vehicleName) {
        if (vehicleName == null) {
            return null;
        }
        for (Map.Entry<String, ResolvedEntry> entry : iconByVehicle.entrySet()) {
            if (entry.getKey().equalsIgnoreCase(vehicleName)) {
                return entry.getValue();
            }
        }
        return null;
    }

    private static void collect(ResolvedEntry entry, Map<String, MutableVehicle> discovered) {
        String path = entry.logicalPath().replace('\\', '/');
        String[] segments = path.split("/");
        for (int i = 0; i + 2 < segments.length; i++) {
            if (!segments[i].equalsIgnoreCase("vehicles")) {
                continue;
            }
            String namespace = segments[i + 1].toLowerCase(Locale.ROOT);
            if (namespace.isBlank() || namespace.equals("common")) {
                return;
            }
            String realPath = entry.entryName().replace('\\', '/');
            String realFileName = realPath.substring(realPath.lastIndexOf('/') + 1);
            String lowerFileName = segments[segments.length - 1].toLowerCase(Locale.ROOT);
            MutableVehicle vehicle = discovered.computeIfAbsent(namespace, ignored -> new MutableVehicle());
            if (lowerFileName.endsWith(".jbeam")) {
                vehicle.hasJbeam = true;
            } else if (lowerFileName.endsWith(".pc")) {
                vehicle.pcFiles.putIfAbsent(lowerFileName, realFileName);
            } else if (lowerFileName.equals("default.jpg") && segments.length == i + 3) {
                vehicle.icon = entry;
            }
            return;
        }
    }

    private static final class MutableVehicle {
        private boolean hasJbeam;
        private ResolvedEntry icon;
        private final Map<String, String> pcFiles = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
    }
}
