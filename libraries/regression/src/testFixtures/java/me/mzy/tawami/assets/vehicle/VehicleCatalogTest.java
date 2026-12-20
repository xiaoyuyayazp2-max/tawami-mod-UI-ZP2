package me.mzy.tawami.assets.vehicle;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

class VehicleCatalogTest {
    @TempDir
    Path tempDir;

    @Test
    void indexesFolderAndZipContainersWithoutParsingTheirContents() throws IOException {
        Path folderContainer = tempDir.resolve("folder-mod");
        write(folderContainer.resolve("vehicles/Pickup/pickup.jbeam"));
        write(folderContainer.resolve("vehicles/Pickup/D15.pc"));
        write(folderContainer.resolve("vehicles/Pickup/offroad.PC"));
        write(folderContainer.resolve("vehicles/Pickup/default.jpg"));
        write(folderContainer.resolve("vehicles/common/shared.jbeam"));
        write(folderContainer.resolve("vehicles/mesh_only/model.dae"));

        Path zipContainer = tempDir.resolve("wrapped-mod.zip");
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(zipContainer))) {
            add(zip, "wrapped/vehicles/covet/covet.jbeam");
            add(zip, "wrapped/vehicles/covet/DX.pc");
            add(zip, "wrapped/vehicles/covet/default.jpg");
        }

        VehicleCatalog catalog = VehicleCatalog.scan(List.of(tempDir.toFile()));

        assertEquals(List.of("covet", "pickup"), catalog.vehicleNames());
        assertEquals(List.of("DX.pc"), catalog.pcFiles("COVET"));
        assertEquals(List.of("D15.pc", "offroad.PC"), catalog.pcFiles("pickup"));
        assertEquals(List.of(), catalog.pcFiles("common"));
        assertEquals(List.of(), catalog.pcFiles("mesh_only"));
        assertNotNull(catalog.iconEntry("pickup"));
        assertNotNull(catalog.iconEntry("COVET"));
        assertNull(catalog.iconEntry("mesh_only"));
    }

    private static void write(Path path) throws IOException {
        Files.createDirectories(path.getParent());
        Files.writeString(path, "not parsed");
    }

    @Test
    void indexesNestedArchivesAndDirectUserVehiclesRootTogether() throws IOException {
        Path mods = tempDir.resolve("mods");
        Files.createDirectories(mods.resolve("repo/deep"));
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(mods.resolve("repo/deep/ccf.zip")))) {
            add(zip, "vehicles/ccf/ccf.jbeam");
            add(zip, "vehicles/ccf/Base.pc");
        }
        Path vehicles = tempDir.resolve("user/vehicles");
        write(vehicles.resolve("ccf/MyTune.pc"));
        write(vehicles.resolve("config_only/Lonely.pc"));

        VehicleCatalog catalog = VehicleCatalog.scan(List.of(mods.toFile(), vehicles.toFile()));
        assertEquals(List.of("ccf"), catalog.vehicleNames());
        assertEquals(List.of("Base.pc", "MyTune.pc"), catalog.pcFiles("ccf"));
    }

    private static void add(ZipOutputStream zip, String path) throws IOException {
        zip.putNextEntry(new ZipEntry(path));
        zip.write("not parsed".getBytes());
        zip.closeEntry();
    }
}
