package me.mzy.tawami.minecraft.client.gui;

import me.mzy.tawami.assets.config.TawamiConfig;
import me.mzy.tawami.assets.vehicle.VehicleCatalog;
import me.mzy.tawami.minecraft.client.config.TawamiConfigManager;
import me.mzy.tawami.minecraft.client.input.VehicleInputHandler;
import me.mzy.tawami.minecraft.network.VehicleSpawnPayload;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.util.InputUtil;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.BiConsumer;
import java.util.function.Function;

/**
 * Unified in-game menu opened with a single configurable key. A top tab bar
 * switches between the vehicle garage (BeamNG default thumbnails + PC picker),
 * the keybinding editor, and settings (language). All widgets are drawn by hand
 * so their paint order is fully controlled and they can be localized instantly.
 */
public final class GarageScreen extends Screen {
    private enum Tab { GARAGE, KEYBINDS, SETTINGS }

    // Tab bar
    private static final int TAB_Y = 8;
    private static final int TAB_H = 24;
    private static final int TAB_GAP = 6;
    // Garage layout
    private static final int HEADER_HEIGHT = 66;
    private static final int CELL_W = 112;
    private static final int CELL_H = 84;
    private static final int CELL_GAP = 8;
    private static final int ICON_W = 104;
    private static final int ICON_H = 58;
    private static final int DETAIL_WIDTH = 220;
    // Keybindings layout
    private static final int ROW_HEIGHT = 22;
    private static final int LIST_TOP = 74;
    // Shared palette
    private static final int PANEL = 0x90000000;
    private static final int PANEL_BORDER = 0xFF5B9BD5;
    private static final int TEXT = 0xFFFFFF;
    private static final int ACCENT = 0xFFFFD479;
    private static final int SELECTED = 0xFF3B6EA5;
    private static final int WAITING = 0xFFC26A3B;
    private static final int BUTTON = 0xFF35587E;
    private static final int BUTTON_HOVER = 0xFF4672A3;
    private static final int BUTTON_DISABLED = 0xFF30343A;

    private final VehicleCatalog catalog;
    private final VehicleIconCache icons;
    private final VehicleInputHandler inputHandler;
    private final Screen parent;

    private Tab activeTab = Tab.GARAGE;

    // Garage state
    private final List<String> vehicles = new ArrayList<>();
    private String query = "";
    private String selectedVehicle;
    private String selectedPc;
    private boolean searchFocused;
    private int scrollOffset;
    private int columns = 1;

    // Keybindings state: unified list of "rows", each is either a simple key or one axis key.
    private final List<KeyRow> keyRows = new ArrayList<>();
    private int selectedRow = -1;
    private int waiting = -1;

    private interface KeyRow {
        String label();
        String currentValue();
        void assign(InputUtil.Key key);
    }

    public GarageScreen(VehicleCatalog catalog, VehicleIconCache icons,
                        VehicleInputHandler inputHandler, Screen parent) {
        super(Text.literal("Tawami Menu"));
        this.catalog = catalog;
        this.icons = icons;
        this.inputHandler = inputHandler;
        this.parent = parent;
        this.vehicles.addAll(catalog.vehicleNames());
        if (!vehicles.isEmpty()) {
            selectedVehicle = vehicles.get(0);
            selectFirstPc();
        }
        buildKeyRows();
    }

