package me.mzy.tawami.minecraft.client.input;

import me.mzy.tawami.minecraft.Tawami;
import me.mzy.tawami.assets.config.TawamiConfig;
import me.mzy.tawami.minecraft.client.ClientVehicleManager;
import me.mzy.tawami.minecraft.client.network.RemotePhysicsClient;
import me.mzy.tawami.simulation.physics.SoftBodyVehicle;
import me.mzy.tawami.simulation.physics.electrics.ElectricBus;
import me.mzy.tawami.simulation.physics.electrics.ElectricSignals;
import me.mzy.tawami.simulation.physics.lights.VehicleLighting;
import me.mzy.tawami.minecraft.entity.PhysicsVehicleEntity;
import me.mzy.tawami.minecraft.network.VehicleLightStatePayload;
import me.mzy.tawami.minecraft.network.VehicleRidePayload;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.input.Input;
import net.minecraft.client.util.InputUtil;
import net.minecraft.entity.Entity;
import net.minecraft.entity.projectile.ProjectileUtil;
import net.minecraft.text.Text;
import net.minecraft.util.hit.EntityHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.RaycastContext;
import org.joml.Vector3d;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.List;

/** Polls configured vehicle controls and owns their edge-triggered state. */
public final class VehicleInputHandler {
    private static final double MAX_ENTER_DISTANCE_SQUARED = 36.0;
    private static volatile VehicleInputHandler active;

    private List<InputUtil.Key> exitVehicle;
    private List<AxisKey> steering;
    private List<AxisKey> throttle;
    private List<AxisKey> brake;
    private List<AxisKey> clutch;
    private List<InputUtil.Key> starter;
    private List<InputUtil.Key> shiftUp;
    private List<InputUtil.Key> shiftDown;
    private List<InputUtil.Key> shiftModeToggle, autoClutchToggle;
    private final TawamiConfig.Input configured;
    private List<InputUtil.Key> rangeBoxToggle;
    private List<InputUtil.Key> resetVehicle;
    private List<InputUtil.Key> headlightToggle;
    private List<InputUtil.Key> leftIndicator;
    private List<InputUtil.Key> rightIndicator;
    private List<InputUtil.Key> hazardToggle;
    private List<InputUtil.Key> fogToggle;

    private AxisTimes steeringTimes;
    private AxisTimes throttleTimes;
    private AxisTimes brakeTimes;
    private AxisTimes clutchTimes;

    private boolean shiftUpWasPressed;
    private boolean shiftDownWasPressed;
    private boolean shiftModeWasPressed, autoClutchWasPressed;
    private boolean rangeBoxToggleWasPressed;
    private boolean resetWasPressed;
    private boolean exitWasPressed;
    private boolean headlightWasPressed;
    private boolean leftIndicatorWasPressed;
    private boolean rightIndicatorWasPressed;
    private boolean hazardWasPressed;
    private boolean fogWasPressed;
    private SoftBodyVehicle controlledVehicle;
    private final TawamiConfig.Gamepad gamepadConfig;
    private final GamepadInput gamepad = new GamepadInput();

    public VehicleInputHandler(TawamiConfig.Input input) {
        this(input, null);
    }

    public VehicleInputHandler(TawamiConfig.Input input, TawamiConfig.Gamepad gamepad) {
        gamepadConfig = gamepad;
        configured = input == null ? new TawamiConfig.Input() : input;
        active = this;
        reloadBindings();
    }

