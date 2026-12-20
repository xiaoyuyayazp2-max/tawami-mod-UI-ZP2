package me.mzy.tawami.minecraft.client.gui;

import me.mzy.tawami.assets.config.TawamiConfig;
import me.mzy.tawami.minecraft.client.config.TawamiConfigManager;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Tiny self-contained localizer for the in-game menu. Keeps a zh_cn / en_us
 * string table in code so switching languages in the settings tab is instant
 * (no Minecraft language resource reload needed). Falls back to English for
 * any missing key, and defaults to Chinese.
 */
public final class TawamiLang {
    private static final Map<String, String> ZH = new HashMap<>();
    private static final Map<String, String> EN = new HashMap<>();

    private static final String CODE_ZH = "zh_cn";

    static {
        // Tab bar / titles
        put("tab.garage", "车辆车库", "Vehicle Garage");
        put("tab.keybinds", "按键设置", "Keybindings");
        put("tab.settings", "设置", "Settings");
        put("title.garage", "Tawami 车库", "Tawami Garage");
        put("title.keybinds", "按键设置", "Keybindings");
        put("title.settings", "设置", "Settings");

        // Garage
        put("garage.search", "搜索车辆...", "Search vehicles...");
        put("garage.configs", "配置：", "Configurations:");
        put("garage.spawn", "生成车辆", "Spawn vehicle");
        put("garage.prev", "◀ 上一个", "◀ Prev");
        put("garage.next", "下一个 ▶", "Next ▶");
        put("garage.spawn_msg", "正在生成 ", "Spawning ");
        put("garage.no_server", "服务器不支持 Tawami 车辆生成", "Server does not support Tawami vehicle spawning");
        put("garage.scroll_hint", "滚轮滚动 · 共 %d 辆 · 第 %d/%d 页", "Scroll to browse · %d vehicles · Page %d/%d");
        put("garage.empty", "未找到车辆", "No vehicles found");

        // Keybindings
        put("keybind.hint", "点击动作后按键 · Esc 取消", "Click an action, then press a key. Esc cancels.");
        put("keybind.waiting", "> 请按一个键 <", "> Press a key <");
        put("keybind.reset", "恢复默认", "Reset to defaults");
        put("keybind.open_menu", "打开菜单", "Open menu");
        put("keybind.exit_vehicle", "下车", "Exit vehicle");
        put("keybind.steer_left", "转向 · 左", "Steering - Left");
        put("keybind.steer_right", "转向 · 右", "Steering - Right");
        put("keybind.throttle", "油门", "Throttle");
        put("keybind.brake", "刹车", "Brake");
        put("keybind.clutch", "离合", "Clutch");
        put("keybind.start_engine", "启动引擎", "Start engine");
        put("keybind.shift_up", "升档", "Shift up");
        put("keybind.shift_down", "降档", "Shift down");
        put("keybind.shift_mode", "换挡模式", "Shift mode");
        put("keybind.auto_clutch", "自动离合", "Auto clutch");
        put("keybind.range_box", "分动箱", "Range box");
        put("keybind.reset_vehicle", "重置车辆", "Reset vehicle");

        // Settings
        put("setting.language", "语言 / Language", "Language / 语言");
        put("setting.language_hint", "选择界面显示语言", "Choose the interface language");
        put("setting.chinese", "中文", "Chinese");
        put("setting.english", "English", "English");
        put("setting.restart_hint", "更改立即生效", "Changes take effect immediately");
    }

    private static void put(String key, String zh, String en) {
        ZH.put(key, zh);
        EN.put(key, en);
    }

    /** Returns the translated string for the current configured language. */
    public static String tr(String key) {
        String code = currentCode();
        Map<String, String> table = code.equals(CODE_ZH) ? ZH : EN;
        String value = table.get(key);
        if (value == null) {
            value = EN.get(key);
        }
        return value == null ? key : value;
    }

    /** Formatted translation (simple %d / %s substitution via String.format). */
    public static String tr(String key, Object... args) {
        return String.format(Locale.ROOT, tr(key), args);
    }

    public static boolean isChinese() {
        return currentCode().equals(CODE_ZH);
    }

    private static String currentCode() {
        try {
            TawamiConfig config = TawamiConfigManager.get();
            String code = config.language;
            if (code != null && (code.equals("zh_cn") || code.equals("en_us"))) {
                return code;
            }
        } catch (RuntimeException ignored) {
            // Config not initialized yet; fall through to default.
        }
        return CODE_ZH;
    }

    private TawamiLang() {
    }
}
