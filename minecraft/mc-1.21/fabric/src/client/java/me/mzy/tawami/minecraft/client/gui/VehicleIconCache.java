package me.mzy.tawami.minecraft.client.gui;

import me.mzy.tawami.assets.vehicle.ResolvedEntry;
import me.mzy.tawami.assets.vehicle.VehicleCatalog;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.texture.AbstractTexture;
import net.minecraft.client.texture.NativeImage;
import net.minecraft.client.texture.NativeImageBackedTexture;
import net.minecraft.util.Identifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.imageio.ImageIO;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Loads each vehicle's BeamNG {@code default.jpg} into a GPU texture on demand.
 * Icons are decoded lazily (the garage has ~130 vehicles) and cached for the
 * lifetime of the client, so reopening the screen is instant.
 */
public final class VehicleIconCache {
    private static final Logger LOGGER = LoggerFactory.getLogger("tawami");
    private static final String NAMESPACE = "tawami";
    private static final String MISSING_PATH = "gui/vehicle_icon_missing";

    // Icons are drawn at this size on screen. Decoding straight to it keeps the
    // per-image pixel copy tiny and the VRAM footprint low.
    private static final int ICON_W = 104;
    private static final int ICON_H = 58;

    private final VehicleCatalog catalog;
    private final Map<String, Identifier> textures = new HashMap<>();
    private final Map<String, Boolean> missing = new HashMap<>();
    private int nextId;

    public VehicleIconCache(VehicleCatalog catalog) {
        this.catalog = catalog;
    }

    /**
     * Returns the texture id for a vehicle icon, or a neutral placeholder when the
     * asset pack has no icon or decoding fails. Never throws.
     */
    public Identifier get(String vehicleName) {
        if (vehicleName == null) {
            return placeholder();
        }
        String key = vehicleName.toLowerCase(Locale.ROOT);
        Identifier cached = textures.get(key);
        if (cached != null) {
            return cached;
        }
        if (missing.containsKey(key)) {
            return placeholder();
        }

        ResolvedEntry entry = catalog.iconEntry(vehicleName);
        if (entry == null) {
            missing.put(key, true);
            return placeholder();
        }
        try {
            byte[] bytes = entry.readBytes();
            NativeImage image = decodeImage(bytes);
            NativeImageBackedTexture texture = new NativeImageBackedTexture(image);
            Identifier id = Identifier.of(NAMESPACE, "garage_icon_" + nextId++);
            MinecraftClient.getInstance().getTextureManager().registerTexture(id, texture);
            textures.put(key, id);
            return id;
        } catch (IOException | RuntimeException e) {
            LOGGER.warn("[Tawami] Failed to decode vehicle icon for {}: {}", vehicleName, e.getMessage());
            missing.put(key, true);
            return placeholder();
        }
    }

    /**
     * Decodes a BeamNG JPEG thumbnail into a {@link NativeImage}.
     *
     * <p>We deliberately do <b>not</b> use {@code NativeImage.read(byte[])} here.
     * That method hands the whole encoded image to LWJGL's thread-local
     * {@code MemoryStack}; when called from the GUI render thread the stack is
     * already in use by the current frame and a normal ~200 KB thumbnail
     * overflows it with {@code OutOfMemoryError: Out of stack space}, crashing
     * the game while painting the first garage cell.
     *
     * <p>Instead we decode with the JDK's ImageIO (pure Java, no LWJGL stack),
     * scale to the on-screen size, and copy pixels with {@code setPixel}, which
     * writes straight to native memory without allocating on the LWJGL stack.
     */
    private static NativeImage decodeImage(byte[] bytes) throws IOException {
        BufferedImage buffered = ImageIO.read(new ByteArrayInputStream(bytes));
        if (buffered == null) {
            throw new IOException("Unsupported image format");
        }
        BufferedImage scaled = new BufferedImage(ICON_W, ICON_H, BufferedImage.TYPE_INT_ARGB);
        Graphics2D graphics = scaled.createGraphics();
        try {
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION,
                    RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            graphics.drawImage(buffered, 0, 0, ICON_W, ICON_H, null);
        } finally {
            graphics.dispose();
        }
        int[] pixels = new int[ICON_W * ICON_H];
        scaled.getRGB(0, 0, ICON_W, ICON_H, pixels, 0, ICON_W);
        // NativeImage.setColor stores an ABGR-packed int straight into off-heap
        // memory, so it never touches the LWJGL thread stack that read() blows.
        NativeImage image = new NativeImage(NativeImage.Format.RGBA, ICON_W, ICON_H, true);
        for (int y = 0; y < ICON_H; y++) {
            for (int x = 0; x < ICON_W; x++) {
                int argb = pixels[y * ICON_W + x];
                int a = (argb >>> 24) & 0xFF;
                int r = (argb >>> 16) & 0xFF;
                int g = (argb >>> 8) & 0xFF;
                int b = argb & 0xFF;
                image.setColor(x, y, (a << 24) | (b << 16) | (g << 8) | r);
            }
        }
        return image;
    }

    private static Identifier placeholder() {
        return Identifier.of(NAMESPACE, MISSING_PATH);
    }

    /** Releases all decoded textures; called on client shutdown. */
    public void close() {
        MinecraftClient client = MinecraftClient.getInstance();
        for (Identifier id : textures.values()) {
            AbstractTexture texture = client.getTextureManager().getTexture(id);
            if (texture instanceof NativeImageBackedTexture backed) {
                backed.close();
            }
        }
        textures.clear();
        missing.clear();
    }
}