    /** Re-resolves every configured key from {@link TawamiConfig.Input} in place. */
    public void reloadBindings() {
        TawamiConfig.Input defaults = TawamiConfig.Input.defaults();
        exitVehicle = resolve(configured.exitVehicle, defaults.exitVehicle, "exitVehicle");
        steering = resolve(configured.steering, defaults.steering, "steering");
        throttle = resolve(configured.throttle, defaults.throttle, "throttle");
        brake = resolve(configured.brake, defaults.brake, "brake");
        clutch = resolve(configured.clutch, defaults.clutch, "clutch");
        starter = resolve(configured.starter, defaults.starter, "starter");
        shiftUp = resolve(configured.shiftUp, defaults.shiftUp, "shiftUp");
        shiftDown = resolve(configured.shiftDown, defaults.shiftDown, "shiftDown");
        shiftModeToggle = resolve(configured.shiftModeToggle, defaults.shiftModeToggle, "shiftModeToggle");
        autoClutchToggle = resolve(configured.autoClutchToggle, defaults.autoClutchToggle, "autoClutchToggle");
        rangeBoxToggle = resolve(configured.rangeBoxToggle, defaults.rangeBoxToggle, "rangeBoxToggle");
        resetVehicle = resolve(configured.resetVehicle, defaults.resetVehicle, "resetVehicle");
        headlightToggle = resolve(configured.headlightToggle, defaults.headlightToggle, "headlightToggle");
        leftIndicator = resolve(configured.leftIndicator, defaults.leftIndicator, "leftIndicator");
        rightIndicator = resolve(configured.rightIndicator, defaults.rightIndicator, "rightIndicator");
        hazardToggle = resolve(configured.hazardToggle, defaults.hazardToggle, "hazardToggle");
        fogToggle = resolve(configured.fogToggle, defaults.fogToggle, "fogToggle");

        steeringTimes = times(configured.steering, defaults.steering);
        throttleTimes = times(configured.throttle, defaults.throttle);
        brakeTimes = times(configured.brake, defaults.brake);
        clutchTimes = times(configured.clutch, defaults.clutch);
        shiftUpWasPressed = false;
        shiftDownWasPressed = false;
        shiftModeWasPressed = false;
        autoClutchWasPressed = false;
        rangeBoxToggleWasPressed = false;
        resetWasPressed = false;
        exitWasPressed = false;
        headlightWasPressed = false;
        leftIndicatorWasPressed = false;
        rightIndicatorWasPressed = false;
        hazardWasPressed = false;
        fogWasPressed = false;
    }

    /** Refreshes the live handler used by the physics client loop after config edits. */
    public static void reloadActiveBindings() {
        VehicleInputHandler handler = active;
        if (handler != null) handler.reloadBindings();
    }

