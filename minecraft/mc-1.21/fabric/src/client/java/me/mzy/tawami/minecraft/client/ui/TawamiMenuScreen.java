package me.mzy.tawami.minecraft.client.ui;

import me.mzy.tawami.assets.config.TawamiConfig;
import me.mzy.tawami.assets.material.VehiclePaintColor;
import me.mzy.tawami.assets.vehicle.VehicleCatalog;
import me.mzy.tawami.minecraft.client.ClientVehicleManager;
import me.mzy.tawami.minecraft.client.TawamiClient;
import me.mzy.tawami.minecraft.client.config.TawamiConfigManager;
import me.mzy.tawami.minecraft.client.input.VehicleInputHandler;
import me.mzy.tawami.minecraft.client.render.BeamDebugRenderer;
import me.mzy.tawami.minecraft.client.render.LatchDebugRenderer;
import me.mzy.tawami.minecraft.network.VehicleSpawnPayload;
import me.mzy.tawami.simulation.physics.SoftBodyVehicle;
import me.mzy.tawami.simulation.physics.electrics.ElectricSignals;
import me.mzy.tawami.simulation.physics.lights.VehicleLighting;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.client.gui.widget.SliderWidget;
import net.minecraft.client.gui.widget.TextFieldWidget;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

/**
 * Minecraft-native menu integrating spawning, paint selection, transmission,
 * lights, debug toggles, gamepad settings and live collision softness tuning.
 * Follows the game language (Chinese for zh_* languages, English otherwise).
 * Commands remain available alongside this screen.
 *
 * The Spawn page shows a thumbnail grid built from each vehicle's BeamNG
 * {@code default.jpg} (search + paging + detail panel), while all other pages
 * keep the original functionality.
 */
public final class TawamiMenuScreen extends Screen {
    private static volatile boolean openRequested;
    private static volatile VehicleCatalog pendingCatalog;

    /** Queues opening after the current chat/command or key screen transition finishes. */
    public static void requestOpen(VehicleCatalog catalog) {
        if (catalog != null) {
            pendingCatalog = catalog;
            openRequested = true;
        }
    }

    /** Client-tick hook that opens a queued menu once no other screen is active. */
    public static void tickPendingOpen(net.minecraft.client.MinecraftClient client) {
        if (!openRequested || client.player == null || client.currentScreen != null) return;
        VehicleCatalog catalog = pendingCatalog;
        if (catalog == null) {
            openRequested = false;
            return;
        }
        openRequested = false;
        pendingCatalog = null;
        client.setScreen(new TawamiMenuScreen(catalog));
        me.mzy.tawami.minecraft.Tawami.LOGGER.info("Opened Tawami menu screen");
    }

    private enum Page {
        SPAWN("Spawn", "生成"),
        VEHICLE("Vehicle", "车辆"),
        LIGHTS("Lights", "灯光"),
        DEBUG("Debug", "调试"),
        SETTINGS("Settings", "设置");

        final String en;
        final String zh;

        Page(String en, String zh) {
            this.en = en;
            this.zh = zh;
        }
    }

    private static final int ROW_HEIGHT = 20;
    private static final int ROW_STEP = 24;
    private static final int TEXT = 0xFFFFFF;
    private static final int MUTED = 0xA0A0A0;
    private static final int OK = 0x66FF88;
    private static final int ERROR = 0xFF6666;

    // Thumbnail grid palette / layout
    private static final int CELL_W = 112;
    private static final int CELL_H = 84;
    private static final int CELL_GAP = 8;
    private static final int ICON_W = 104;
    private static final int ICON_H = 58;
    private static final int PANEL = 0x90000000;
    private static final int PANEL_BORDER = 0xFF5B9BD5;
    private static final int ACCENT = 0xFFFFD479;
    private static final int SELECTED = 0xFF3B6EA5;
    private static final int BUTTON = 0xFF35587E;
    private static final int BUTTON_HOVER = 0xFF4672A3;
    private static final int BUTTON_DISABLED = 0xFF30343A;

    private final VehicleCatalog catalog;
    private final VehicleIconCache icons;
    private final List<String> colorNames = VehiclePaintColor.colorNames();
    private Page page = Page.SPAWN;
    private int vehicleIndex;
    private int pcIndex;
    private int colorIndex;
    private int latchIndex;
    private String hexInput = "";
    private String status = "";
    private boolean statusError;
    private boolean detailedTimings;
    private boolean chinese;
    private TextFieldWidget hexField;
    private int left;
    private int top;
    private int contentWidth;
    private int contentTop;
    private int statusY;

    // Spawn page grid state
    private String query = "";
    private boolean searchFocused;
    private boolean hexFocused;
    private int scrollOffset;
    private String selectedVehicle;
    private String selectedPc;
    private double mouseXCache = -1;
    private double mouseYCache = -1;

    public TawamiMenuScreen(VehicleCatalog catalog) {
        super(Text.empty());
        this.catalog = catalog;
        this.icons = new VehicleIconCache(catalog);
        this.detailedTimings = TawamiConfigManager.get().diagnostics.physicsDetailedTimings;
        List<String> vehicles = catalog.vehicleNames();
        if (!vehicles.isEmpty()) {
            selectedVehicle = vehicles.get(0);
            selectFirstPc();
        }
    }