    private void buildKeyRows() {
        keyRows.clear();

        // Simple key bindings
        simple(TawamiLang.tr("keybind.open_menu"), "keybind.open_menu",
                in -> in.menu, (in, b) -> in.menu = b);
        simple(TawamiLang.tr("keybind.exit_vehicle"), "keybind.exit_vehicle",
                in -> in.exitVehicle, (in, b) -> in.exitVehicle = b);

        // Axis bindings: steering has left/right, throttle/brake/clutch have one key each.
        axis(TawamiLang.tr("keybind.steer_left"), "keybind.steer_left", in -> in.steering, 0);
        axis(TawamiLang.tr("keybind.steer_right"), "keybind.steer_right", in -> in.steering, 1);
        axis(TawamiLang.tr("keybind.throttle"), "keybind.throttle", in -> in.throttle, 0);
        axis(TawamiLang.tr("keybind.brake"), "keybind.brake", in -> in.brake, 0);
        axis(TawamiLang.tr("keybind.clutch"), "keybind.clutch", in -> in.clutch, 0);

        simple(TawamiLang.tr("keybind.start_engine"), "keybind.start_engine",
                in -> in.starter, (in, b) -> in.starter = b);
        simple(TawamiLang.tr("keybind.shift_up"), "keybind.shift_up",
                in -> in.shiftUp, (in, b) -> in.shiftUp = b);
        simple(TawamiLang.tr("keybind.shift_down"), "keybind.shift_down",
                in -> in.shiftDown, (in, b) -> in.shiftDown = b);
        simple(TawamiLang.tr("keybind.shift_mode"), "keybind.shift_mode",
                in -> in.shiftModeToggle, (in, b) -> in.shiftModeToggle = b);
        simple(TawamiLang.tr("keybind.auto_clutch"), "keybind.auto_clutch",
                in -> in.autoClutchToggle, (in, b) -> in.autoClutchToggle = b);
        simple(TawamiLang.tr("keybind.range_box"), "keybind.range_box",
                in -> in.rangeBoxToggle, (in, b) -> in.rangeBoxToggle = b);
        simple(TawamiLang.tr("keybind.reset_vehicle"), "keybind.reset_vehicle",
                in -> in.resetVehicle, (in, b) -> in.resetVehicle = b);
    }

    private void simple(String label, String labelKey,
                        Function<TawamiConfig.Input, TawamiConfig.KeyBinding> getter,
                        BiConsumer<TawamiConfig.Input, TawamiConfig.KeyBinding> setter) {
        keyRows.add(new KeyRow() {
            @Override public String label() { return TawamiLang.tr(labelKey); }
            @Override public String currentValue() {
                TawamiConfig.Input in = TawamiConfigManager.get().input;
                return keyName(getter.apply(in));
            }
            @Override public void assign(InputUtil.Key key) {
                TawamiConfig.Input in = TawamiConfigManager.get().input;
                TawamiConfig.KeyBinding binding = getter.apply(in);
                if (binding == null) {
                    binding = new TawamiConfig.KeyBinding();
                    setter.accept(in, binding);
                }
                binding.keys = new ArrayList<>(List.of(key.getTranslationKey()));
            }
        });
    }

    private void axis(String label, String labelKey,
                      Function<TawamiConfig.Input, TawamiConfig.AxisBinding> getter,
                      int index) {
        keyRows.add(new KeyRow() {
            @Override public String label() { return TawamiLang.tr(labelKey); }
            @Override public String currentValue() {
                TawamiConfig.Input in = TawamiConfigManager.get().input;
                TawamiConfig.AxisBinding binding = getter.apply(in);
                if (binding == null || binding.keys == null || index >= binding.keys.size()) return "\u2014";
                return keyName(binding.keys.get(index).key);
            }
            @Override public void assign(InputUtil.Key key) {
                TawamiConfig.Input in = TawamiConfigManager.get().input;
                TawamiConfig.AxisBinding binding = getter.apply(in);
                if (binding == null) {
                    binding = defaultAxisFor(labelKey);
                    applyAxisByLabel(labelKey, binding);
                }
                if (binding.keys == null) binding.keys = new ArrayList<>();
                while (binding.keys.size() <= index) {
                    binding.keys.add(new TawamiConfig.AxisKey());
                }
                TawamiConfig.AxisKey axisKey = binding.keys.get(index);
                axisKey.key = key.getTranslationKey();
                if (axisKey.value == 0.0) {
                    axisKey.value = labelKey.contains("left") ? -1.0 : 1.0;
                }
            }
        });
    }

    private static TawamiConfig.AxisBinding defaultAxisFor(String labelKey) {
        TawamiConfig.Input def = TawamiConfig.Input.defaults();
        TawamiConfig.AxisBinding src = switch (labelKey) {
            case "keybind.steer_left", "keybind.steer_right" -> def.steering;
            case "keybind.throttle" -> def.throttle;
            case "keybind.brake" -> def.brake;
            case "keybind.clutch" -> def.clutch;
            default -> null;
        };
        return src == null ? new TawamiConfig.AxisBinding() : copyAxis(src);
    }

    // AxisBinding setters, matched by which getter identity was used (via label key).
    private void applyAxisByLabel(String labelKey, TawamiConfig.AxisBinding binding) {
        TawamiConfig.Input in = TawamiConfigManager.get().input;
        switch (labelKey) {
            case "keybind.steer_left", "keybind.steer_right" -> in.steering = binding;
            case "keybind.throttle" -> in.throttle = binding;
            case "keybind.brake" -> in.brake = binding;
            case "keybind.clutch" -> in.clutch = binding;
            default -> { }
        }
    }