    public void tick(MinecraftClient client) {
        gamepad.poll(gamepadConfig);
        long window = client.getWindow().getHandle();
        boolean gameplayInput = client.currentScreen == null;
        boolean exitPressed = gameplayInput && (pressed(window, exitVehicle) || gamepad.exit);
        boolean resetPressed = gameplayInput && (pressed(window, resetVehicle) || gamepad.reset);
        boolean shiftUpPressed = gameplayInput && (pressed(window, shiftUp) || gamepad.shiftUp);
        boolean shiftDownPressed = gameplayInput && (pressed(window, shiftDown) || gamepad.shiftDown);
        boolean rangeBoxTogglePressed = gameplayInput && (pressed(window, rangeBoxToggle) || gamepad.rangeBox);

        boolean shiftModePressed = gameplayInput && (pressed(window, shiftModeToggle) || gamepad.shiftMode);
        boolean autoClutchPressed = gameplayInput && (pressed(window, autoClutchToggle) || gamepad.autoClutch);
        boolean toggleShiftMode = shiftModePressed && !shiftModeWasPressed;
        boolean toggleAutoClutch = autoClutchPressed && !autoClutchWasPressed;
        shiftModeWasPressed = shiftModePressed;
        autoClutchWasPressed = autoClutchPressed;

        boolean headlightPressed = gameplayInput && (pressed(window, headlightToggle) || gamepad.headlight);
        boolean leftIndicatorPressed = gameplayInput && (pressed(window, leftIndicator) || gamepad.leftIndicator);
        boolean rightIndicatorPressed = gameplayInput && (pressed(window, rightIndicator) || gamepad.rightIndicator);
        boolean hazardPressed = gameplayInput && (pressed(window, hazardToggle) || gamepad.hazard);
        boolean fogPressed = gameplayInput && (pressed(window, fogToggle) || gamepad.fog);
        boolean toggleHeadlight = headlightPressed && !headlightWasPressed;
        boolean toggleLeftIndicator = leftIndicatorPressed && !leftIndicatorWasPressed;
        boolean toggleRightIndicator = rightIndicatorPressed && !rightIndicatorWasPressed;
        boolean toggleHazard = hazardPressed && !hazardWasPressed;
        boolean toggleFog = fogPressed && !fogWasPressed;
        headlightWasPressed = headlightPressed;
        leftIndicatorWasPressed = leftIndicatorPressed;
        rightIndicatorWasPressed = rightIndicatorPressed;
        hazardWasPressed = hazardPressed;
        fogWasPressed = fogPressed;

        SoftBodyVehicle nextControlled = findControlledVehicle(client);
        if (controlledVehicle != nextControlled) {
            releaseContinuousInputs(controlledVehicle);
            controlledVehicle = nextControlled;
            configureInputFilter(controlledVehicle);
        }

        if (controlledVehicle == null) {
            updateEdgeState(exitPressed, resetPressed, shiftUpPressed, shiftDownPressed, rangeBoxTogglePressed);
            return;
        }

        if (exitPressed && !exitWasPressed) {
            requestExitControlledVehicle(client);
        }

        if (!gameplayInput) controlledVehicle.driverInputs.reset();
        float keyboardSteering = gameplayInput ? axisValue(window, steering) : 0.0f;
        float steeringValue = gameplayInput ? clampAxis(keyboardSteering + gamepad.steering) : 0.0f;
        float throttleValue = gameplayInput ? Math.max(axisValue(window, throttle), gamepad.throttle) : 0.0f;
        float brakeValue = gameplayInput ? Math.max(axisValue(window, brake), gamepad.brake) : 0.0f;
        float clutchValue = gameplayInput ? Math.max(axisValue(window, clutch), gamepad.clutch) : 0.0f;
        boolean starterPressed = gameplayInput && (pressed(window, starter) || gamepad.starter);

        if (resetPressed && !resetWasPressed) {
            resetControlledVehicleAtPlayer(client, controlledVehicle);
        }

        ElectricBus electrics = controlledVehicle.electrics;
        applyDefault(electrics, ElectricSignals.SHIFT_MODE, configured.sportMode);
        applyDefault(electrics, ElectricSignals.AUTO_CLUTCH, configured.autoClutch);
        applyDefault(electrics, ElectricSignals.AUTO_REV_MATCH, configured.autoRevMatch);
        applyDefault(electrics, ElectricSignals.AUTO_UPSHIFT_LIFT, configured.autoUpshiftLift);
        electrics.set(ElectricSignals.DRIVER_SHIFT_CONTROL, 1);
        if (toggleShiftMode) {
            double selected = electrics.get(ElectricSignals.SHIFT_MODE);
            boolean sport = selected == 0 ? controlledVehicle.powertrain.defaultSportMode() : selected > 0;
            setShiftPreference(electrics, ElectricSignals.SHIFT_MODE, !sport);
        }
        if (toggleAutoClutch) {
            setShiftPreference(electrics, ElectricSignals.AUTO_CLUTCH, electrics.get(ElectricSignals.AUTO_CLUTCH) < 0);
        }
        VehicleLighting lighting = controlledVehicle.lighting;
        if (toggleHeadlight) {
            int mode = lighting.toggleHeadlights();
            overlayMessage(client, mode == VehicleLighting.HEADLIGHTS_LOW ? "Headlights: LOW"
                    : (mode == VehicleLighting.HEADLIGHTS_HIGH ? "Headlights: HIGH" : "Headlights: OFF"));
        }
        if (toggleLeftIndicator) {
            int indicator = lighting.toggleLeftIndicator();
            overlayMessage(client, indicator == VehicleLighting.INDICATOR_LEFT ? "Left indicator: ON" : "Left indicator: OFF");
        }
        if (toggleRightIndicator) {
            int indicator = lighting.toggleRightIndicator();
            overlayMessage(client, indicator == VehicleLighting.INDICATOR_RIGHT ? "Right indicator: ON" : "Right indicator: OFF");
        }
        if (toggleHazard) {
            overlayMessage(client, lighting.indicator() == VehicleLighting.INDICATOR_HAZARD ? "Hazard lights: ON" : "Hazard lights: OFF");
        }
        if (toggleFog) {
            overlayMessage(client, lighting.isFogOn() ? "Fog lights: ON" : "Fog lights: OFF");
        }
        electrics.set(ElectricSignals.STEERING_INPUT, steeringValue);
        electrics.set(ElectricSignals.THROTTLE_INPUT, throttleValue);
        electrics.set(ElectricSignals.BRAKE_INPUT, brakeValue);
        electrics.set(ElectricSignals.CLUTCH_INPUT, clutchValue);
        electrics.set(ElectricSignals.STARTER_INPUT, starterPressed ? 1.0 : 0.0);
        if (shiftUpPressed && !shiftUpWasPressed) {
            incrementEvent(electrics, ElectricSignals.SHIFT_UP_EVENT);
        }
        if (shiftDownPressed && !shiftDownWasPressed) {
            incrementEvent(electrics, ElectricSignals.SHIFT_DOWN_EVENT);
        }
        if (rangeBoxTogglePressed && !rangeBoxToggleWasPressed) {
            incrementEvent(electrics, ElectricSignals.RANGE_BOX_TOGGLE_EVENT);
        }

        if (RemotePhysicsClient.isEnabled() && ClientPlayNetworking.canSend(VehicleLightStatePayload.ID)) {
            PhysicsVehicleEntity controlledEntity = ClientVehicleManager.entityFor(controlledVehicle);
            if (controlledEntity != null) {
                int runtime = 0;
                if (lighting.isRunningSignal()) {
                    runtime |= VehicleLightStatePayload.RUNTIME_RUNNING;
                }
                if (lighting.isReverseLightOn()) {
                    runtime |= VehicleLightStatePayload.RUNTIME_REVERSE;
                }
                if (lighting.isBrakeLightsOn()) {
                    runtime |= VehicleLightStatePayload.RUNTIME_BRAKE;
                }
                if (lighting.isLeftBlinkOn()) {
                    runtime |= VehicleLightStatePayload.RUNTIME_LEFT_BLINK;
                }
                if (lighting.isRightBlinkOn()) {
                    runtime |= VehicleLightStatePayload.RUNTIME_RIGHT_BLINK;
                }
                boolean electric = controlledVehicle.powertrain.isElectricDrive();
                if (electric) {
                    runtime |= VehicleLightStatePayload.RUNTIME_ELECTRIC;
                }
                float evSoc = electric ? controlledVehicle.powertrain.debugBatterySOC() : Float.NaN;
                ClientPlayNetworking.send(new VehicleLightStatePayload(
                        controlledEntity.getId(), lighting.packControls(), runtime, evSoc));
            }
        }

        updateEdgeState(exitPressed, resetPressed, shiftUpPressed, shiftDownPressed, rangeBoxTogglePressed);
    }

