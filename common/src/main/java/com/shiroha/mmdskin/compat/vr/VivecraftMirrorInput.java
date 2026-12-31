package com.shiroha.mmdskin.compat.vr;

import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.world.phys.Vec3;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.joml.Quaternionf;
import org.joml.Quaternionfc;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Map;

public final class VivecraftMirrorInput {
    private static final Logger LOGGER = LogManager.getLogger();
    private static final String NEXT = "vivecraft.key.hotbarNext";
    private static final String PREVIOUS = "vivecraft.key.hotbarPrev";
    private static final String ATTACK = "key.attack";
    private static final String USE = "key.use";
    private static final String GUI_CLICK = "vivecraft.key.guiLeftClick";
    private static final String[] CONTEXTUAL = {"vivecraft.key.vrInteract", "vivecraft.key.climbeyGrab"};
    private static final Object LEGACY_MIRROR_OWNER = new Object();
    private static final Map<Object, Capture> owners = new IdentityHashMap<>();
    private static final Map<String, VivecraftActionCapture> suppressed = new HashMap<>();
    private static Object priorityProvider;
    private static volatile boolean initialized;
    private static Bindings bindings;
    private static boolean failureLogged;

    private VivecraftMirrorInput() {}

    /** 0 is main hand and 1 is off hand, including Vivecraft's reverse-hands mapping. */
    public static ControllerPose readController(int hand) {
        if (hand < 0 || hand > 1) return null;
        Bindings api = getBindings();
        if (api == null) return null;
        try {
            Object client = api.clientInstance.invoke(null);
            if (client == null || !(boolean) api.isVrActive.invoke(client)) return null;
            Object provider = api.providerInstance.invoke(null);
            if (provider == null || !(boolean) api.isControllerTracking.invoke(provider, hand)) return null;
            Object pose = api.worldRenderPose.invoke(client);
            if (pose == null) return null;
            Object part = (hand == 0 ? api.mainHand : api.offHand).invoke(pose);
            if (part == null) return null;
            Object rawPosition = api.position.invoke(part);
            Object rawRotation = api.rotation.invoke(part);
            if (!(rawPosition instanceof Vec3 position) || !(rawRotation instanceof Quaternionfc rotation)
                    || !Double.isFinite(position.x) || !Double.isFinite(position.y) || !Double.isFinite(position.z)
                    || !Float.isFinite(rotation.x()) || !Float.isFinite(rotation.y())
                    || !Float.isFinite(rotation.z()) || !Float.isFinite(rotation.w())) return null;
            Quaternionf orientation = new Quaternionf(rotation);
            if (!Float.isFinite(orientation.lengthSquared()) || orientation.lengthSquared() < 1.0e-6f) return null;
            orientation.normalize();
            // These actions are not handed: digitalData[1] is not an off-hand sample.
            // Match activeOrigin to the tracked device instead of assuming a hand.
            boolean grip = VivecraftActionInput.hasFrame(provider) ? VivecraftActionInput.logicalGrip(provider, hand).down()
                    : api.actionDown(provider, NEXT, hand) || api.actionDown(provider, PREVIOUS, hand);
            return new ControllerPose(position, orientation, grip);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
            logFailure(failure);
            return null;
        }
    }

    /** Raw trigger state remains readable while an input owner suppresses its game action. */
    public static boolean readTrigger(int hand) {
        if (hand < 0 || hand > 1) return false;
        Bindings api = getBindings();
        if (api == null) return false;
        try {
            Object client = api.clientInstance.invoke(null);
            if (client == null || !(boolean) api.isVrActive.invoke(client)) return false;
            Object provider = api.providerInstance.invoke(null);
            if (provider == null) return false;
            if (VivecraftActionInput.hasFrame(provider)) return VivecraftActionInput.logicalTrigger(provider, hand).down();
            // GUI action sets replace INGAME while a Screen is present.
            return Minecraft.getInstance().screen == null
                    ? api.actionDown(provider, ATTACK, hand)
                        || !VivecraftActionInput.usesDedicatedActions(provider.getClass()) && api.actionDown(provider, USE, hand)
                    : api.actionDown(provider, GUI_CLICK, hand);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
            logFailure(failure);
            return false;
        }
    }

