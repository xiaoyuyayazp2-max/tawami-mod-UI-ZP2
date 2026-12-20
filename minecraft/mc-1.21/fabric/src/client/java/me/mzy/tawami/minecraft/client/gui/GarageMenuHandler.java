package me.mzy.tawami.minecraft.client.gui;

import me.mzy.tawami.assets.config.TawamiConfig;
import me.mzy.tawami.assets.vehicle.VehicleCatalog;
import me.mzy.tawami.minecraft.client.config.TawamiConfigManager;
import me.mzy.tawami.minecraft.client.input.VehicleInputHandler;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.util.InputUtil;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.List;

/**
 * Polls the single configurable menu key each client tick and opens the unified
 * garage/keybindings screen on a rising edge. The binding is re-read from the live
 * config every tick, so rebinding "Open menu" in the keybindings tab is instant.
 */
public final class GarageMenuHandler {
    private final VehicleCatalog catalog;
    private final VehicleIconCache icons;
    private final VehicleInputHandler inputHandler;

    private boolean menuWasPressed;

    public GarageMenuHandler(VehicleCatalog catalog, VehicleIconCache icons, VehicleInputHandler inputHandler) {
        this.catalog = catalog;
        this.icons = icons;
        this.inputHandler = inputHandler;
    }

    public void tick(MinecraftClient client) {
        if (client.currentScreen != null || client.player == null || client.world == null) {
            menuWasPressed = false;
            return;
        }
        long window = client.getWindow().getHandle();
        TawamiConfig.Input input = TawamiConfigManager.get().input;

        boolean menu = pressed(window, input.menu);

        if (menu && !menuWasPressed) {
            client.setScreen(new GarageScreen(catalog, icons, inputHandler, null));
        }

        menuWasPressed = menu;
    }

    private static boolean pressed(long window, TawamiConfig.KeyBinding binding) {
        if (binding == null || binding.keys == null || binding.keys.isEmpty()) return false;
        for (String translationKey : binding.keys) {
            if (translationKey == null || translationKey.isBlank()) continue;
            try {
                InputUtil.Key key = InputUtil.fromTranslationKey(translationKey.trim());
                if (key.getCategory() == InputUtil.Type.MOUSE) {
                    if (GLFW.glfwGetMouseButton(window, key.getCode()) == GLFW.GLFW_PRESS) return true;
                } else if (InputUtil.isKeyPressed(window, key.getCode())) {
                    return true;
                }
            } catch (IllegalArgumentException ignored) {
                // Invalid keys are ignored, matching VehicleInputHandler behaviour.
            }
        }
        return false;
    }

    public void close() {
        icons.close();
    }
}