    private static void overlayMessage(MinecraftClient client, String message) {
        if (client.player != null) {
            client.player.sendMessage(Text.literal(message), true);
        }
    }

    private static void applyDefault(ElectricBus electrics, String signal, Boolean enabled) {
        if (enabled != null && electrics.get(signal) == 0) setShiftPreference(electrics, signal, enabled);
    }

    public static void setShiftPreference(ElectricBus electrics, String signal, boolean enabled) {
        electrics.set(signal, enabled ? 1 : -1);
    }

    public static SoftBodyVehicle findControlledVehicle(MinecraftClient client) {
        if (client.player == null) {
            return null;
        }
        Entity ridden = client.player.getVehicle();
        if (!(ridden instanceof PhysicsVehicleEntity)) {
            return null;
        }
        return ClientVehicleManager.getVehicle(ridden.getId());
    }

    private static void requestEnterTargetedVehicle(MinecraftClient client) {
        if (client.player == null || !(client.crosshairTarget instanceof EntityHitResult hit)) {
            return;
        }
        Entity target = hit.getEntity();
        if (!(target instanceof PhysicsVehicleEntity)
                || client.player.squaredDistanceTo(target) > MAX_ENTER_DISTANCE_SQUARED
                || !ClientPlayNetworking.canSend(VehicleRidePayload.ID)) {
            return;
        }
        ClientPlayNetworking.send(new VehicleRidePayload(target.getId(), true));
    }