    @Override
    protected void init() {
        chinese = isChineseLanguage();
        int panelHeight = page == Page.SPAWN ? Math.min(440, this.height - 30) : 248;
        contentWidth = page == Page.SPAWN
                ? Math.min(780, this.width - 30)
                : Math.min(420, Math.max(220, this.width - 12));
        left = (this.width - contentWidth) / 2;
        top = Math.max(4, (this.height - panelHeight) / 2);
        contentTop = top + 44;
        statusY = Math.min(this.height - 10, top + panelHeight - 16);
        clearChildren();
        hexField = null;
        buildTabs();
        switch (page) {
            case SPAWN -> buildSpawnPage();
            case VEHICLE -> buildVehiclePage();
            case LIGHTS -> buildLightsPage();
            case DEBUG -> buildDebugPage();
            case SETTINGS -> buildSettingsPage();
        }
    }

    private boolean isChineseLanguage() {
        if (client == null || client.options == null || client.options.language == null) return false;
        return client.options.language.toLowerCase(Locale.ROOT).startsWith("zh");
    }

    private String t(String en, String zh) {
        return chinese ? zh : en;
    }

    @Override
    public boolean shouldPause() {
        return false;
    }

    @Override
    public void removed() {
        super.removed();
        TawamiConfigManager.save();
        icons.close();
    }

    private void rebuild() {
        init();
    }

    private void buildTabs() {
        Page[] pages = Page.values();
        int tabWidth = contentWidth / pages.length;
        int x = left;
        for (Page tab : pages) {
            int width = tab == pages[pages.length - 1] ? left + contentWidth - x : tabWidth;
            String label = t(tab.en, tab.zh);
            ButtonWidget button = ButtonWidget.builder(Text.literal(tab == page ? "[" + label + "]" : label),
                    ignored -> {
                        page = tab;
                        searchFocused = false;
                        hexFocused = false;
                        rebuild();
                    }).dimensions(x, top + 15, width - 1, ROW_HEIGHT).build();
            button.active = tab != page;
            addDrawableChild(button);
            x += tabWidth;
        }
    }

    /**
     * Spawn page is drawn entirely by hand (grid + detail panel) so the paint
     * order is fully controlled; input is handled in mouseClicked/charTyped.
     */
    private void buildSpawnPage() {
        clampScroll();
    }

    private void buildVehiclePage() {
        SoftBodyVehicle vehicle = targetVehicle();
        boolean hasVehicle = vehicle != null;
        int y = contentTop;
        int half = contentWidth / 2 - 2;
        boolean sport = hasVehicle && isSportMode(vehicle);
        addButton((sport ? "• " : "") + t("Sport", "运动"), left, y, half, ROW_HEIGHT, hasVehicle, () -> {
            SoftBodyVehicle target = targetVehicle();
            if (target != null) {
                VehicleInputHandler.setShiftPreference(target.electrics, ElectricSignals.SHIFT_MODE, true);
                setStatus(t("Transmission: Sport mode", "变速箱：运动模式"), false);
            }
            rebuild();
        });
        addButton((!sport ? "• " : "") + t("Manual", "手动"), left + half + 4, y, half, ROW_HEIGHT, hasVehicle, () -> {
            SoftBodyVehicle target = targetVehicle();
            if (target != null) {
                VehicleInputHandler.setShiftPreference(target.electrics, ElectricSignals.SHIFT_MODE, false);
                setStatus(t("Transmission: Manual mode", "变速箱：手动模式"), false);
            }
            rebuild();
        });
        y += ROW_STEP;

        int third = (contentWidth - 8) / 3;
        String clutch = t("Clutch", "自动离合");
        String revMatch = t("RevMatch", "补油匹配");
        String upshiftLift = t("UpshiftLift", "升挡收油");
        addButton(assistLabel(vehicle, ElectricSignals.AUTO_CLUTCH, clutch), left, y, third,
                ROW_HEIGHT, hasVehicle, () -> toggleAssist(ElectricSignals.AUTO_CLUTCH, t("Auto clutch", "自动离合")));
        addButton(assistLabel(vehicle, ElectricSignals.AUTO_REV_MATCH, revMatch), left + third + 4, y,
                third, ROW_HEIGHT, hasVehicle, () -> toggleAssist(ElectricSignals.AUTO_REV_MATCH, t("Rev match", "补油匹配")));
        addButton(assistLabel(vehicle, ElectricSignals.AUTO_UPSHIFT_LIFT, upshiftLift),
                left + (third + 4) * 2, y, contentWidth - (third + 4) * 2, ROW_HEIGHT, hasVehicle,
                () -> toggleAssist(ElectricSignals.AUTO_UPSHIFT_LIFT, t("Upshift lift", "升挡收油")));
        y += ROW_STEP;

        float softness = hasVehicle
                ? vehicle.collisionSoftness()
                : (float) TawamiConfigManager.get().collision.softness;
        softness = Math.max(SoftBodyVehicle.COLLISION_SOFTNESS_MIN,
                Math.min(SoftBodyVehicle.COLLISION_SOFTNESS_MAX, softness));
        addDrawableChild(new ValueSlider(left, y, contentWidth, ROW_HEIGHT,
                SoftBodyVehicle.COLLISION_SOFTNESS_MIN, SoftBodyVehicle.COLLISION_SOFTNESS_MAX,
                softness, t("Collision Softness", "碰撞软硬"), "%.2fx", value -> {
            TawamiConfigManager.get().collision.softness = value;
            SoftBodyVehicle target = targetVehicle();
            if (target != null) target.setCollisionSoftness(value);
        }));
        y += ROW_STEP;

        addButton(t("Hard 0.75x", "更硬 0.75x"), left, y, third, ROW_HEIGHT, true,
                () -> applyTuningPreset(0.75f));
        addButton("BeamNG 1.0x", left + third + 4, y, third, ROW_HEIGHT, true,
                () -> applyTuningPreset(1.0f));
        addButton(t("Soft 1.5x", "更软 1.5x"), left + (third + 4) * 2, y, contentWidth - (third + 4) * 2,
                ROW_HEIGHT, true, () -> applyTuningPreset(1.5f));
        y += ROW_STEP;

        List<SoftBodyVehicle.LatchHandle> latches = hasVehicle ? vehicle.latchHandles() : List.of();
        if (!latches.isEmpty()) {
            int index = Math.floorMod(latchIndex, latches.size());
            SoftBodyVehicle.LatchHandle handle = latches.get(index);
            String group = handle.latchGroup() == null || handle.latchGroup().isBlank()
                    ? t("Latch ", "锁扣 ") + (index + 1) : handle.latchGroup();
            int toggleWidth = latches.size() > 1 ? contentWidth - 66 : contentWidth;
            addButton(t("Toggle ", "切换 ") + group, left, y, toggleWidth, ROW_HEIGHT, true, () -> {
                SoftBodyVehicle target = targetVehicle();
                if (target != null && !target.latchHandles().isEmpty()) {
                    int current = Math.floorMod(latchIndex, target.latchHandles().size());
                    target.queueLatchToggle(target.latchHandles().get(current));
                    setStatus(t("Latch toggled: ", "已切换锁扣：") + group, false);
                }
                rebuild();
            });
            if (latches.size() > 1) {
                addButton(t("Next", "下一个"), left + toggleWidth + 4, y, 62, ROW_HEIGHT, true, () -> {
                    latchIndex = Math.floorMod(latchIndex + 1, latches.size());
                    rebuild();
                });
            }
            y += ROW_STEP;
        }

        addButton(t("Reset Vehicle", "重置车辆"), left, y, contentWidth, ROW_HEIGHT,
                hasVehicle && client != null && client.player != null, () -> {
            SoftBodyVehicle target = targetVehicle();
            if (target != null) {
                VehicleInputHandler.resetControlledVehicleAtPlayer(client, target);
                setStatus(t("Vehicle reset at player", "车辆已重置到玩家位置"), false);
            }
            rebuild();
        });
    }