    /** Calibration accepts either attack source; it does not need a tracked-hand origin. */
    public static boolean readAnyTrigger() {
        Bindings api = getBindings();
        if (api == null) return false;
        try {
            Object client = api.clientInstance.invoke(null);
            if (client == null || !(boolean) api.isVrActive.invoke(client)) return false;
            Object provider = api.providerInstance.invoke(null);
            if (provider == null) return false;
            if (VivecraftActionInput.hasFrame(provider)) {
                return VivecraftActionInput.trigger(0).down() || VivecraftActionInput.trigger(1).down();
            }
            String action = Minecraft.getInstance().screen == null ? ATTACK : GUI_CLICK;
            return api.rawActions.anyDown(api.inputAction.invoke(provider, action))
                    || Minecraft.getInstance().screen == null && !VivecraftActionInput.usesDedicatedActions(provider.getClass())
                        && api.rawActions.anyDown(api.inputAction.invoke(provider, USE));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
            logFailure(failure);
            return false;
        }
    }

    public record ControllerPose(Vec3 position, Quaternionf rotation, boolean gripDown) {}

    public static void setMirrorInteractionPriority(boolean active) {
        setInteractionPriority(LEGACY_MIRROR_OWNER, active, false);
    }

    /** Independent owners cannot accidentally release another tool's input capture. */
    public static void setInteractionPriority(Object owner, boolean hotbar, boolean trigger) {
        if (owner == null) throw new IllegalArgumentException("Input owner cannot be null");
        if (hotbar || trigger) owners.put(owner, new Capture(hotbar, trigger));
        else owners.remove(owner);
        refreshPriorities();
    }

    public static boolean isTriggerCapturedByOther(Object owner) {
        return owners.entrySet().stream().anyMatch(entry -> entry.getKey() != owner && entry.getValue().trigger());
    }