    private static void requestExitControlledVehicle(MinecraftClient client) {
        if (client.player == null || !(client.player.getVehicle() instanceof PhysicsVehicleEntity vehicle)
                || !ClientPlayNetworking.canSend(VehicleRidePayload.ID)) {
            return;
        }
        ClientPlayNetworking.send(new VehicleRidePayload(vehicle.getId(), false));
    }

    public static void resetControlledVehicleAtPlayer(MinecraftClient client, SoftBodyVehicle vehicle) {
        if (client.player == null) {
            return;
        }
        vehicle.reset();
        me.mzy.tawami.minecraft.client.minecraft.MinecraftVehicleTransforms.rotateNodes(vehicle.nodes, client.player.getYaw(), 0, 0);
    }

    private static boolean pressed(long window, List<InputUtil.Key> keys) {
        for (InputUtil.Key key : keys) {
            if (pressed(window, key)) {
                return true;
            }
        }
        return false;
    }

    private static boolean pressed(long window, InputUtil.Key key) {
        if (key.getCategory() == InputUtil.Type.MOUSE) {
            return GLFW.glfwGetMouseButton(window, key.getCode()) == GLFW.GLFW_PRESS;
        }
        return InputUtil.isKeyPressed(window, key.getCode());
    }

    private static float axisValue(long window, List<AxisKey> keys) {
        float positive = 0.0f;
        float negative = 0.0f;
        for (AxisKey key : keys) {
            if (!pressed(window, key.key())) {
                continue;
            }
            positive = Math.max(positive, key.value());
            negative = Math.min(negative, key.value());
        }
        return Math.max(-1.0f, Math.min(1.0f, positive + negative));
    }

    private static float clampAxis(float value) {
        return Float.isFinite(value) ? Math.max(-1.0f, Math.min(1.0f, value)) : 0.0f;
    }

    private static void releaseContinuousInputs(SoftBodyVehicle vehicle) {
        if (vehicle == null) {
            return;
        }
        ElectricBus electrics = vehicle.electrics;
        electrics.set(ElectricSignals.DRIVER_SHIFT_CONTROL, 0);
        electrics.set(ElectricSignals.STEERING_INPUT, 0.0);
        electrics.set(ElectricSignals.THROTTLE_INPUT, 0.0);
        electrics.set(ElectricSignals.BRAKE_INPUT, 0.0);
        electrics.set(ElectricSignals.CLUTCH_INPUT, 0.0);
        electrics.set(ElectricSignals.STARTER_INPUT, 0.0);
        vehicle.driverInputs.reset();
    }

    private void configureInputFilter(SoftBodyVehicle vehicle) {
        if (vehicle == null) return;
        vehicle.driverInputs.configure(
                steeringTimes.riseTime(), steeringTimes.fallTime(),
                throttleTimes.riseTime(), throttleTimes.fallTime(),
                brakeTimes.riseTime(), brakeTimes.fallTime(),
                clutchTimes.riseTime(), clutchTimes.fallTime());
    }

