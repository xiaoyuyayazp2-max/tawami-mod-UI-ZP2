package me.mzy.tawami.minecraft.client;

import me.mzy.tawami.minecraft.Tawami;
import me.mzy.tawami.assets.vehicle.AssetScanner;
import me.mzy.tawami.assets.vehicle.VehicleCatalog;
import me.mzy.tawami.minecraft.client.command.ClientVehicleCommands;
import me.mzy.tawami.minecraft.client.hud.ClientVehicleHudRenderer;
import me.mzy.tawami.assets.config.TawamiConfig;
import me.mzy.tawami.minecraft.client.config.TawamiConfigManager;
import me.mzy.tawami.minecraft.client.input.VehicleInputHandler;
import me.mzy.tawami.minecraft.client.debug.PhysicsTraceController;
import me.mzy.tawami.minecraft.client.physics.ClientPhysicsLoop;
import me.mzy.tawami.minecraft.client.network.RemotePhysicsClient;
import me.mzy.tawami.minecraft.client.render.BeamDebugRenderer;
import me.mzy.tawami.minecraft.client.render.LatchDebugRenderer;
import me.mzy.tawami.minecraft.client.render.RampDebugRenderer;
import me.mzy.tawami.minecraft.client.render.PhysicsVehicleRenderer;
import me.mzy.tawami.minecraft.client.render.VehicleTextureUploader;
import me.mzy.tawami.minecraft.client.ui.TawamiMenuScreen;
import me.mzy.tawami.simulation.physics.AsyncPhysicsScheduler;
import me.mzy.tawami.simulation.physics.PhysicsWorld;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.rendering.v1.EntityRendererRegistry;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import net.minecraft.text.Text;
import org.lwjgl.glfw.GLFW;

import java.io.File;

public class TawamiClient implements ClientModInitializer {
	public static final PhysicsWorld PHYSICS_WORLD = new PhysicsWorld(new me.mzy.tawami.minecraft.client.minecraft.MinecraftPhysicsHost());
	public static final AsyncPhysicsScheduler PHYSICS_SCHEDULER = new AsyncPhysicsScheduler(PHYSICS_WORLD);
	public static final File GAME_DIR = FabricLoader.getInstance().getGameDir().toFile();
	private static KeyBinding menuKey;
	private static boolean menuKeyWasDown;
	private static net.minecraft.client.network.ClientPlayerEntity lastHintPlayer;

	@Override
	public void onInitializeClient() {

		if (PHYSICS_WORLD.delayedContactsEnabled()) {
			Tawami.LOGGER.warn("Rejected delayed soft-contact stage enabled; both the original implementation and "
					+ "geometry repairs failed in-game acceptance. Optimization stopped; use only for reproduction.");
		}

		// 加载配置文件，确定资产根列表并确保目录存在
		TawamiConfig config = TawamiConfigManager.initialize(
				FabricLoader.getInstance().getConfigDir(), GAME_DIR);
		ClientVehicleManager.configureFailureCache(FabricLoader.getInstance().getConfigDir());
		PHYSICS_WORLD.setContactRelaxation((float) config.collision.relaxation);
		PHYSICS_WORLD.setPlasticRelaxation((float) config.collision.plasticRelaxation);
		Tawami.LOGGER.info("Tawami client build: coordinate-sync-v6 (protocol 2, 5Hz quantized node sync, Xbox + PS4 gamepad support)");
		PhysicsTraceController traceController = new PhysicsTraceController(
				PHYSICS_WORLD, config.diagnostics,
				FabricLoader.getInstance().getGameDir().resolve("tawami-traces"));
		VehicleInputHandler inputHandler = new VehicleInputHandler(config.input, config.gamepad);
		AssetScanner.INSTANCE.configure(config.policy());
        me.mzy.tawami.assets.vehicle.ConflictReporter.INSTANCE.setChatSink(message -> {
            MinecraftClient client = MinecraftClient.getInstance();
            client.execute(() -> {
                if (client.player != null) client.player.sendMessage(Text.literal(message), false);
            });
        });
		for (File root : TawamiConfigManager.assetRoots()) {
			if (!root.exists()) root.mkdirs();
		}
		VehicleCatalog vehicleCatalog = VehicleCatalog.scan(TawamiConfigManager.assetRoots());
		ClientVehicleCommands.register(vehicleCatalog);
		menuKey = KeyBindingHelper.registerKeyBinding(new KeyBinding("key.tawami.menu_open",
				InputUtil.Type.KEYSYM, GLFW.GLFW_KEY_F7, "key.categories.misc"));
		ClientTickEvents.END_CLIENT_TICK.register(client -> {
			while (menuKey != null && menuKey.wasPressed()) {
				TawamiMenuScreen.requestOpen(vehicleCatalog);
			}
			long window = client.getWindow().getHandle();
			boolean keyDown = InputUtil.isKeyPressed(window, GLFW.GLFW_KEY_F7);
			if (keyDown && !menuKeyWasDown) {
				TawamiMenuScreen.requestOpen(vehicleCatalog);
			}
			menuKeyWasDown = keyDown;
			if (client.player != null && client.player != lastHintPlayer) {
				lastHintPlayer = client.player;
				boolean chinese = client.options.language != null
						&& client.options.language.toLowerCase(java.util.Locale.ROOT).startsWith("zh");
				client.player.sendMessage(Text.literal(chinese
						? "[Tawami] 按 F7 或输入 /tawami menu 打开 Tawami 菜单"
						: "[Tawami] Press F7 or run /tawami menu to open the Tawami menu"), false);
			}
			TawamiMenuScreen.tickPendingOpen(client);
		});

		ClientVehicleManager.initRenderHooks(); // 初始化渲染
		EntityRendererRegistry.register(Tawami.PHYSICS_VEHICLE_ENTITY, PhysicsVehicleRenderer::new);

		// Stop CPU physics before closing render-thread-owned resources.
		ClientLifecycleEvents.CLIENT_STOPPING.register(client -> {
			PHYSICS_SCHEDULER.close();
			PHYSICS_WORLD.closeEventTrace();
			VehicleTextureUploader.INSTANCE.closeFromAnyThread();
		});

		ClientPhysicsLoop physicsLoop = new ClientPhysicsLoop(
				PHYSICS_WORLD, PHYSICS_SCHEDULER, inputHandler, traceController);
		ClientTickEvents.START_CLIENT_TICK.register(physicsLoop::tick);
		ClientVehicleHudRenderer.register();
		RemotePhysicsClient.registerClient();
		BeamDebugRenderer.register();
		LatchDebugRenderer.register();
		RampDebugRenderer.register();
	}
}
