> Note: ZP2 maintains its own independent version line starting at `0.3.0-zp2` (current `0.3.1-zp2`). See [ZP2-CHANGELOG.md](ZP2-CHANGELOG.md) for ZP2 releases; the notes below are the upstream `alpha v0.2.2` baseline.

# Tawami `alpha v0.2.2` 更新日志 / Release Notes

## 中文

### 🆕 v0.2.2 更新内容

- **Minecraft 原生图形界面**：按 `F7` 或输入 `/tawami menu` 打开 Tawami 菜单，使用 Minecraft 自带 UI API 实现。生成车辆、车漆颜色、变速箱/驾驶辅助、灯光、调试开关、手柄设置和碰撞软硬全部集成到界面中，界面文字跟随游戏语言自动切换中文/英文，原有命令全部保留。
- **碰撞软硬调节**：新增“碰撞软硬”滑块（0.5x–2.0x，默认 1.0x 为 BeamNG 原始梁参数），只调整车身梁的塑性屈服阈值，让碰撞更容易/更难产生永久变形（溃缩），不改变弹性弹簧和阻尼，因此不会影响正常悬挂软硬与操控；`config/tawami.json` 新增 `collision.softness`、`collision.relaxation`（接触松弛）和 `collision.plasticRelaxation`（塑性松弛），Debug 页也提供两个松弛滑块。
- **车轮高速旋转修复**：渲染插值改为绕车轴旋转插值，修复高转速下车轮不断胀缩/抽搐。
- **第一人称座椅镜头**：驾驶员眼点高度重新下调。
- **其他已包含的更新**：行驶镜头晃动与回正、第三人称追尾镜头抬高、`/spawnvehicle` 可选车漆颜色（颜色名或 `#RRGGBB`）、机盖/尾箱门锁扣撑开与拉紧力、互动按钮靠近时的柔和渐显微光（不再显示线框，调试线框仍可通过 `/tawami debug handles on` 开启）。

## English

### 🆕 New in v0.2.2

- **Minecraft-native GUI**: Press `F7` or run `/tawami menu` to open the Tawami menu built with Minecraft's UI API. Vehicle spawning, paint color, transmission/driving assists, lights, debug toggles, gamepad settings and collision softness are all integrated; UI text follows the game language (Chinese for zh_* languages, English otherwise), and all existing commands remain available.
- **Collision softness**: New "Collision Softness" slider (0.5x–2.0x, default 1.0x keeps the authored BeamNG beam response) scales only the plastic yield threshold of non-wheel body beams for easier/harder crash crumple; elastic spring/damping rates stay untouched so normal suspension ride is unaffected. `collision.softness`, `collision.relaxation` (contact relaxation) and `collision.plasticRelaxation` (plastic relaxation) are available in `config/tawami.json`, with the relaxation sliders also on the Debug page.
- **High-RPM wheel fix**: Render interpolation now rotates wheel nodes around the axle, stopping the high-speed wheel pulsing/twitching.
- **First-person seat camera**: Driver eye height lowered.
- **Other included updates**: driving camera shake and auto recenter, raised third-person chase camera, optional paint color for `/spawnvehicle` (color name or `#RRGGBB`), hood/trunk latch opening and closing forces, and smooth proximity glow for latch interaction buttons (no wireframe in normal mode; debug wireframes remain available via `/tawami debug handles on`).