    private void buildLightsPage() {
        SoftBodyVehicle vehicle = targetVehicle();
        boolean hasVehicle = vehicle != null;
        VehicleLighting lighting = hasVehicle ? vehicle.lighting : null;
        int y = contentTop;
        addButton(t("Headlights: ", "大灯：") + headlightLabel(lighting), left, y, contentWidth, ROW_HEIGHT,
                hasVehicle, () -> {
            SoftBodyVehicle target = targetVehicle();
            if (target != null) target.lighting.toggleHeadlights();
            rebuild();
        });
        y += ROW_STEP;

        int half = contentWidth / 2 - 2;
        boolean leftOn = lighting != null && lighting.indicator() == VehicleLighting.INDICATOR_LEFT;
        boolean rightOn = lighting != null && lighting.indicator() == VehicleLighting.INDICATOR_RIGHT;
        addButton(t("Left Indicator: ", "左转向灯：") + onOff(leftOn), left, y, half, ROW_HEIGHT,
                hasVehicle, () -> {
            SoftBodyVehicle target = targetVehicle();
            if (target != null) target.lighting.toggleLeftIndicator();
            rebuild();
        });
        addButton(t("Right Indicator: ", "右转向灯：") + onOff(rightOn), left + half + 4, y, half,
                ROW_HEIGHT, hasVehicle, () -> {
            SoftBodyVehicle target = targetVehicle();
            if (target != null) target.lighting.toggleRightIndicator();
            rebuild();
        });
        y += ROW_STEP;

        boolean hazardOn = lighting != null && lighting.indicator() == VehicleLighting.INDICATOR_HAZARD;
        boolean fogOn = lighting != null && lighting.isFogOn();
        addButton(t("Hazard: ", "双闪：") + onOff(hazardOn), left, y, half, ROW_HEIGHT,
                hasVehicle, () -> {
            SoftBodyVehicle target = targetVehicle();
            if (target != null) target.lighting.toggleHazard();
            rebuild();
        });
        addButton(t("Fog: ", "雾灯：") + onOff(fogOn), left + half + 4, y, half, ROW_HEIGHT,
                hasVehicle, () -> {
            SoftBodyVehicle target = targetVehicle();
            if (target != null) target.lighting.toggleFog();
            rebuild();
        });
    }

