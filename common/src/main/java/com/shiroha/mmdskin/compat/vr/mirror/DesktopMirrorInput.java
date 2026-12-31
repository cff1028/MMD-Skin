package com.shiroha.mmdskin.compat.vr.mirror;

import com.mojang.blaze3d.platform.InputConstants;
import com.shiroha.mmdskin.compat.vr.VRArmHider;
import com.shiroha.mmdskin.stage.client.camera.MMDCameraController;
import com.shiroha.mmdskin.util.KeyMappingUtil;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import static org.lwjgl.glfw.GLFW.*;

public final class DesktopMirrorInput {
    private static final DesktopMirrorInputState STATE = new DesktopMirrorInputState();
    private static KeyMapping interactKey;
    private static boolean direct;
    private static VrMirrorGrab grab;
    private static VrMirrorController.Mode control;
    private static Vec3 hitPoint, rayDirection;
    private static boolean surface;
    private DesktopMirrorInput() {}

    public static void tick(KeyMapping key, boolean directInteraction) {
        interactKey = key; direct = directInteraction;
        while (key.consumeClick()) {} // A hold gate must never accumulate queued key presses.
        update();
    }
    public static Component interactionKeyName() {
        return interactKey == null ? Component.literal("Z") : interactKey.getTranslatedKeyMessage();
    }
    public static boolean directInteraction() { return direct; }
    private static boolean keyDown() {
        if (interactKey == null) return false;
        var key = KeyMappingUtil.getBoundKey(interactKey);
        long window = Minecraft.getInstance().getWindow().getWindow();
        if (key.getType() == InputConstants.Type.KEYSYM && key.getValue() != GLFW_KEY_UNKNOWN)
            return InputConstants.isKeyDown(window, key.getValue());
        if (key.getType() == InputConstants.Type.MOUSE)
            return glfwGetMouseButton(window, key.getValue()) == GLFW_PRESS;
        return interactKey.isDown();
    }
    private static boolean eligible(Minecraft mc) {
        return VrMirrorController.isEnabled() && VrMirrorController.isInCurrentWorld()
                && mc.player != null && mc.level != null && mc.screen == null && mc.getOverlay() == null
                && mc.isWindowActive() && mc.mouseHandler.isMouseGrabbed()
                && !MMDCameraController.getInstance().shouldBlockInput() && (direct || keyDown());
    }

    public static void update() {
        Minecraft mc = Minecraft.getInstance();
        if (VRArmHider.isLocalVrRuntimeActive()) { STATE.reset(); grab = null; control = null; hitPoint = rayDirection = null; surface = false; return; }
        long window = mc.getWindow().getWindow();
        boolean allowed = eligible(mc);
        boolean leftDown = glfwGetMouseButton(window, GLFW_MOUSE_BUTTON_LEFT) == GLFW_PRESS;
        boolean rightDown = glfwGetMouseButton(window, GLFW_MOUSE_BUTTON_RIGHT) == GLFW_PRESS;
        control = null; surface = false; hitPoint = rayDirection = null;
        if (!allowed || !leftDown) grab = null;
        if (allowed) {
            var camera = mc.gameRenderer.getMainCamera();
            Vec3 origin = camera.getPosition();
            var look = camera.getLookVector();
            Vec3 direction = new Vec3(look.x, look.y, look.z).normalize();
            if (grab != null && STATE.dragging())
                VrMirrorController.moveDesktop(grab.move(origin, new Quaternionf(camera.rotation())));
            var mirror = VrMirrorController.geometry();
            double distance = mirror.hitDistance(origin, direction, 6);
            surface = distance >= 0;
            control = VrMirrorControls.hit(mirror, origin, direction, 6);
            if (control != null) {
                var local = mirror.rayHitLocal(origin, direction, 6);
                distance = local == null ? -1 : local.z;
            }
            if (distance >= 0) {
                Vec3 point = origin.add(direction.scale(distance));
                var obstruction = mc.level.clip(new ClipContext(origin, point,
                        ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, mc.player));
                if (obstruction.getType() != HitResult.Type.MISS
                        && origin.distanceToSqr(obstruction.getLocation()) + .0001 < distance * distance) {
                    surface = false; control = null;
                } else { hitPoint = point; rayDirection = direction; }
                if (hitPoint != null) {
                    var entity = net.minecraft.world.entity.projectile.ProjectileUtil.getEntityHitResult(mc.player,
                            origin, point, mc.player.getBoundingBox().expandTowards(direction.scale(6)).inflate(1),
                            candidate -> !candidate.isSpectator() && candidate.isPickable(), distance * distance);
                    if (entity != null && origin.distanceToSqr(entity.getLocation()) + .0001 < distance * distance) {
                        surface = false; control = null; hitPoint = rayDirection = null;
                    }
                }
            }
        }
        STATE.update(allowed, surface || control != null, leftDown, rightDown);
        if (!STATE.dragging()) grab = null;
    }

    /** Called before MouseHandler mutates vanilla buttons or queues attack/use clicks. */
    public static boolean onMouseButton(long window, int button, int action) {
        Minecraft mc = Minecraft.getInstance();
        if (window != mc.getWindow().getWindow() || button != 0 && button != 1) return false;
        if (VRArmHider.isLocalVrRuntimeActive()) { STATE.reset(); cancel(); return false; }
        if (action == GLFW_RELEASE) {
            boolean consumed = STATE.release(button);
            update(); return consumed;
        }
        if (action != GLFW_PRESS) return false;
        update();
        if (!STATE.press(button, surface && control == null)) return false;
        if (mc.gameMode != null) mc.gameMode.stopDestroyBlock();
        if (button == 0) {
            if (control != null) VrMirrorController.setMode(control);
            else {
                var camera = mc.gameRenderer.getMainCamera();
                grab = VrMirrorGrab.begin(-1, VrMirrorController.geometry(), camera.getPosition(), new Quaternionf(camera.rotation()));
            }
        }
        return true;
    }
    public static void cancel() { STATE.cancel(); grab = null; control = null; hitPoint = rayDirection = null; surface = false; }
    public static boolean hovered() { return STATE.hovered(); }
    public static boolean dragging() { return STATE.dragging(); }
    public static boolean controlHovered(VrMirrorController.Mode mode) { return STATE.hovered() && control == mode; }
    public static boolean blocksAttack() { update(); return !VRArmHider.isLocalVrRuntimeActive() && STATE.blocksAttack(); }
    public static boolean blocksUse() { update(); return !VRArmHider.isLocalVrRuntimeActive() && STATE.blocksUse(); }

    /** Keep the vanilla crosshair, but remove a block/entity target behind an interactive mirror. */
    public static void filterPick() {
        update();
        if (!STATE.hovered() || hitPoint == null) return;
        Minecraft mc = Minecraft.getInstance();
        mc.hitResult = BlockHitResult.miss(hitPoint, Direction.getApproximateNearest(rayDirection), BlockPos.containing(hitPoint));
        mc.crosshairPickEntity = null;
    }
}