    private void updateEdgeState(boolean exitPressed, boolean resetPressed,
                                 boolean shiftUpPressed, boolean shiftDownPressed,
                                 boolean rangeBoxTogglePressed) {
        exitWasPressed = exitPressed;
        resetWasPressed = resetPressed;
        shiftUpWasPressed = shiftUpPressed;
        shiftDownWasPressed = shiftDownPressed;
        rangeBoxToggleWasPressed = rangeBoxTogglePressed;
    }

    /** Removes vanilla mount movement and sneak-dismount behavior for Tawami vehicles. */
    public static void suppressVanillaRidingInput(Input input) {
        MinecraftClient client = MinecraftClient.getInstance();
        if (client.player == null || !(client.player.getVehicle() instanceof PhysicsVehicleEntity)) {
            return;
        }
        input.pressingForward = false;
        input.pressingBack = false;
        input.pressingLeft = false;
        input.pressingRight = false;
        input.movementForward = 0.0f;
        input.movementSideways = 0.0f;
        input.jumping = false;
        input.sneaking = false;
    }

    /**
     * Called at the exact point where Minecraft processes its Use action (right mouse by
     * default). Vehicle entry deliberately follows that vanilla action rather than adding
     * a second configurable Tawami binding.
     *
     * <p>Routing the request through the vanilla press itself (instead of a 20 Hz poll of the
     * raw mouse state) makes a fast momentary right-click reliable.
     */
    public static boolean tryVehicleEnterFromUse(MinecraftClient client) {
        if (client.player == null
                || client.player.hasVehicle()
                || client.currentScreen != null
                || !(client.crosshairTarget instanceof EntityHitResult hit)
                || !(hit.getEntity() instanceof PhysicsVehicleEntity)) {
            return false;
        }
        requestEnterTargetedVehicle(client);
        return true;
    }

    public static boolean tryVehicleLatchFromUse(MinecraftClient client) {
        if (client.player == null || client.player.isSpectator() || client.currentScreen != null) return false;
        float tickDelta = client.getRenderTickCounter().getTickDelta(true);
        var target = findAimedLatch(client, tickDelta, ClientVehicleManager.latchTargets(client.player, tickDelta));
        if (target == null) return false;
        target.toggle();
        return true;
    }

    public static ClientVehicleManager.LatchTarget findAimedLatch(
            MinecraftClient client, float tickDelta, List<ClientVehicleManager.LatchTarget> targets) {
        if (client.player == null || client.player.isSpectator() || targets.isEmpty()) return null;
        Entity viewer = client.getCameraEntity();
        if (viewer == null) return null;
        double reach = client.player.getEntityInteractionRange();
        Vec3d start;
        Vec3d direction;
        HitResult blockHit;
        EntityHitResult entityHit;
        var camera = client.gameRenderer.getCamera();
        if (viewer == client.player && client.player.getVehicle() instanceof PhysicsVehicleEntity
                && client.options.getPerspective().isFirstPerson() && camera.getFocusedEntity() == viewer) {
            // The driving camera uses the rendered seat pose and its own vehicle yaw offset.
            start = camera.getPos();
            var forward = camera.getHorizontalPlane();
            direction = new Vec3d(forward.x, forward.y, forward.z);
            Vec3d end = start.add(direction.multiply(reach));
            blockHit = viewer.getWorld().raycast(new RaycastContext(start, end,
                    RaycastContext.ShapeType.OUTLINE, RaycastContext.FluidHandling.NONE, viewer));
            entityHit = ProjectileUtil.raycast(viewer, start, end, new Box(start, end).expand(1.0),
                    entity -> entity.canHit() && !(entity instanceof PhysicsVehicleEntity), reach * reach);
        } else {
            start = viewer.getCameraPosVec(tickDelta);
            direction = viewer.getRotationVec(tickDelta);
            blockHit = viewer.raycast(reach, tickDelta, false);
            entityHit = client.crosshairTarget instanceof EntityHitResult hit ? hit : null;
        }
        if (blockHit.getType() == HitResult.Type.BLOCK) {
            reach = start.distanceTo(blockHit.getPos());
        }
        if (entityHit != null && !(entityHit.getEntity() instanceof PhysicsVehicleEntity)) {
            reach = Math.min(reach, start.distanceTo(entityHit.getPos()));
        }
        Vector3d eye = new Vector3d(start.x, start.y, start.z);
        Vector3d ray = new Vector3d(direction.x, direction.y, direction.z);
        ClientVehicleManager.LatchTarget closest = null;
        for (var target : targets) {
            double distance = target.volume().hitDistance(eye, ray, reach);
            if (distance < reach) {
                reach = distance;
                closest = target;
            }
        }
        return closest;
    }