    private void buildDebugPage() {
        int y = contentTop;
        addButton(t("Beam Wireframes: ", "梁线框：") + onOff(BeamDebugRenderer.isEnabled()), left, y, contentWidth,
                ROW_HEIGHT, true, () -> {
            BeamDebugRenderer.setEnabled(!BeamDebugRenderer.isEnabled());
            rebuild();
        });
        y += ROW_STEP;
        addButton(t("Latch Hitboxes: ", "锁扣碰撞箱：") + onOff(LatchDebugRenderer.isEnabled()), left, y, contentWidth,
                ROW_HEIGHT, true, () -> {
            LatchDebugRenderer.setEnabled(!LatchDebugRenderer.isEnabled());
            rebuild();
        });
        y += ROW_STEP;
        String trace = TawamiClient.PHYSICS_WORLD.eventTraceRecording() ? t("RECORDING", "记录中")
                : TawamiClient.PHYSICS_WORLD.eventTraceWriting() ? t("SAVING...", "保存中...") : t("OFF", "关");
        addButton(t("Physics Trace: ", "物理追踪：") + trace, left, y, contentWidth, ROW_HEIGHT, true, () -> {
            boolean recording = TawamiClient.PHYSICS_WORLD.eventTraceRecording();
            boolean writing = TawamiClient.PHYSICS_WORLD.eventTraceWriting();
            boolean started = TawamiClient.PHYSICS_WORLD.toggleEventTrace();
            setStatus(started ? t("Physics trace started", "物理追踪已开始")
                    : recording ? t("Physics trace stopped; saving...", "物理追踪已停止，正在保存...")
                    : writing ? t("Physics trace is still saving", "物理追踪仍在保存")
                    : t("Physics trace unavailable", "物理追踪不可用"), false);
            rebuild();
        });
        y += ROW_STEP;
        addButton(t("Detailed Timings: ", "详细计时：") + onOff(detailedTimings), left, y, contentWidth,
                ROW_HEIGHT, true, () -> {
            detailedTimings = !detailedTimings;
            TawamiConfigManager.get().diagnostics.physicsDetailedTimings = detailedTimings;
            TawamiClient.PHYSICS_WORLD.setDetailedTimingsEnabled(detailedTimings);
            TawamiConfigManager.save();
            rebuild();
        });
        y += ROW_STEP;

        float contactRelaxation = (float) TawamiConfigManager.get().collision.relaxation;
        addDrawableChild(new ValueSlider(left, y, contentWidth, ROW_HEIGHT, 0.05f, 1.0f,
                contactRelaxation, t("Contact Relaxation", "接触松弛"), "%.2f", value -> {
            TawamiConfigManager.get().collision.relaxation = value;
            TawamiClient.PHYSICS_WORLD.setContactRelaxation(value);
        }));
        y += ROW_STEP;

        float plasticRelaxation = (float) TawamiConfigManager.get().collision.plasticRelaxation;
        addDrawableChild(new ValueSlider(left, y, contentWidth, ROW_HEIGHT, 0.05f, 1.0f,
                plasticRelaxation, t("Plastic Relaxation", "塑性松弛"), "%.2f", value -> {
            TawamiConfigManager.get().collision.plasticRelaxation = value;
            TawamiClient.PHYSICS_WORLD.setPlasticRelaxation(value);
        }));
    }

    private void buildSettingsPage() {
        TawamiConfig config = TawamiConfigManager.get();
        TawamiConfig.Gamepad gamepad = config.gamepad;
        int y = contentTop;
        boolean enabled = !Boolean.FALSE.equals(gamepad.enabled);
        addButton(t("Gamepad: ", "手柄：") + onOff(enabled), left, y, contentWidth, ROW_HEIGHT, true, () -> {
            TawamiConfig.Gamepad current = TawamiConfigManager.get().gamepad;
            current.enabled = Boolean.FALSE.equals(current.enabled);
            TawamiConfigManager.save();
            rebuild();
        });
        y += ROW_STEP;

        float steerDeadzone = (float) (gamepad.steeringDeadzone == null ? 0.15 : gamepad.steeringDeadzone);
        addDrawableChild(new ValueSlider(left, y, contentWidth, ROW_HEIGHT, 0.0f, 0.5f,
                Math.max(0.0f, Math.min(0.5f, steerDeadzone)), t("Steering Deadzone", "转向死区"), "%.2f", value -> {
            TawamiConfigManager.get().gamepad.steeringDeadzone = (double) value;
        }));
        y += ROW_STEP;

        float triggerDeadzone = (float) (gamepad.triggerDeadzone == null ? 0.05 : gamepad.triggerDeadzone);
        addDrawableChild(new ValueSlider(left, y, contentWidth, ROW_HEIGHT, 0.0f, 0.5f,
                Math.max(0.0f, Math.min(0.5f, triggerDeadzone)), t("Trigger Deadzone", "扳机死区"), "%.2f", value -> {
            TawamiConfigManager.get().gamepad.triggerDeadzone = (double) value;
        }));
        y += ROW_STEP;

        addButton(t("Reset Deadzones", "重置死区"), left, y, contentWidth, ROW_HEIGHT, true, () -> {
            TawamiConfigManager.get().gamepad.steeringDeadzone = 0.15;
            TawamiConfigManager.get().gamepad.triggerDeadzone = 0.05;
            setStatus(t("Gamepad deadzones reset", "手柄死区已重置"), false);
            rebuild();
        });
    }