    private void rebuildForLanguage() {
        // Labels are resolved lazily via TawamiLang.tr in each row, so no rebuild needed.
    }

    @Override
    protected void init() {
        columns = Math.max(1, (gridWidth() + CELL_GAP) / (CELL_W + CELL_GAP));
        clampScroll();
    }

    private void selectFirstPc() {
        List<String> pcs = catalog.pcFiles(selectedVehicle);
        selectedPc = pcs.isEmpty() ? null : pcs.get(0);
    }

    private void spawnSelected() {
        if (selectedVehicle == null) return;
        MinecraftClient client = MinecraftClient.getInstance();
        if (client.player == null) return;
        if (!ClientPlayNetworking.canSend(VehicleSpawnPayload.ID)) {
            client.player.sendMessage(Text.literal(TawamiLang.tr("garage.no_server")), false);
            return;
        }
        String pc = selectedPc == null ? "" : selectedPc;
        ClientPlayNetworking.send(new VehicleSpawnPayload(selectedVehicle, pc));
        client.player.sendMessage(Text.literal(TawamiLang.tr("garage.spawn_msg")
                + selectedVehicle + (pc.isEmpty() ? "" : " / " + pc)), false);
        client.setScreen(parent);
    }

    // ---- Garage helpers -------------------------------------------------

    private int gridWidth() {
        return Math.max(140, width - DETAIL_WIDTH - 40);
    }

    private int detailX() {
        return width - DETAIL_WIDTH - 12;
    }

    private int gridRows() {
        return Math.max(1, (height - HEADER_HEIGHT - 22) / (CELL_H + CELL_GAP));
    }

    private void ensureSelectedVisible() {
        if (selectedVehicle == null) return;
        int index = filteredIndex(selectedVehicle);
        if (index < 0) return;
        int row = index / columns;
        if (row < scrollOffset) scrollOffset = row;
        else if (row >= scrollOffset + gridRows()) scrollOffset = row - gridRows() + 1;
        clampScroll();
    }

    private void clampScroll() {
        int totalRows = (filteredVehicles().size() + columns - 1) / columns;
        scrollOffset = Math.max(0, Math.min(scrollOffset, Math.max(0, totalRows - gridRows())));
    }

    private List<String> filteredVehicles() {
        if (query.isBlank()) return vehicles;
        String needle = query.trim().toLowerCase(Locale.ROOT);
        List<String> result = new ArrayList<>();
        for (String name : vehicles) {
            if (name.toLowerCase(Locale.ROOT).contains(needle)) result.add(name);
        }
        return result;
    }