    /** Called before Vivecraft consumes actions, also completing release-after-button-up. */
    public static void refreshPriorities() {
        if (owners.isEmpty() && suppressed.isEmpty()) return;
        Bindings api = getBindings();
        if (api == null) return;
        try {
            Object provider = api.providerInstance.invoke(null);
            Object client = api.clientInstance.invoke(null);
            boolean running = client != null && (boolean) api.isVrActive.invoke(client);
            if (provider != priorityProvider) {
                restoreAll(api);
                priorityProvider = provider;
            }
            boolean hotbar = false;
            boolean trigger = false;
            for (Capture capture : owners.values()) {
                hotbar |= capture.hotbar();
                trigger |= capture.trigger();
            }
            updateCapture(api, provider, NEXT, running && hotbar, running);
            updateCapture(api, provider, PREVIOUS, running && hotbar, running);
            updateCapture(api, provider, ATTACK, running && trigger, running);
            updateCapture(api, provider, USE, running && trigger && VivecraftActionInput.isFallbackActive(), running);
            updateCapture(api, provider, GUI_CLICK, running && trigger, running);
            // Quest defaults also bind contextual world interaction to these same physical
            // triggers/grips. Capture only while an MMD tool owns interaction, not globally.
            boolean contextual = running && VivecraftActionInput.isFallbackActive() && (hotbar || trigger);
            for (String name : CONTEXTUAL) updateCapture(api, provider, name, contextual, running);
            // Non-OpenVR menu controls reuse existing actions. Suppress their normal
            // GUI scroll/grip effects while the spatial menu consumes the raw samples.
            boolean menu = running && VivecraftActionInput.isFallbackActive()
                    && com.shiroha.mmdskin.ui.spatial.SpatialMenuHost.isOpen();
            for (String name : VivecraftActionInput.MENU_CAPTURE_ACTIONS) {
                updateCapture(api, provider, name, menu, running);
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
            logFailure(failure);
        }
    }

    private static void updateCapture(Bindings api, Object provider, String name, boolean requested, boolean running)
            throws ReflectiveOperationException {
        VivecraftActionCapture saved = suppressed.get(name);
        Object action = provider == null ? null : api.inputAction.invoke(provider, name);
        if (saved != null && saved.action() != action) {
            saved.restore();
            suppressed.remove(name);
            saved = null;
        }
        if (requested && action != null && saved == null) {
            saved = new VivecraftActionCapture(action);
            suppressed.put(name, saved);
        }
        if (saved == null) return;
        boolean axis = VivecraftActionInput.isMenuAxis(name);
        boolean released = axis ? api.rawActions.axisReleased(saved.action()) : api.rawActions.released(saved.action());
        // Keep capture until release if OFF/confirmation closes under a held trigger.
        // An inactive action set (e.g. opening a GUI) is not evidence of release.
        if (saved.shouldRelease(requested, running, api.rawActions.anyDown(saved.action()) || axis && !released, released)) {
            saved.restore();
            suppressed.remove(name);
            return;
        }
        saved.disable();
        // Vivecraft's tracked axes intentionally bypass isEnabled while held. A menu
        // capture must stop that latch without destroying the raw samples we read.
        if (axis && api.currentlyInUse != null) api.currentlyInUse.setBoolean(saved.action(), false);
        api.unpress.invoke(saved.action());
        Object mapping = api.keyBinding.get(saved.action());
        if (mapping instanceof KeyMapping key) {
            key.setDown(false);
            while (key.consumeClick()) {  }
        }
        if (ATTACK.equals(name) && Minecraft.getInstance().gameMode != null) {
            Minecraft.getInstance().gameMode.stopDestroyBlock();
        }
    }

    private static void restoreAll(Bindings api) throws ReflectiveOperationException {
        var iterator = suppressed.values().iterator();
        while (iterator.hasNext()) {
            VivecraftActionCapture saved = iterator.next();
            saved.restore();
            iterator.remove();
        }
    }

    private record Capture(boolean hotbar, boolean trigger) {}

    private static void logFailure(Throwable failure) {
        if (!failureLogged) {
            failureLogged = true;
            LOGGER.warn("Unable to access Vivecraft mirror input", failure);
        }
    }

    private static Bindings getBindings() {
        if (!initialized) synchronized (VivecraftMirrorInput.class) {
            if (!initialized) {
                try { bindings = new Bindings(); }
                catch (ClassNotFoundException absent) { /* Vivecraft is optional. */ }
                catch (ReflectiveOperationException | LinkageError failure) { logFailure(failure); }
                initialized = true;
            }
        }
        return bindings;
    }

    private static final class Bindings {
        final Method clientInstance, isVrActive, worldRenderPose, mainHand, offHand, position, rotation;
        final Method providerInstance, isControllerTracking, inputAction;
        final Method unpress;
        final Field keyBinding, currentlyInUse;
        final VivecraftRawActionReader rawActions;

        Bindings() throws ReflectiveOperationException {
            Class<?> clientClass = Class.forName("org.vivecraft.api.client.VRClientAPI");
            Class<?> poseClass = Class.forName("org.vivecraft.api.data.VRPose");
            Class<?> partClass = Class.forName("org.vivecraft.api.data.VRBodyPartData");
            Class<?> providerClass = Class.forName("org.vivecraft.client_vr.provider.MCVR");
            Class<?> actionClass = Class.forName("org.vivecraft.client_vr.provider.openvr_lwjgl.VRInputAction");
            rawActions = new VivecraftRawActionReader(actionClass);
            clientInstance = clientClass.getMethod("instance");
            isVrActive = clientClass.getMethod("isVRActive");
            worldRenderPose = clientClass.getMethod("getWorldRenderPose");
            mainHand = poseClass.getMethod("getMainHand");
            offHand = poseClass.getMethod("getOffHand");
            position = partClass.getMethod("getPos");
            rotation = partClass.getMethod("getRotation");
            providerInstance = providerClass.getMethod("get");
            isControllerTracking = providerClass.getMethod("isControllerTracking", int.class);
            inputAction = providerClass.getMethod("getInputAction", String.class);
            unpress = actionClass.getMethod("unpressBindingImmediately");
            keyBinding = actionClass.getField("keyBinding");
            Field tracked = null;
            try {
                Field candidate = actionClass.getDeclaredField("currentlyInUse");
                if (candidate.trySetAccessible()) tracked = candidate;
            } catch (NoSuchFieldException ignored) { }
            currentlyInUse = tracked;
        }

        boolean actionDown(Object provider, String name, int hand) throws ReflectiveOperationException {
            Object action = inputAction.invoke(provider, name);
            if (action == null) return false;
            if (rawActions.isHanded(action)) return rawActions.sample(action, hand).down();
            VivecraftRawActionReader.Sample sample = rawActions.sample(action, 0);
            return sample.down() && VivecraftInputOriginResolver.hand(provider, sample.origin()) == hand;
        }
    }
}