    @Override
    public void render(DrawContext context, int mouseX, int mouseY, float delta) {
        mouseXCache = mouseX;
        mouseYCache = mouseY;
        super.render(context, mouseX, mouseY, delta);
        context.drawCenteredTextWithShadow(textRenderer, Text.literal(t("Tawami Menu", "Tawami 菜单")),
                this.width / 2, top, TEXT);

        if (page == Page.SPAWN) {
            renderSpawnGrid(context, mouseX, mouseY);
        }

        if (page == Page.VEHICLE || page == Page.LIGHTS) {
            SoftBodyVehicle vehicle = targetVehicle();
            String label;
            if (vehicle == null) {
                label = t("No vehicle nearby - enter a vehicle or stand within 16 blocks",
                        "附近没有车辆——请上车或靠近到 16 格内");
            } else {
                boolean controlled = client != null
                        && VehicleInputHandler.findControlledVehicle(client) == vehicle;
                label = t("Target: Vehicle #", "目标：车辆 #") + vehicle.vehicleId
                        + (controlled ? t(" (driving)", "（驾驶中）") : t(" (nearby)", "（附近）"));
            }
            context.drawCenteredTextWithShadow(textRenderer, Text.literal(label),
                    this.width / 2, top + 32, MUTED);
        }

        if (page == Page.VEHICLE) {
            context.drawCenteredTextWithShadow(textRenderer,
                    Text.literal(t("Collision softness: crash crumple only, suspension springs unchanged, higher = softer",
                            "碰撞软硬：仅影响碰撞溃缩，不改变悬挂弹簧，越高越易变形")),
                    this.width / 2, statusY - 12, MUTED);
        } else if (page == Page.SETTINGS) {
            context.drawCenteredTextWithShadow(textRenderer,
                    Text.literal(t("Settings save to config/tawami.json when this screen closes",
                            "关闭本界面时自动保存到 config/tawami.json")),
                    this.width / 2, statusY - 12, MUTED);
        } else if (page == Page.DEBUG) {
            context.drawCenteredTextWithShadow(textRenderer,
                    Text.literal(t("Debug commands /tawami debug ... are also still available",
                            "调试命令 /tawami debug ... 仍可使用")),
                    this.width / 2, statusY - 12, MUTED);
        }

        if (!status.isEmpty()) {
            context.drawCenteredTextWithShadow(textRenderer, Text.literal(status),
                    this.width / 2, statusY, statusError ? ERROR : OK);
        }
    }

    // ---- Spawn grid rendering / layout ---------------------------------

    private int spawnGridWidth() {
        return (int) (contentWidth * 0.58);
    }

    private int spawnColumns() {
        return Math.max(1, (spawnGridWidth() - 8) / (CELL_W + CELL_GAP));
    }

    private int spawnVisibleRows() {
        return Math.max(1, (statusY - contentTop - 34) / (CELL_H + CELL_GAP));
    }

    private int detailX() {
        return left + spawnGridWidth() + 10;
    }

    private int detailWidth() {
        return contentWidth - spawnGridWidth() - 10;
    }

    private List<String> filteredVehicles() {
        List<String> all = catalog.vehicleNames();
        if (query.isEmpty()) return all;
        String q = query.toLowerCase(Locale.ROOT);
        List<String> out = new ArrayList<>();
        for (String v : all) {
            if (v.toLowerCase(Locale.ROOT).contains(q)) out.add(v);
        }
        return out;
    }

    private void clampScroll() {
        int cols = spawnColumns();
        int rows = spawnVisibleRows();
        int totalRows = (filteredVehicles().size() + cols - 1) / cols;
        scrollOffset = Math.max(0, Math.min(scrollOffset, Math.max(0, totalRows - rows)));
    }

    private void ensureSelectedVisible() {
        List<String> v = filteredVehicles();
        int idx = v.indexOf(selectedVehicle);
        if (idx < 0) return;
        int cols = spawnColumns();
        int row = idx / cols;
        int rows = spawnVisibleRows();
        if (row < scrollOffset) scrollOffset = row;
        else if (row >= scrollOffset + rows) scrollOffset = row - rows + 1;
        clampScroll();
    }

    private void selectFirstPc() {
        List<String> pcs = catalog.pcFiles(selectedVehicle);
        selectedPc = pcs.isEmpty() ? "" : pcs.get(0);
    }