    private int filteredIndex(String name) {
        List<String> list = filteredVehicles();
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i).equals(name)) return i;
        }
        return -1;
    }

    // ---- Keybinding helpers --------------------------------------------

    private void persist() {
        TawamiConfigManager.save();
        if (inputHandler != null) inputHandler.reloadBindings();
    }

    private static String keyName(TawamiConfig.KeyBinding binding) {
        if (binding == null || binding.keys == null || binding.keys.isEmpty()) return "\u2014";
        return keyName(binding.keys.get(0));
    }

    private static String keyName(String translationKey) {
        if (translationKey == null || translationKey.isBlank()) return "\u2014";
        try {
            InputUtil.Key key = InputUtil.fromTranslationKey(translationKey);
            return Text.translatable(key.getTranslationKey()).getString();
        } catch (Exception e) {
            return translationKey;
        }
    }

    private void resetKeybinds() {
        TawamiConfig.Input defaults = TawamiConfig.Input.defaults();
        TawamiConfig.Input current = TawamiConfigManager.get().input;
        current.menu = copyBinding(defaults.menu);
        current.exitVehicle = copyBinding(defaults.exitVehicle);
        current.starter = copyBinding(defaults.starter);
        current.shiftUp = copyBinding(defaults.shiftUp);
        current.shiftDown = copyBinding(defaults.shiftDown);
        current.shiftModeToggle = copyBinding(defaults.shiftModeToggle);
        current.autoClutchToggle = copyBinding(defaults.autoClutchToggle);
        current.rangeBoxToggle = copyBinding(defaults.rangeBoxToggle);
        current.resetVehicle = copyBinding(defaults.resetVehicle);
        current.steering = copyAxis(defaults.steering);
        current.throttle = copyAxis(defaults.throttle);
        current.brake = copyAxis(defaults.brake);
        current.clutch = copyAxis(defaults.clutch);
        persist();
    }

    private static TawamiConfig.KeyBinding copyBinding(TawamiConfig.KeyBinding src) {
        if (src == null) return null;
        TawamiConfig.KeyBinding b = new TawamiConfig.KeyBinding();
        b.keys = src.keys == null ? null : new ArrayList<>(src.keys);
        return b;
    }

    private static TawamiConfig.AxisBinding copyAxis(TawamiConfig.AxisBinding src) {
        if (src == null) return null;
        TawamiConfig.AxisBinding a = new TawamiConfig.AxisBinding();
        a.riseTime = src.riseTime;
        a.fallTime = src.fallTime;
        if (src.keys != null) {
            a.keys = new ArrayList<>();
            for (TawamiConfig.AxisKey k : src.keys) {
                a.keys.add(new TawamiConfig.AxisKey(k.key, k.value));
            }
        }
        return a;
    }

    // ---- Rendering ------------------------------------------------------

    @Override
    public void render(DrawContext context, int mouseX, int mouseY, float delta) {
        super.render(context, mouseX, mouseY, delta);
        renderTabs(context);
        if (activeTab == Tab.GARAGE) renderGarage(context, mouseX, mouseY);
        else if (activeTab == Tab.KEYBINDS) renderKeybinds(context);
        else renderSettings(context);
    }

    private int tabWidth(Tab tab) {
        String label = tabLabel(tab);
        return textRenderer.getWidth(label) + 24;
    }

    private String tabLabel(Tab tab) {
        return switch (tab) {
            case GARAGE -> TawamiLang.tr("tab.garage");
            case KEYBINDS -> TawamiLang.tr("tab.keybinds");
            case SETTINGS -> TawamiLang.tr("tab.settings");
        };
    }

    private void renderTabs(DrawContext context) {
        int x = 14;
        for (Tab tab : Tab.values()) {
            boolean active = tab == activeTab;
            int w = tabWidth(tab);
            context.fill(x, TAB_Y, x + w, TAB_Y + TAB_H, active ? SELECTED : PANEL);
            context.fill(x, TAB_Y, x + w, TAB_Y + 1, PANEL_BORDER);
            context.fill(x, TAB_Y + TAB_H - 1, x + w, TAB_Y + TAB_H, PANEL_BORDER);
            context.fill(x, TAB_Y, x + 1, TAB_Y + TAB_H, PANEL_BORDER);
            context.fill(x + w - 1, TAB_Y, x + w, TAB_Y + TAB_H, PANEL_BORDER);
            int labelW = textRenderer.getWidth(tabLabel(tab));
            context.drawTextWithShadow(textRenderer, tabLabel(tab),
                    x + (w - labelW) / 2, TAB_Y + (TAB_H - 8) / 2, active ? ACCENT : 0xBFD0E0);
            x += w + TAB_GAP;
        }
    }

    private void renderGarage(DrawContext context, int mouseX, int mouseY) {
        // Search bar
        context.drawTextWithShadow(textRenderer, TawamiLang.tr("title.garage"), 14, 41, ACCENT);
        int searchX = 150;
        int searchW = Math.max(80, Math.min(240, gridWidth() - 160));
        int searchY = 37;
        context.fill(searchX - 2, searchY - 2, searchX + searchW + 2, searchY + 16,
                searchFocused ? 0xFF2C5A8A : PANEL_BORDER);
        context.fill(searchX, searchY, searchX + searchW, searchY + 14, 0xFF000000);
        String shown = query.isEmpty() ? TawamiLang.tr("garage.search") : query;
        int color = query.isEmpty() ? 0x808080 : TEXT;
        context.drawTextWithShadow(textRenderer, shown, searchX + 4, searchY + 3, color);

        List<String> visible = filteredVehicles();
        int startRow = scrollOffset;
        int visibleRows = gridRows();
        int gridX = 14;
        int gridY = HEADER_HEIGHT;

        for (int slot = 0; slot < columns * visibleRows; slot++) {
            int row = startRow + slot / columns;
            int col = slot % columns;
            int index = row * columns + col;
            if (index >= visible.size()) break;
            String name = visible.get(index);
            int cx = gridX + col * (CELL_W + CELL_GAP);
            int cy = gridY + (row - startRow) * (CELL_H + CELL_GAP);

            boolean selected = name.equals(selectedVehicle);
            context.fill(cx - 2, cy - 2, cx + CELL_W + 2, cy + CELL_H + 2,
                    selected ? ACCENT : PANEL_BORDER);
            context.fill(cx, cy, cx + CELL_W, cy + CELL_H, 0xFF181C22);

            Identifier icon = icons.get(name);
            int ix = cx + (CELL_W - ICON_W) / 2;
            context.drawTexture(icon, ix, cy + 3, 0, 0, ICON_W, ICON_H, ICON_W, ICON_H);

            String label = name.length() > 16 ? name.substring(0, 15) + "\u2026" : name;
            int labelW = textRenderer.getWidth(label);
            context.drawTextWithShadow(textRenderer, label,
                    cx + (CELL_W - labelW) / 2, cy + ICON_H + 7, selected ? ACCENT : TEXT);
        }

        // Scroll hint / page indicator
        int totalRows = (visible.size() + columns - 1) / columns;
        int page = totalRows == 0 ? 0 : Math.min(totalRows, scrollOffset + 1);
        int totalPages = Math.max(1, totalRows - visibleRows + 1);
        if (visible.isEmpty()) {
            context.drawTextWithShadow(textRenderer, TawamiLang.tr("garage.empty"), 14, gridY + 20, TEXT);
        } else {
            String hint = TawamiLang.tr("garage.scroll_hint", visible.size(), page, totalPages);
            context.drawTextWithShadow(textRenderer, hint, 14, height - 16, 0x9FB0C0);
        }

        // Detail panel (drawn AFTER grid, but our buttons are hand-drawn AFTER this).
        int dx = detailX();
        context.fill(dx - 4, HEADER_HEIGHT - 12, dx + DETAIL_WIDTH - 8, height - 8, PANEL);
        context.fill(dx - 4, HEADER_HEIGHT - 12, dx + DETAIL_WIDTH - 8, HEADER_HEIGHT - 11, PANEL_BORDER);
        context.fill(dx - 4, height - 9, dx + DETAIL_WIDTH - 8, height - 8, PANEL_BORDER);
        context.fill(dx - 4, HEADER_HEIGHT - 12, dx - 3, height - 8, PANEL_BORDER);
        context.fill(dx + DETAIL_WIDTH - 9, HEADER_HEIGHT - 12, dx + DETAIL_WIDTH - 8, height - 8, PANEL_BORDER);

        if (selectedVehicle != null) {
            context.drawTextWithShadow(textRenderer, Text.literal(selectedVehicle), dx + 6, HEADER_HEIGHT - 4, ACCENT);
            context.drawTextWithShadow(textRenderer, TawamiLang.tr("garage.configs"), dx + 6, HEADER_HEIGHT + 14, TEXT);
            List<String> pcs = catalog.pcFiles(selectedVehicle);
            int pcY = HEADER_HEIGHT + 30;
            int maxRows = Math.max(0, (height - 150 - pcY) / 15);
            for (int i = 0; i < Math.min(pcs.size(), maxRows); i++) {
                String pc = pcs.get(i);
                boolean sel = pc.equals(selectedPc);
                int y = pcY + i * 15;
                if (sel) context.fill(dx + 4, y - 2, dx + DETAIL_WIDTH - 16, y + 12, SELECTED);
                String pcLabel = pc.length() > 24 ? pc.substring(0, 23) + "\u2026" : pc;
                context.drawTextWithShadow(textRenderer, pcLabel, dx + 8, y, sel ? ACCENT : 0xC8D4E0);
            }
        }

        // Hand-drawn buttons (painted last, so never covered by the panel).
        int bx = dx + 4;
        int bw = (DETAIL_WIDTH - 16 - 6) / 2;
        drawButton(context, bx, height - 88, bw, 22, TawamiLang.tr("garage.prev"),
                mouseX, mouseY, selectedVehicle != null && vehicles.indexOf(selectedVehicle) > 0);
        drawButton(context, bx + bw + 6, height - 88, bw, 22, TawamiLang.tr("garage.next"),
                mouseX, mouseY, selectedVehicle != null && vehicles.indexOf(selectedVehicle) < vehicles.size() - 1);
        boolean canSpawn = selectedVehicle != null && ClientPlayNetworking.canSend(VehicleSpawnPayload.ID);
        drawButton(context, bx, height - 58, DETAIL_WIDTH - 16, 30, TawamiLang.tr("garage.spawn"),
                mouseX, mouseY, canSpawn);

        // Hover tooltip
        if (mouseX >= gridX && mouseX < gridX + columns * (CELL_W + CELL_GAP)
                && mouseY >= gridY && mouseY < gridY + visibleRows * (CELL_H + CELL_GAP)) {
            int col = (int) ((mouseX - gridX) / (CELL_W + CELL_GAP));
            int rowInView = (int) ((mouseY - gridY) / (CELL_H + CELL_GAP));
            int index = (startRow + rowInView) * columns + col;
            if (col >= 0 && col < columns && rowInView >= 0 && rowInView < visibleRows
                    && index >= 0 && index < visible.size()) {
                context.drawTooltip(textRenderer, Text.literal(visible.get(index)), mouseX, mouseY);
            }
        }
    }

    private void drawButton(DrawContext context, int x, int y, int w, int h,
                            String label, int mouseX, int mouseY, boolean enabled) {
        boolean hover = enabled && mouseX >= x && mouseX <= x + w && mouseY >= y && mouseY <= y + h;
        int bg = !enabled ? BUTTON_DISABLED : (hover ? BUTTON_HOVER : BUTTON);
        context.fill(x, y, x + w, y + h, bg);
        context.fill(x, y, x + w, y + 1, PANEL_BORDER);
        context.fill(x, y + h - 1, x + w, y + h, PANEL_BORDER);
        context.fill(x, y, x + 1, y + h, PANEL_BORDER);
        context.fill(x + w - 1, y, x + w, y + h, PANEL_BORDER);
        int tw = textRenderer.getWidth(label);
        context.drawTextWithShadow(textRenderer, label,
                x + (w - tw) / 2, y + (h - 8) / 2, enabled ? TEXT : 0x808890);
    }

    private boolean hitButton(int mouseX, int mouseY, int x, int y, int w, int h) {
        return mouseX >= x && mouseX <= x + w && mouseY >= y && mouseY <= y + h;
    }

    private void renderKeybinds(DrawContext context) {
        context.drawTextWithShadow(textRenderer, TawamiLang.tr("title.keybinds"),
                width / 2 - textRenderer.getWidth(TawamiLang.tr("title.keybinds")) / 2, 42, ACCENT);
        String hint = TawamiLang.tr("keybind.hint");
        context.drawTextWithShadow(textRenderer, hint,
                width / 2 - textRenderer.getWidth(hint) / 2, 56, 0x9FB0C0);

        int listX = width / 2 - 210;
        int listW = 420;
        int maxRows = Math.max(1, (height - LIST_TOP - 44) / ROW_HEIGHT);
        int scroll = Math.max(0, Math.min(keyScroll, Math.max(0, keyRows.size() - maxRows)));
        for (int i = scroll; i < Math.min(keyRows.size(), scroll + maxRows); i++) {
            int y = LIST_TOP + (i - scroll) * ROW_HEIGHT;
            int bg = i == waiting ? WAITING : (i == selectedRow ? SELECTED : (i % 2 == 0 ? PANEL : 0x60000000));
            context.fill(listX, y, listX + listW, y + ROW_HEIGHT - 2, bg);
            context.fill(listX, y, listX + listW, y + ROW_HEIGHT - 2, PANEL_BORDER);

            String label = keyRows.get(i).label();
            context.drawTextWithShadow(textRenderer, label, listX + 8, y + 6, TEXT);

            String value = i == waiting ? TawamiLang.tr("keybind.waiting") : keyRows.get(i).currentValue();
            int valueW = textRenderer.getWidth(value);
            context.drawTextWithShadow(textRenderer, value,
                    listX + listW - valueW - 10, y + 6, i == waiting ? ACCENT : 0xBFD0E0);
        }
        if (keyRows.size() > maxRows) {
            String s = (scroll + 1) + "/" + Math.max(1, keyRows.size() - maxRows + 1);
            context.drawTextWithShadow(textRenderer, s,
                    listX + listW - textRenderer.getWidth(s), height - 34, 0x9FB0C0);
        }

        drawButton(context, width / 2 - 80, height - 28, 160, 22, TawamiLang.tr("keybind.reset"),
                mouseXCache, mouseYCache, true);
    }

    private int keyScroll = 0;
    private int mouseXCache = -1;
    private int mouseYCache = -1;

    private void renderSettings(DrawContext context) {
        context.drawTextWithShadow(textRenderer, TawamiLang.tr("title.settings"),
                width / 2 - textRenderer.getWidth(TawamiLang.tr("title.settings")) / 2, 48, ACCENT);

        int panelX = width / 2 - 200;
        int panelW = 400;
        int panelY = 84;
        context.fill(panelX, panelY, panelX + panelW, panelY + 132, PANEL);
        context.fill(panelX, panelY, panelX + panelW, panelY + 1, PANEL_BORDER);
        context.fill(panelX, panelY + 131, panelX + panelW, panelY + 132, PANEL_BORDER);

        context.drawTextWithShadow(textRenderer, TawamiLang.tr("setting.language"),
                panelX + 16, panelY + 14, TEXT);
        context.drawTextWithShadow(textRenderer, TawamiLang.tr("setting.language_hint"),
                panelX + 16, panelY + 30, 0x9FB0C0);

        int bw = 150;
        int by = panelY + 48;
        drawButton(context, panelX + 16, by, bw, 28, TawamiLang.tr("setting.chinese"),
                mouseXCache, mouseYCache, !TawamiLang.isChinese());
        drawButton(context, panelX + panelW - 16 - bw, by, bw, 28, TawamiLang.tr("setting.english"),
                mouseXCache, mouseYCache, TawamiLang.isChinese());

        context.drawTextWithShadow(textRenderer, TawamiLang.tr("setting.restart_hint"),
                panelX + 16, panelY + 96, 0x9FB0C0);
    }

    // ---- Input ----------------------------------------------------------

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (button != GLFW.GLFW_MOUSE_BUTTON_LEFT) {
            return super.mouseClicked(mouseX, mouseY, button);
        }
        // Tab bar
        if (mouseY >= TAB_Y && mouseY <= TAB_Y + TAB_H) {
            int x = 14;
            for (Tab tab : Tab.values()) {
                int w = tabWidth(tab);
                if (mouseX >= x && mouseX <= x + w) {
                    selectTab(tab);
                    return true;
                }
                x += w + TAB_GAP;
            }
        }
        if (activeTab == Tab.GARAGE) return garageMouseClicked(mouseX, mouseY);
        if (activeTab == Tab.KEYBINDS) return keybindsMouseClicked(mouseX, mouseY);
        return settingsMouseClicked(mouseX, mouseY);
    }

    private void selectTab(Tab tab) {
        if (activeTab == tab) return;
        activeTab = tab;
        searchFocused = false;
        waiting = -1;
    }

    private boolean garageMouseClicked(double mouseX, double mouseY) {
        int searchX = 150;
        int searchW = Math.max(80, Math.min(240, gridWidth() - 160));
        searchFocused = mouseX >= searchX && mouseX <= searchX + searchW
                && mouseY >= 35 && mouseY <= 55;
        if (searchFocused) return true;

        int dx = detailX();
        int bw = (DETAIL_WIDTH - 16 - 6) / 2;
        // Buttons
        if (hitButton((int) mouseX, (int) mouseY, dx + 4, height - 88, bw, 22)) {
            if (selectedVehicle != null) {
                int i = vehicles.indexOf(selectedVehicle);
                if (i > 0) {
                    selectedVehicle = vehicles.get(i - 1);
                    selectFirstPc();
                    ensureSelectedVisible();
                }
            }
            return true;
        }
        if (hitButton((int) mouseX, (int) mouseY, dx + 4 + bw + 6, height - 88, bw, 22)) {
            if (selectedVehicle != null) {
                int i = vehicles.indexOf(selectedVehicle);
                if (i >= 0 && i < vehicles.size() - 1) {
                    selectedVehicle = vehicles.get(i + 1);
                    selectFirstPc();
                    ensureSelectedVisible();
                }
            }
            return true;
        }
        if (hitButton((int) mouseX, (int) mouseY, dx + 4, height - 58, DETAIL_WIDTH - 16, 30)) {
            if (selectedVehicle != null && ClientPlayNetworking.canSend(VehicleSpawnPayload.ID)) {
                spawnSelected();
            }
            return true;
        }

        // PC list
        if (mouseX >= dx && mouseX <= dx + DETAIL_WIDTH - 8 && selectedVehicle != null) {
            List<String> pcs = catalog.pcFiles(selectedVehicle);
            int pcY = HEADER_HEIGHT + 30;
            int idx = (int) ((mouseY - pcY) / 15);
            if (idx >= 0 && idx < pcs.size()) {
                selectedPc = pcs.get(idx);
                return true;
            }
        }

        // Grid
        int gridY = HEADER_HEIGHT;
        int col = (int) ((mouseX - 14) / (CELL_W + CELL_GAP));
        int rowInView = (int) ((mouseY - gridY) / (CELL_H + CELL_GAP));
        if (col >= 0 && col < columns && rowInView >= 0) {
            List<String> visible = filteredVehicles();
            int index = (scrollOffset + rowInView) * columns + col;
            if (index >= 0 && index < visible.size()) {
                selectedVehicle = visible.get(index);
                selectFirstPc();
                return true;
            }
        }
        return false;
    }

    private boolean keybindsMouseClicked(double mouseX, double mouseY) {
        int listX = width / 2 - 210;
        int listW = 420;
        // Reset button
        if (hitButton((int) mouseX, (int) mouseY, width / 2 - 80, height - 28, 160, 22)) {
            resetKeybinds();
            return true;
        }
        if (mouseX < listX || mouseX > listX + listW) return false;
        int maxRows = Math.max(1, (height - LIST_TOP - 44) / ROW_HEIGHT);
        int scroll = Math.max(0, Math.min(keyScroll, Math.max(0, keyRows.size() - maxRows)));
        int row = (int) ((mouseY - LIST_TOP) / ROW_HEIGHT);
        if (row >= 0 && row < maxRows) {
            int idx = scroll + row;
            if (idx >= 0 && idx < keyRows.size()) {
                selectedRow = idx;
                waiting = idx;
                return true;
            }
        }
        return false;
    }

    private boolean settingsMouseClicked(double mouseX, double mouseY) {
        int panelX = width / 2 - 200;
        int panelW = 400;
        int bw = 150;
        int by = 84 + 48;
        if (hitButton((int) mouseX, (int) mouseY, panelX + 16, by, bw, 28)) {
            setLanguage("zh_cn");
            return true;
        }
        if (hitButton((int) mouseX, (int) mouseY, panelX + panelW - 16 - bw, by, bw, 28)) {
            setLanguage("en_us");
            return true;
        }
        return false;
    }

    private void setLanguage(String code) {
        TawamiConfig config = TawamiConfigManager.get();
        if (code.equals(config.language)) return;
        config.language = code;
        TawamiConfigManager.save();
        rebuildForLanguage();
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double horizontal, double vertical) {
        if (activeTab == Tab.GARAGE) {
            int before = scrollOffset;
            clampScroll();
            scrollOffset -= vertical > 0 ? 1 : -1;
            clampScroll();
            return scrollOffset != before;
        }
        if (activeTab == Tab.KEYBINDS) {
            int maxRows = Math.max(1, (height - LIST_TOP - 44) / ROW_HEIGHT);
            int before = keyScroll;
            keyScroll -= vertical > 0 ? 1 : -1;
            keyScroll = Math.max(0, Math.min(keyScroll, Math.max(0, keyRows.size() - maxRows)));
            return keyScroll != before;
        }
        return false;
    }

    @Override
    public boolean charTyped(char chr, int modifiers) {
        if (activeTab == Tab.GARAGE && searchFocused) {
            if (chr == ' ' || !Character.isISOControl(chr)) {
                query += chr;
                scrollOffset = 0;
                return true;
            }
        }
        return super.charTyped(chr, modifiers);
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (activeTab == Tab.KEYBINDS && waiting >= 0) {
            if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
                waiting = -1;
                return true;
            }
            InputUtil.Key key = InputUtil.fromKeyCode(keyCode, scanCode);
            keyRows.get(waiting).assign(key);
            waiting = -1;
            persist();
            return true;
        }
        if (activeTab == Tab.GARAGE && searchFocused) {
            if (keyCode == GLFW.GLFW_KEY_BACKSPACE && !query.isEmpty()) {
                query = query.substring(0, query.length() - 1);
                scrollOffset = 0;
                return true;
            }
            if (keyCode == GLFW.GLFW_KEY_ESCAPE || keyCode == GLFW.GLFW_KEY_ENTER) {
                searchFocused = false;
                return true;
            }
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override
    public void renderBackground(DrawContext context, int mouseX, int mouseY, float delta) {
        mouseXCache = mouseX;
        mouseYCache = mouseY;
        super.renderBackground(context, mouseX, mouseY, delta);
    }

    @Override
    public boolean shouldCloseOnEsc() {
        return true;
    }

    @Override
    public void close() {
        MinecraftClient.getInstance().setScreen(parent);
    }
}