    static float steeringValue(boolean leftPressed, boolean rightPressed) {
        return (rightPressed ? 1.0f : 0.0f) - (leftPressed ? 1.0f : 0.0f);
    }

    private static void incrementEvent(ElectricBus electrics, String signal) {
        electrics.set(signal, electrics.get(signal) + 1.0);
    }

    private static List<InputUtil.Key> resolve(TawamiConfig.KeyBinding configured,
                                                TawamiConfig.KeyBinding fallback,
                                                String action) {
        List<String> configuredKeys = configured == null ? null : configured.keys;
        List<String> translationKeys = configuredKeys == null || configuredKeys.isEmpty()
                ? fallback.keys : configuredKeys;
        List<InputUtil.Key> resolved = new ArrayList<>(translationKeys.size());
        for (String translationKey : translationKeys) {
            if (translationKey == null || translationKey.isBlank()) {
                continue;
            }
            try {
                resolved.add(InputUtil.fromTranslationKey(translationKey.trim()));
            } catch (IllegalArgumentException exception) {
                Tawami.LOGGER.warn("Invalid Tawami input key '{}' for {}; ignoring it",
                        translationKey, action);
            }
        }
        if (!resolved.isEmpty() || translationKeys == fallback.keys) {
            return List.copyOf(resolved);
        }
        Tawami.LOGGER.warn("No valid Tawami input keys configured for {}; using defaults", action);
        return resolve(fallback, fallback, action);
    }

    private static List<AxisKey> resolve(TawamiConfig.DirectionalBinding configured,
                                         TawamiConfig.DirectionalBinding fallback,
                                         String action) {
        List<TawamiConfig.AxisKey> configuredKeys = configured == null ? null : configured.keys;
        List<TawamiConfig.AxisKey> source = configuredKeys == null || configuredKeys.isEmpty()
                ? fallback.keys : configuredKeys;
        List<AxisKey> resolved = new ArrayList<>(source.size());
        for (TawamiConfig.AxisKey binding : source) {
            if (binding == null || binding.key == null || binding.key.isBlank()
                    || !Double.isFinite(binding.value) || binding.value == 0.0) {
                continue;
            }
            try {
                InputUtil.Key key = InputUtil.fromTranslationKey(binding.key.trim());
                resolved.add(new AxisKey(key, (float) Math.max(-1.0, Math.min(1.0, binding.value))));
            } catch (IllegalArgumentException exception) {
                Tawami.LOGGER.warn("Invalid Tawami input key '{}' for {}; ignoring it",
                        binding.key, action);
            }
        }
        if (!resolved.isEmpty() || source == fallback.keys) {
            return List.copyOf(resolved);
        }
        Tawami.LOGGER.warn("No valid Tawami input keys configured for {}; using defaults", action);
        return resolve(fallback, fallback, action);
    }

    private static AxisTimes times(TawamiConfig.AxisBinding configured,
                                  TawamiConfig.AxisBinding fallback) {
        double riseTime = configured != null && configured.riseTime != null
                ? configured.riseTime : fallback.riseTime;
        double fallTime = configured != null && configured.fallTime != null
                ? configured.fallTime : fallback.fallTime;
        return new AxisTimes(riseTime, fallTime);
    }

    private record AxisKey(InputUtil.Key key, float value) {
    }

    private record AxisTimes(double riseTime, double fallTime) {
    }
}