    private void renderSpawnGrid(DrawContext context, int mouseX, int mouseY) {
        int gridW = spawnGridWidth();

        // Search bar
        int searchX = left + 4;
        int searchY = contentTop;
        int searchW = gridW - 8;
        int searchH = 20;
        context.fill(searchX - 1, searchY - 1, searchX + searchW + 1, searchY + searchH + 1,
                searchFocused ? ACCENT : PANEL_BORDER);
        context.fill(searchX, searchY, searchX + searchW, searchY + searchH, 0xFF181C22);
        String shown = query.isEmpty() ? t("Search vehicles...", "搜索车辆...") : query;
        context.drawTextWithShadow(textRenderer, Text.literal(shown), searchX + 4, searchY + 6,
                query.isEmpty() ? 0x808080 : TEXT);

        List<String> visible = filteredVehicles();
        int gridY = contentTop + 26;
        int cols = spawnColumns();
        int rows = spawnVisibleRows();
        int start = scrollOffset;

        for (int slot = 0; slot < cols * rows; slot++) {
            int row = slot / cols;
            int col = slot % cols;
            int index = (start + row) * cols + col;
            if (index >= visible.size()) break;
            String name = visible.get(index);
            int cx = left + 4 + col * (CELL_W + CELL_GAP);
            int cy = gridY + row * (CELL_H + CELL_GAP);

            boolean selected = name.equals(selectedVehicle);
            context.fill(cx - 2, cy - 2, cx + CELL_W + 2, cy + CELL_H + 2, selected ? ACCENT : PANEL_BORDER);
            context.fill(cx, cy, cx + CELL_W, cy + CELL_H, 0xFF181C22);

            Identifier icon = icons.get(name);
            context.drawTexture(icon, cx + (CELL_W - ICON_W) / 2, cy + 3, 0, 0, ICON_W, ICON_H, ICON_W, ICON_H);

            String label = name.length() > 16 ? name.substring(0, 15) + "\u2026" : name;
            int labelW = textRenderer.getWidth(label);
            context.drawTextWithShadow(textRenderer, Text.literal(label),
                    cx + (CELL_W - labelW) / 2, cy + ICON_H + 8, selected ? ACCENT : TEXT);
        }

        int totalRows = (visible.size() + cols - 1) / cols;
        int pageNo = totalRows == 0 ? 0 : Math.min(totalRows, start + 1);
        int totalPages = Math.max(1, totalRows - rows + 1);
        String hint = t("Vehicles: ", "车辆：") + visible.size() + "   " + t("Page", "页") + " " + pageNo + "/" + totalPages;
        context.drawTextWithShadow(textRenderer, Text.literal(hint), left + 4, statusY + 2, 0x9FB0C0);

        // Detail panel
        int dx = detailX();
        int dw = detailWidth();
        context.fill(dx - 4, contentTop - 12, dx + dw, statusY + 8, PANEL);
        context.fill(dx - 4, contentTop - 12, dx + dw, contentTop - 11, PANEL_BORDER);
        context.fill(dx - 4, statusY + 7, dx + dw, statusY + 8, PANEL_BORDER);
        context.fill(dx - 4, contentTop - 12, dx - 3, statusY + 8, PANEL_BORDER);
        context.fill(dx + dw - 1, contentTop - 12, dx + dw, statusY + 8, PANEL_BORDER);

        if (selectedVehicle != null) {
            context.drawTextWithShadow(textRenderer, Text.literal(selectedVehicle), dx + 4, contentTop, ACCENT);
            context.drawTextWithShadow(textRenderer, Text.literal(t("Config", "配置")), dx + 4, contentTop + 16, TEXT);
            List<String> pcs = catalog.pcFiles(selectedVehicle);
            int pcY = contentTop + 30;
            int maxRows = 4;
            for (int i = 0; i < Math.min(pcs.size(), maxRows); i++) {
                String pc = pcs.get(i);
                boolean sel = pc.equals(selectedPc);
                int y = pcY + i * 14;
                if (sel) context.fill(dx + 2, y - 2, dx + dw - 6, y + 12, SELECTED);
                String pcLabel = pc.length() > 26 ? pc.substring(0, 25) + "\u2026" : pc;
                context.drawTextWithShadow(textRenderer, Text.literal(pcLabel), dx + 6, y, sel ? ACCENT : 0xC8D4E0);
            }

            // Paint choice row
            int paintY = contentTop + 84;
            int arrow = 22;
            drawButton(context, dx + 2, paintY, arrow, 20, "<", mouseX, mouseY, colorNames.size() > 1);
            String colorName = selectedColorName();
            drawButton(context, dx + 2 + arrow + 2, paintY, dw - (arrow + 2) * 2 - 8, 20,
                    t("Paint: ", "车漆：") + colorName, mouseX, mouseY, true);
            drawButton(context, dx + dw - arrow - 6, paintY, arrow, 20, ">", mouseX, mouseY, colorNames.size() > 1);

            // Hex color row
            int hexY = contentTop + 112;
            int hexFieldW = dw - 8 - 50;
            context.fill(dx + 2, hexY, dx + 2 + hexFieldW, hexY + 20, 0xFF000000);
            context.fill(dx + 2, hexY, dx + 2 + hexFieldW, hexY + 1, hexFocused ? ACCENT : PANEL_BORDER);
            String hexShown = hexInput.isEmpty() ? t("#RRGGBB (optional)", "#RRGGBB（可选）") : hexInput;
            context.drawTextWithShadow(textRenderer, Text.literal(hexShown), dx + 6, hexY + 6,
                    hexInput.isEmpty() ? 0x808080 : TEXT);
            drawButton(context, dx + dw - 52, hexY, 46, 20, t("Clear", "清除"), mouseX, mouseY, !hexInput.isEmpty());

            // Spawn button
            boolean canSpawn = ClientPlayNetworking.canSend(VehicleSpawnPayload.ID);
            drawButton(context, dx + 2, contentTop + 142, dw - 8, 28,
                    t("Spawn Vehicle", "生成车辆"), mouseX, mouseY, canSpawn);
        } else {
            context.drawTextWithShadow(textRenderer,
                    Text.literal(t("No vehicles found", "未找到车辆")), dx + 4, contentTop + 4, ERROR);
        }
    }

    private void drawButton(DrawContext context, int x, int y, int w, int h,
                            String label, double mouseX, double mouseY, boolean enabled) {
        boolean hover = enabled && mouseX >= x && mouseX <= x + w && mouseY >= y && mouseY <= y + h;
        int bg = !enabled ? BUTTON_DISABLED : (hover ? BUTTON_HOVER : BUTTON);
        context.fill(x, y, x + w, y + h, bg);
        context.fill(x, y, x + w, y + 1, PANEL_BORDER);
        context.fill(x, y + h - 1, x + w, y + h, PANEL_BORDER);
        context.fill(x, y, x + 1, y + h, PANEL_BORDER);
        context.fill(x + w - 1, y, x + w, y + h, PANEL_BORDER);
        int tw = textRenderer.getWidth(label);
        context.drawTextWithShadow(textRenderer, Text.literal(label),
                x + (w - tw) / 2, y + (h - 8) / 2, enabled ? TEXT : 0x808890);
    }

    private boolean hitButton(double mouseX, double mouseY, int x, int y, int w, int h) {
        return mouseX >= x && mouseX <= x + w && mouseY >= y && mouseY <= y + h;
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (page != Page.SPAWN) {
            return super.mouseClicked(mouseX, mouseY, button);
        }
        if (button != 0) {
            return super.mouseClicked(mouseX, mouseY, button);
        }
        // Tab bar (drawn by super, but our hand-drawn page must forward clicks)
        if (mouseY >= top + 15 && mouseY <= top + 15 + ROW_HEIGHT) {
            Page[] pages = Page.values();
            int tw = contentWidth / pages.length;
            for (int i = 0; i < pages.length; i++) {
                int x = left + i * tw;
                int w = (i == pages.length - 1) ? left + contentWidth - x : tw;
                if (mouseX >= x && mouseX <= x + w) {
                    page = pages[i];
                    searchFocused = false;
                    hexFocused = false;
                    rebuild();
                    return true;
                }
            }
        }

        // Search / hex focus
        int gridW = spawnGridWidth();
        int searchX = left + 4;
        int searchW = gridW - 8;
        searchFocused = mouseX >= searchX && mouseX <= searchX + searchW
                && mouseY >= contentTop && mouseY <= contentTop + 20;
        if (searchFocused) {
            hexFocused = false;
            return true;
        }

        int dx = detailX();
        int dw = detailWidth();
        int hexFieldW = dw - 8 - 50;
        hexFocused = mouseX >= dx + 2 && mouseX <= dx + 2 + hexFieldW
                && mouseY >= contentTop + 112 && mouseY <= contentTop + 132;
        if (hexFocused) {
            searchFocused = false;
            return true;
        }

        // PC selection
        if (mouseX >= dx && mouseX <= dx + dw - 4 && selectedVehicle != null) {
            List<String> pcs = catalog.pcFiles(selectedVehicle);
            int pcY = contentTop + 30;
            int idx = (int) ((mouseY - pcY) / 14);
            if (idx >= 0 && idx < Math.min(pcs.size(), 4)) {
                selectedPc = pcs.get(idx);
                return true;
            }
        }

        // Paint arrows / label
        int paintY = contentTop + 84;
        int arrow = 22;
        if (hitButton(mouseX, mouseY, dx + 2, paintY, arrow, 20)) {
            cycleColor(-1);
            return true;
        }
        if (hitButton(mouseX, mouseY, dx + dw - arrow - 6, paintY, arrow, 20)) {
            cycleColor(1);
            return true;
        }
        if (hitButton(mouseX, mouseY, dx + 2 + arrow + 2, paintY, dw - (arrow + 2) * 2 - 8, 20)) {
            cycleColor(1);
            return true;
        }

        // Clear hex
        if (hitButton(mouseX, mouseY, dx + dw - 52, contentTop + 112, 46, 20)) {
            hexInput = "";
            return true;
        }

        // Spawn
        if (hitButton(mouseX, mouseY, dx + 2, contentTop + 142, dw - 8, 28)) {
            if (selectedVehicle != null && ClientPlayNetworking.canSend(VehicleSpawnPayload.ID)) {
                spawnVehicle(selectedVehicle, selectedPc);
            }
            return true;
        }

        // Grid cell selection
        int gridY = contentTop + 26;
        int cols = spawnColumns();
        int col = (int) ((mouseX - left - 4) / (CELL_W + CELL_GAP));
        int rowInView = (int) ((mouseY - gridY) / (CELL_H + CELL_GAP));
        if (col >= 0 && col < cols && rowInView >= 0) {
            List<String> visible = filteredVehicles();
            int index = (scrollOffset + rowInView) * cols + col;
            if (index >= 0 && index < visible.size()) {
                selectedVehicle = visible.get(index);
                selectFirstPc();
                return true;
            }
        }

        searchFocused = false;
        hexFocused = false;
        return false;
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double horizontal, double vertical) {
        if (page == Page.SPAWN) {
            int before = scrollOffset;
            clampScroll();
            scrollOffset -= vertical > 0 ? 1 : -1;
            clampScroll();
            return scrollOffset != before;
        }
        return false;
    }

    @Override
    public boolean charTyped(char chr, int modifiers) {
        if (page == Page.SPAWN) {
            if (searchFocused && (chr == ' ' || !Character.isISOControl(chr))) {
                query += chr;
                scrollOffset = 0;
                return true;
            }
            if (hexFocused && !Character.isISOControl(chr)) {
                hexInput += chr;
                return true;
            }
        }
        return super.charTyped(chr, modifiers);
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (page == Page.SPAWN) {
            if (searchFocused && keyCode == 259 /* backspace */ && !query.isEmpty()) {
                query = query.substring(0, query.length() - 1);
                scrollOffset = 0;
                return true;
            }
            if (hexFocused && keyCode == 259 && !hexInput.isEmpty()) {
                hexInput = hexInput.substring(0, hexInput.length() - 1);
                return true;
            }
            if ((searchFocused || hexFocused)
                    && (keyCode == 256 /* escape */ || keyCode == 257 /* enter */)) {
                searchFocused = false;
                hexFocused = false;
                return true;
            }
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    private ButtonWidget addButton(String label, int x, int y, int width, int height,
                                   boolean enabled, Runnable action) {
        ButtonWidget button = ButtonWidget.builder(Text.literal(label), ignored -> action.run())
                .dimensions(x, y, width, height).build();
        button.active = enabled;
        addDrawableChild(button);
        return button;
    }

    private SoftBodyVehicle targetVehicle() {
        if (client == null) return null;
        SoftBodyVehicle controlled = VehicleInputHandler.findControlledVehicle(client);
        if (controlled != null) return controlled;
        return client.player == null ? null : ClientVehicleManager.nearestVehicle(client.player, 16.0);
    }

    private String selectedVehicleName() {
        List<String> vehicles = catalog.vehicleNames();
        if (vehicles.isEmpty()) return "";
        vehicleIndex = Math.floorMod(vehicleIndex, vehicles.size());
        return vehicles.get(vehicleIndex);
    }

    private String selectedPcFile(List<String> pcs) {
        if (pcs.isEmpty()) return "";
        pcIndex = Math.floorMod(pcIndex, pcs.size());
        return pcs.get(pcIndex);
    }

    private String selectedColorName() {
        if (colorNames.isEmpty()) return "white";
        colorIndex = Math.floorMod(colorIndex, colorNames.size());
        return colorNames.get(colorIndex);
    }

    private void cycleVehicle(int delta) {
        List<String> vehicles = catalog.vehicleNames();
        if (vehicles.isEmpty()) return;
        vehicleIndex = Math.floorMod(vehicleIndex + delta, vehicles.size());
        pcIndex = 0;
        status = "";
        rebuild();
    }

    private void cyclePc(List<String> pcs, int delta) {
        if (pcs.isEmpty()) return;
        pcIndex = Math.floorMod(pcIndex + delta, pcs.size());
        rebuild();
    }

    private void cycleColor(int delta) {
        if (colorNames.isEmpty()) return;
        colorIndex = Math.floorMod(colorIndex + delta, colorNames.size());
    }

    private void spawnVehicle(String vehicleName, String pcName) {
        if (!ClientPlayNetworking.canSend(VehicleSpawnPayload.ID)) {
            setStatus(t("The server does not support Tawami vehicle spawning",
                    "服务器不支持 Tawami 生成车辆"), true);
            return;
        }
        String rawColor = hexInput.trim().isEmpty() ? selectedColorName() : hexInput.trim();
        String canonicalColor = VehiclePaintColor.canonical(rawColor);
        if (canonicalColor == null) {
            setStatus(t("Invalid paint color '" + rawColor + "'. Use a color name or #RRGGBB.",
                    "无效车漆颜色 '" + rawColor + "'，请使用颜色名或 #RRGGBB。"), true);
            return;
        }
        ClientPlayNetworking.send(new VehicleSpawnPayload(vehicleName, pcName, canonicalColor));
        setStatus(t("Spawn requested: ", "已请求生成：") + vehicleName, false);
        close();
    }

    private boolean isSportMode(SoftBodyVehicle vehicle) {
        double value = vehicle.electrics.get(ElectricSignals.SHIFT_MODE);
        return value == 0 ? vehicle.powertrain.defaultSportMode() : value > 0;
    }

    private String assistLabel(SoftBodyVehicle vehicle, String signal, String name) {
        if (vehicle == null) return name + ": -";
        double value = vehicle.electrics.get(signal);
        String state = value > 0 ? t("ON", "开") : value < 0 ? t("OFF", "关") : t("AUTO", "自动");
        return name + ": " + state;
    }

    private void toggleAssist(String signal, String name) {
        SoftBodyVehicle target = targetVehicle();
        if (target == null) return;
        boolean enable = target.electrics.get(signal) < 0;
        VehicleInputHandler.setShiftPreference(target.electrics, signal, enable);
        setStatus(name + (enable ? t(" enabled", " 已开启") : t(" disabled", " 已关闭")), false);
        rebuild();
    }

    private void applyTuningPreset(float scale) {
        float clamped = Math.max(SoftBodyVehicle.COLLISION_SOFTNESS_MIN,
                Math.min(SoftBodyVehicle.COLLISION_SOFTNESS_MAX, scale));
        TawamiConfigManager.get().collision.softness = clamped;
        SoftBodyVehicle target = targetVehicle();
        if (target != null) target.setCollisionSoftness(clamped);
        setStatus(String.format(Locale.ROOT, t("Collision softness: %.2fx", "碰撞软硬：%.2fx"), clamped), false);
        rebuild();
    }

    private String headlightLabel(VehicleLighting lighting) {
        if (lighting == null) return t("OFF", "关");
        return switch (lighting.headlightMode()) {
            case VehicleLighting.HEADLIGHTS_LOW -> t("LOW", "近光");
            case VehicleLighting.HEADLIGHTS_HIGH -> t("HIGH", "远光");
            default -> t("OFF", "关");
        };
    }

    private String onOff(boolean value) {
        return value ? t("ON", "开") : t("OFF", "关");
    }

    private void setStatus(String message, boolean error) {
        status = message == null ? "" : message;
        statusError = error;
    }

    /** Slider mapped to a floating-point range with a formatted value label. */
    private static final class ValueSlider extends SliderWidget {
        private final float min;
        private final float max;
        private final String label;
        private final String format;
        private final Consumer<Float> applier;

        ValueSlider(int x, int y, int width, int height, float min, float max, float initial,
                    String label, String format, Consumer<Float> applier) {
            super(x, y, width, height, Text.empty(), normalized(initial, min, max));
            this.min = min;
            this.max = max;
            this.label = label;
            this.format = format;
            this.applier = applier;
            updateMessage();
        }

        private static double normalized(float value, float min, float max) {
            if (!(max > min)) return 0.0;
            return Math.max(0.0, Math.min(1.0, (value - min) / (max - min)));
        }

        private float currentValue() {
            return (float) (min + value * (max - min));
        }

        @Override
        protected void updateMessage() {
            String number = String.format(Locale.ROOT, format, currentValue());
            setMessage(Text.literal(label + ": " + number));
        }

        @Override
        protected void applyValue() {
            applier.accept(currentValue());
        }
    }
}
