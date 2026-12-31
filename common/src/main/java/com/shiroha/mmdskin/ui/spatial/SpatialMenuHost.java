package com.shiroha.mmdskin.ui.spatial;

import com.shiroha.mmdskin.compat.vr.VivecraftMirrorInput;
import com.shiroha.mmdskin.compat.vr.VrTriggerFocusState;
import com.shiroha.mmdskin.compat.vr.keyboard.VivecraftKeyboardBridge;
import com.shiroha.mmdskin.renderer.integration.player.HandItemPreview;
import com.shiroha.mmdskin.ui.spatial.backend.GameMenuBackend;
import com.shiroha.mmdskin.ui.spatial.lumen.input.InputState;
import com.shiroha.mmdskin.ui.spatial.lumen.ui.MenuApp;
import com.shiroha.mmdskin.ui.spatial.lumen.ui.SurfaceSpec;
import com.shiroha.mmdskin.ui.spatial.render.SpatialMenuCanvasTarget;
import com.shiroha.mmdskin.util.KeyMappingUtil;
import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.apache.logging.log4j.LogManager;
import org.joml.Matrix4f;
import org.joml.Vector3f;

import static org.lwjgl.glfw.GLFW.GLFW_KEY_ESCAPE;
import static org.lwjgl.glfw.GLFW.GLFW_KEY_TAB;

/** One menu update after each VR poll, one shared texture for all eye passes. */
public final class SpatialMenuHost {
    private static final Object CAPTURE = new Object();
    private static final SpatialMenuTransforms.ForwardGesture OPEN = new SpatialMenuTransforms.ForwardGesture();
    private static final SpatialMenuTransforms.DetailMotion DETAIL = new SpatialMenuTransforms.DetailMotion();
    private static final SpatialMenuTransforms.DetailMotion DISTANCE_PREVIEW = new SpatialMenuTransforms.DetailMotion();
    private static final VrTriggerFocusState FOCUS = new VrTriggerFocusState();
    private static final InputState INPUT = new InputState();
    private static final SpatialMenuCanvasTarget TARGET = new SpatialMenuCanvasTarget();
    private static final MenuVisibility VISIBILITY = new MenuVisibility();
    private static final DesktopMenuTransition DESKTOP_SURFACE = new DesktopMenuTransition();
    private static final DesktopMenuKeyState DESKTOP_KEY = new DesktopMenuKeyState();
    private static KeyMapping desktopMenuKey;
    private static MenuApp app;
    private static GameMenuBackend backend;
    private static MenuScreen screen;
    private static Screen parent;
    private static Screen nativeRootScreen;
    private static Matrix4f panel;
    private static SurfaceSpec spec;
    private static SpatialMenuVrBridge.Frame lastFrame;
    private static long lastPoll = Long.MIN_VALUE, lastTime;
    private static Object level;
    private static boolean waitRelease, scrollArmed, textInput, nativeSession, closing, failureLogged;
    private static int nativeFontDepth;
    private static boolean calibrationCapture;
    private static boolean desktop, desktopSurfacePainted;
    private SpatialMenuHost() {}

    private static boolean sessionOpen() { return screen != null && (Minecraft.getInstance().screen == screen || calibrationCapture && Minecraft.getInstance().screen == null) && app != null; }
    /** VR input integrations must not capture the ordinary desktop screen. */
    public static boolean isOpen() { return !desktop && sessionOpen(); }
    public static boolean isDesktopOpen() { return desktop && sessionOpen(); }
    /** Capture temporarily hides the menu while retaining its session and return destination. */
    public static boolean isMenuVisible() { return sessionOpen() && !calibrationCapture && !VISIBILITY.closed(); }
    public static HandItemPreview handItemPreview() {
        return isOpen() && !calibrationCapture && level == Minecraft.getInstance().level && app.editingHeldItems()
                ? backend.handItemPreview() : null;
    }
    public static boolean isNativeSession() { return nativeSession && Minecraft.getInstance().screen != null && !sessionOpen(); }
    public static boolean nativeFontActive() { return nativeFontDepth > 0; }
    public static void beginNativeFont() { nativeFontDepth++; }
    public static void endNativeFont() { nativeFontDepth = Math.max(0, nativeFontDepth - 1); }
    public static Matrix4f panelPose() { return isOpen() && panel != null ? new Matrix4f(panel) : null; }
    public static Matrix4f renderPanelPose() {
        if (!isOpen() || panel == null) return null;
        return calibrationCapture || spec.anchor() == SurfaceSpec.Anchor.RIGHT_HAND ? new Matrix4f(panel)
                : DETAIL.roomPose(SpatialMenuVrBridge.renderWorldFrame());
    }
    public static Matrix4f renderDistancePreviewPose() {
        return isOpen() && app.panelDistancePreview() != null
                ? DISTANCE_PREVIEW.roomPose(SpatialMenuVrBridge.renderWorldFrame()) : null;
    }
    public static float panelWidth() {
        return spec == null ? 0 : spec.recommendedWidthMetres() * (float)Math.clamp(app.panelScale(), .5, 2)
                * (calibrationCapture ? 1 : VISIBILITY.scale());
    }
    public static float panelHeight() { return spec == null ? 0 : panelWidth() * spec.height() / spec.width(); }

    public static void poll() {
        if (desktop) return;
        try {
            var frame = SpatialMenuVrBridge.pollFrame();
            if (frame == null) { if (screen != null) close(); OPEN.reset(); lastPoll = Long.MIN_VALUE; lastTime = 0; return; }
            if (frame.frameId() == lastPoll) return;
            lastPoll = frame.frameId(); lastFrame = frame;
            Minecraft mc = Minecraft.getInstance();
            if (nativeSession && (mc.screen == null || mc.screen instanceof net.minecraft.client.gui.screens.TitleScreen)
                    && !com.shiroha.mmdskin.compat.vr.VrCalibrationController.isActive()) nativeSession = false;
            boolean opening = OPEN.update(frame.right().tracked() && frame.rightStickActive(),
                    frame.rightStickX(), frame.rightStickY());
            if (mc.getOverlay() != null) return;
            if (screen != null && !isOpen() && (VISIBILITY.closing() || level != mc.level)) close();
            if (!isOpen()) {
                VivecraftMirrorInput.setInteractionPriority(CAPTURE, false, false);
                // The same stick scrolls specialist editors; do not nest another menu over them.
                if (opening && !nativeSession) openQuick(frame);
                else return;
            } else if (opening && VISIBILITY.closing() && !calibrationCapture) reopenDuringExit();
            if (level != mc.level) { close(); return; }
            if (nativeSession) { backend.refresh(); nativeSession = false; startPresentation(); }
            long now = System.nanoTime();
            double motionSeconds = lastTime == 0 ? 0 : Math.max(0, (now - lastTime) / 1e9); lastTime = now;
            float dt = (float)Math.min(.1, motionSeconds);
            if(calibrationCapture){
                if(!com.shiroha.mmdskin.compat.vr.VrCalibrationController.spatialCapture()){finishCalibration(false);return;}
                spec=SurfaceSpec.detail();
                Vector3f center=new Vector3f(frame.headPosition()).add(new Vector3f(frame.headDirection()).normalize().mul(1.3f));
                panel=SpatialMenuGeometry.faceHead(center,frame.headPosition());
                INPUT.down=false;INPUT.endFrame();INPUT.x=INPUT.y=-10000;
                VivecraftMirrorInput.setInteractionPriority(CAPTURE,false,false);
                paint(dt);return;
            }
            if (!advanceVisibility(motionSeconds)) return;
            if (VISIBILITY.closing()) {
                if (spec.anchor() == SurfaceSpec.Anchor.RIGHT_HAND && frame.right().tracked()) position(frame, spec);
                return;
            }
            if (panel == null || !app.surfaceSpec().equals(spec)) {
                position(frame, app.surfaceSpec()); resetSurfaceInput();
            } else if (spec.anchor() == SurfaceSpec.Anchor.RIGHT_HAND) {
                if (frame.right().tracked()) position(frame, spec);
            } else if (!updateDetail(frame, motionSeconds)) { requestClose(); return; }
            var left = frame.left(); var right = frame.right();
            SpatialMenuGeometry.Hit[] hit = {
                left.tracked() ? SpatialMenuGeometry.intersect(panel, panelWidth(), panelHeight(), left.aim()) : null,
                right.tracked() ? SpatialMenuGeometry.intersect(panel, panelWidth(), panelHeight(), right.aim()) : null
            };
            for (int hand = 0; hand < 2; hand++) if (hit[hand] != null && keyboardInFront(hand == 0 ? left : right, hit[hand].distance())) hit[hand] = null;
            if (waitRelease) {
                FOCUS.reset(); app.cancelPointer();
                // The menu action set only becomes active on the poll after opening.
                // An inactive sample is not evidence that a held trigger was released.
                if ((left.triggerActive() || right.triggerActive()) && !left.triggerDown() && !right.triggerDown()) waitRelease = false;
            }
            var update = FOCUS.update(left.triggerDown(), right.triggerDown(),
                    !waitRelease && left.tracked() && left.triggerActive() && (INPUT.down && FOCUS.focus() == 0 || hit[0] != null && hit[0].inside()),
                    !waitRelease && right.tracked() && right.triggerActive() && (INPUT.down && FOCUS.focus() == 1 || hit[1] != null && hit[1].inside()),
                    left.triggerChangedAt(), right.triggerChangedAt());
            var active = hit[update.focus()];
            INPUT.x = active == null ? -10000 : spec.x() + active.u() * spec.width();
            INPUT.y = active == null ? -10000 : spec.y() + active.v() * spec.height();
            INPUT.pressed = update.pressed(); INPUT.released = update.released(); INPUT.down = update.owner() >= 0;
            var focusedHand = update.focus() == 0 ? left : right;
            if (!focusedHand.tracked() || !focusedHand.triggerActive()) { app.cancelPointer(); INPUT.released = false; }
            if (!frame.rightStickActive()) scrollArmed = false;
            else if (Math.abs(frame.rightStickY()) < .3f) scrollArmed = true;
            if (frame.rightStickActive() && scrollArmed && Math.abs(frame.rightStickY()) > .25f)
                INPUT.scroll = frame.rightStickY() * dt * 9;
            VivecraftMirrorInput.setInteractionPriority(CAPTURE, true, true);
            boolean previewing = app.panelDistancePreview() != null;
            paint(dt);
            if (isOpen() && app.surfaceSpec().anchor() == SurfaceSpec.Anchor.HEAD_STABLE) {
                Double distance = app.panelDistancePreview();
                if (distance != null || previewing && INPUT.released) {
                    DISTANCE_PREVIEW.previewDistanceFrom(DETAIL, frame.world(), frame.headPosition(),
                            frame.headDirection(), distance != null ? distance : backend.number("ui.panelDistance"));
                    if (distance == null) DETAIL.acceptDistancePreview(DISTANCE_PREVIEW);
                }
                if (distance == null) DISTANCE_PREVIEW.reset();
            }
            INPUT.endFrame();
            if (!isOpen()) return; // an action may open a real Screen or start a world
            if (app.screenName().equals("closed")) requestClose();
            if (!isOpen() || VISIBILITY.closing()) return;
            if (!app.surfaceSpec().equals(spec)) {
                position(frame, app.surfaceSpec()); resetSurfaceInput();
                paint(0); // repaint the new layout, no input/animation advance
            }
            boolean wantsText = app.wantsTextInput();
            if (wantsText != textInput) { textInput = wantsText; showKeyboard(wantsText); }
        } catch (RuntimeException | LinkageError e) {
            if (!failureLogged) { failureLogged = true; LogManager.getLogger().error("[Spatial UI] Menu failed; releasing input", e); }
            close();
        }
    }
    private static void paint(float dt) {
        backend.beginFrame();
        try {
            backend.renderAvatarPreview(app.libraryPreviewModel(), app.libraryPreviewYaw());
            if (desktop) backend.renderWorkbenchPreview(app.editingHeldItems() ? app.desktopPreviewCamera(INPUT) : null);
            TARGET.render(app, INPUT, dt, !desktop);
        }
        finally { backend.endFrame(); }
    }

    private static void refreshMenu() {
        if (backend == null) {
            backend = new GameMenuBackend(SpatialMenuHost::requestClose, SpatialMenuHost::close);
            app = new MenuApp(backend);
        }
        backend.refresh();
    }

    private static void startPresentation() {
        VISIBILITY.setOpen(false, true);
        VISIBILITY.setOpen(true, backend.bool("ui.reducedMotion"));
        if (desktop) {
            spec = app.surfaceSpec();
            DESKTOP_SURFACE.select(spec, true);
            desktopSurfacePainted = false;
        }
        lastTime = 0;
    }

    private static void reopenDuringExit() {
        app.resumeSurface(spec);
        VISIBILITY.setOpen(true, backend.bool("ui.reducedMotion"));
        lastTime = System.nanoTime();
        resetSurfaceInput();
        INPUT.endFrame();
    }

    private static boolean advanceVisibility(double seconds) {
        if (app.screenName().equals("closed") && !VISIBILITY.closing()) {
            requestClose();
            seconds = 0;
        }
        if (!sessionOpen()) return false;
        VISIBILITY.advance(seconds, backend.bool("ui.reducedMotion"));
        if (!VISIBILITY.closed()) return true;
        close();
        return false;
    }

    /**
     * Keep the last painted surface until the fade ends. World changes and shutdown tear down
     * immediately.
     */
    private static void requestClose() {
        if (!sessionOpen() || calibrationCapture || level != Minecraft.getInstance().level) { close(); return; }
        if (VISIBILITY.closing()) return;
        VISIBILITY.setOpen(false, backend.bool("ui.reducedMotion"));
        lastTime = System.nanoTime();
        resetSurfaceInput();
        INPUT.endFrame();
        if (textInput) { showKeyboard(false); textInput = false; }
        if (VISIBILITY.closed()) close();
    }
    private static void openQuick(SpatialMenuVrBridge.Frame frame) {
        desktop = false;
        Minecraft mc = Minecraft.getInstance(); parent = mc.screen; level = mc.level;
        refreshMenu(); app.openQuick(); startPresentation(); screen = new MenuScreen(); mc.setScreen(screen);
        position(frame, app.surfaceSpec()); FOCUS.reset(); INPUT.endFrame(); INPUT.down = false;
        waitRelease = true; scrollArmed = false;
        try { Class.forName("org.vivecraft.client_vr.gameplay.screenhandlers.RadialHandler").getMethod("setOverlayShowing", boolean.class, Class.forName("org.vivecraft.client_vr.provider.ControllerType")).invoke(null, false, null); }
        catch (ReflectiveOperationException ignored) {}
    }
    public static void openDesktop() {
        Minecraft mc = Minecraft.getInstance();
        if (isDesktopOpen() && VISIBILITY.closing()) { reopenDuringExit(); return; }
        if (com.shiroha.mmdskin.compat.vr.VRArmHider.isLocalVrRuntimeActive() || mc.getOverlay() != null
                || mc.screen != null || mc.player == null) return;
        if (screen != null) close();
        desktop = true; parent = mc.screen; level = mc.level;
        refreshMenu(); app.openQuick(); app.openDetail(); startPresentation();
        panel = null;
        INPUT.down = false; INPUT.endFrame(); app.cancelPointer();
        screen = new MenuScreen(); mc.setScreen(screen);
    }

    /** Drain repeats even while a child screen is open; opening a Screen clears KeyMapping.isDown. */
    public static void tickDesktopKey(KeyMapping mapping) {
        tickDesktop();
        desktopMenuKey = mapping;
        boolean clicked = false;
        while (mapping.consumeClick()) clicked = true;
        var key = KeyMappingUtil.getBoundKey(mapping);
        long window = Minecraft.getInstance().getWindow().getWindow();
        boolean down = mapping.isDown();
        if (key.getType() == InputConstants.Type.KEYSYM && key.getValue() != org.lwjgl.glfw.GLFW.GLFW_KEY_UNKNOWN)
            down = InputConstants.isKeyDown(window, key.getValue());
        else if (key.getType() == InputConstants.Type.MOUSE)
            down = org.lwjgl.glfw.GLFW.glfwGetMouseButton(window, key.getValue()) == org.lwjgl.glfw.GLFW.GLFW_PRESS;
        if (DESKTOP_KEY.update(clicked || (down && isDesktopOpen() && VISIBILITY.closing()), down)) openDesktop();
    }

    /** An entire tap can occur between ticks while the fading screen still owns input. */
    private static boolean reopenOnBoundPress() {
        if (!DESKTOP_KEY.update(true, true) || !isDesktopOpen() || !VISIBILITY.closing()) return false;
        reopenDuringExit();
        return true;
    }

    /** Also observes world changes while a native child screen owns desktop input. */
    public static void tickDesktop() {
        if (!desktop) return;
        Minecraft mc = Minecraft.getInstance();
        if (level != mc.level || mc.player == null || com.shiroha.mmdskin.compat.vr.VRArmHider.isLocalVrRuntimeActive()
                || !sessionOpen() && (VISIBILITY.closing() || mc.screen == null || mc.screen instanceof net.minecraft.client.gui.screens.TitleScreen)) close();
    }

    private static DesktopMenuViewport desktopViewport(int width, int height) {
        return DesktopMenuViewport.transitioning(width, height, spec, DESKTOP_SURFACE.detailAmount(), VISIBILITY.scale());
    }

    private static boolean switchDesktopSurface(boolean reducedMotion) {
        SurfaceSpec next = app.surfaceSpec();
        if (next.equals(spec)) return false;
        boolean immediate = !desktopSurfacePainted || reducedMotion;
        if (!immediate) {
            float mix = DESKTOP_SURFACE.contentMix();
            TARGET.captureDesktopSurface(spec, mix);
            if (mix >= .5f) {
                screen.fadingSurface = spec;
                screen.fadingDismiss = app.dismissTarget();
            }
        }
        spec = next;
        DESKTOP_SURFACE.select(next, immediate);
        resetSurfaceInput();
        INPUT.endFrame();
        return true;
    }

    private static boolean desktopContentInteractive() {
        return app.surfaceSpec().equals(spec) && DESKTOP_SURFACE.contentMix() >= .5f;
    }

    private static void desktopPointer(double x, double y, int width, int height) {
        if (!isDesktopOpen()) return;
        if (!desktopContentInteractive()) { INPUT.x = INPUT.y = -10000; return; }
        var viewport = desktopViewport(width, height);
        INPUT.x = viewport.logicalX(x); INPUT.y = viewport.logicalY(y);
    }

    private static void renderDesktop(GuiGraphics graphics, int x, int y, int width, int height) {
        if (!isDesktopOpen()) return;
        tickDesktop();
        if (!isDesktopOpen()) return;
        try {
            if (nativeSession) { backend.refresh(); nativeSession = false; nativeRootScreen = null; startPresentation(); }
            graphics.flush();
            long now = System.nanoTime();
            double seconds = lastTime == 0 ? 0 : Math.max(0, (now - lastTime) / 1e9);
            lastTime = now;
            if (!advanceVisibility(seconds)) return;
            if (!VISIBILITY.closing()) {
                boolean reduced = backend.bool("ui.reducedMotion");
                // Keys can change layouts before painting; a button can do so inside paint.
                if (!switchDesktopSurface(reduced)) DESKTOP_SURFACE.advance(seconds, reduced);
                desktopPointer(x, y, width, height);
                // The page and surface transitions share wall time; MenuApp caps its simulation step.
                paint((float)seconds); INPUT.endFrame();
                if (!isDesktopOpen()) return;
                desktopSurfacePainted = true;
                if (app.screenName().equals("closed")) requestClose();
                if (!isDesktopOpen()) return;
                if (!VISIBILITY.closing() && switchDesktopSurface(reduced)) {
                    desktopPointer(x, y, width, height); paint(0);
                    if (!isDesktopOpen()) return;
                }
            }
            TARGET.drawDesktopMenu(desktopViewport(width, height).projection(), spec, VISIBILITY.opacity(), DESKTOP_SURFACE.contentMix());
        } catch (RuntimeException | LinkageError failure) {
            LogManager.getLogger().error("[MMD UI] Unable to render desktop menu", failure); close();
        }
    }
    private static void position(SpatialMenuVrBridge.Frame frame, SurfaceSpec next) {
        spec = next;
        DETAIL.reset(); DISTANCE_PREVIEW.reset();
        if (next.anchor() != SurfaceSpec.Anchor.RIGHT_HAND) { updateDetail(frame, 0); return; }
        Vector3f forward = new Vector3f(frame.headDirection().x, 0, frame.headDirection().z);
        if (forward.lengthSquared() < 1e-6f) forward.set(0, 0, -1); else forward.normalize();
        Vector3f center = frame.right().aim().getTranslation(new Vector3f()).add(new Vector3f(forward).mul(.32f)).add(0, .12f, 0);
        panel = SpatialMenuGeometry.faceHead(center, frame.headPosition());
    }
    private static boolean updateDetail(SpatialMenuVrBridge.Frame frame, double seconds) {
        if (app.panelDistancePreview() != null) {
            // Freeze in world space while editing, including in the two follow modes.
            panel = DETAIL.roomPose(frame.world());
            return panel != null;
        }
        boolean reduced = backend.bool("ui.reducedMotion");
        if (!DETAIL.update(frame.world(), frame.headPosition(), frame.headDirection(),
                SpatialMenuTransforms.DetailBehavior.parse(backend.string("ui.detailBehavior")),
                backend.number("ui.panelDistance"), backend.number("ui.closeDistance"),
                reduced ? 0 : backend.number("ui.positionSmoothingMs"),
                reduced ? 0 : backend.number("ui.rotationSmoothingMs"), seconds)) return false;
        panel = DETAIL.roomPose(frame.world());
        return panel != null;
    }
    private static void resetSurfaceInput() {
        FOCUS.reset(); app.cancelPointer(); waitRelease = true; INPUT.down = false;
        INPUT.pressed = INPUT.released = false;
        if (screen != null) screen.fadingDismissPressed = false;
    }
    public static void render() {
        if (!isOpen() || panel == null) return;
        try {
            Matrix4f renderPanel = renderPanelPose();
            if (renderPanel == null) return;
            Matrix4f mvp = SpatialMenuVrBridge.renderMatrix(renderPanel, panelWidth(), panelHeight());
            if (mvp == null) return;
            if (calibrationCapture) {
                TARGET.draw(mvp, spec);
            } else {
                Matrix4f preview = renderDistancePreviewPose();
                Matrix4f previewMvp = preview == null ? null : SpatialMenuVrBridge.renderMatrix(preview, panelWidth(), panelHeight());
                TARGET.drawMenu(mvp, spec, VISIBILITY.opacity(), previewMvp);
            }
        }
        catch (RuntimeException | LinkageError e) { LogManager.getLogger().error("[Spatial UI] Unable to draw menu", e); close(); }
    }
    public static void beginCalibration(){
        if (desktop) return;
        calibrationCapture=true;app.cancelPointer();FOCUS.reset();INPUT.down=false;INPUT.endFrame();
        showKeyboard(false);textInput=false;VivecraftMirrorInput.setInteractionPriority(CAPTURE,false,false);
    }
    public static void finishCalibration(boolean back){
        calibrationCapture=false;
        if(back&&!closing&&screen!=null&&level==Minecraft.getInstance().level){
            Minecraft.getInstance().setScreen(screen);app.navigateForTest("avatar-calibration");
            panel=null;resetSurfaceInput();startPresentation();
        }else if(!closing)close();
    }
    public static void openNative(Screen next) {
        if (next == null) return;
        if (app != null) app.cancelPointer();
        DISTANCE_PREVIEW.reset();
        if (backend != null) backend.flush();
        nativeSession = true; nativeRootScreen = next; panel = null; DETAIL.reset(); FOCUS.reset(); INPUT.down = false; INPUT.endFrame();
        if (!desktop) { showKeyboard(false); VivecraftMirrorInput.setInteractionPriority(CAPTURE, false, false); }
        textInput = false;
        Minecraft.getInstance().setScreen(next);
    }
    /** Only the specialist editor opened by this menu inherits our return destination. */
    public static boolean returnFromNativeRoot(Screen closingScreen) {
        Minecraft mc = Minecraft.getInstance();
        if (!nativeSession || screen == null || closingScreen != nativeRootScreen
                || mc.screen != closingScreen || level != mc.level) return false;
        mc.setScreen(screen);
        nativeRootScreen = null;
        return true;
    }
    public static void close() {
        if (closing) return; closing = true;
        try {
            if(calibrationCapture){calibrationCapture=false;com.shiroha.mmdskin.compat.vr.VrCalibrationController.cancelSpatial();}
            if (app != null) app.suspendSurface();
            DISTANCE_PREVIEW.reset();
            if (backend != null) backend.menuClosed();
            TARGET.clearItemIcons();
            if (backend != null) backend.flush();
            if (!desktop) { showKeyboard(false); VivecraftMirrorInput.setInteractionPriority(CAPTURE, false, false); }
            textInput = false;
            if (sessionOpen()) Minecraft.getInstance().setScreen(level == Minecraft.getInstance().level ? parent : null);
            screen = null; nativeRootScreen = null; panel = null; DETAIL.reset(); lastTime = 0;
            nativeSession = false; FOCUS.reset(); INPUT.down = false; INPUT.endFrame();
            VISIBILITY.setOpen(false, true);
            desktop = false;
        } finally { closing = false; }
    }
    public static void shutdown() {
        close(); if (app != null) app.close(); app = null; backend = null; TARGET.close();
        com.shiroha.mmdskin.renderer.runtime.model.opengl.PreparedPreviewModel.releaseShader();
        spec = null; parent = null; level = null; lastFrame = null; lastPoll = Long.MIN_VALUE; lastTime = 0;
        nativeFontDepth = 0; OPEN.reset(); SpatialMenuVrBridge.reset();
    }
    private static void showKeyboard(boolean visible) {
        try { Class.forName("org.vivecraft.client_vr.gameplay.screenhandlers.KeyboardHandler").getMethod("setOverlayShowing", boolean.class).invoke(null, visible); }
        catch (ReflectiveOperationException ignored) {}
    }
    private static boolean keyboardInFront(SpatialMenuVrBridge.Hand hand, float menuDistance) {
        try {
            Class<?> kb = Class.forName("org.vivecraft.client_vr.gameplay.screenhandlers.KeyboardHandler");
            if (!kb.getField("SHOWING").getBoolean(null)) return false;
            var pose = new Matrix4f((Matrix4f)kb.getField("ROTATION_ROOM").get(null)).setTranslation((Vector3f)kb.getField("POS_ROOM").get(null));
            var window = Minecraft.getInstance().getWindow();
            var hit = SpatialMenuGeometry.intersect(pose, .9f, .9f * window.getGuiScaledHeight() / window.getGuiScaledWidth(), hand.aim());
            return hit != null && hit.inside() && hit.distance() < menuDistance;
        } catch (ReflectiveOperationException | RuntimeException ignored) { return false; }
    }
    private static final class MenuScreen extends Screen {
        private SurfaceSpec fadingSurface;
        private MenuApp.HitTarget fadingDismiss;
        private boolean fadingDismissPressed, tabHeld;
        MenuScreen() { super(Component.literal("MMD Skin · Lumen")); }
        private boolean acceptsPointer() {
            return !VISIBILITY.closing() && VISIBILITY.opacity() > 0 && desktopContentInteractive();
        }
        private boolean overFadingDismiss(double x, double y) {
            if (fadingDismiss == null || VISIBILITY.closing() || DESKTOP_SURFACE.contentMix() >= 1) return false;
            var bounds = DesktopMenuViewport.transitioning(width, height, fadingSurface,
                    DESKTOP_SURFACE.detailAmount(), VISIBILITY.scale());
            float px = bounds.logicalX(x), py = bounds.logicalY(y);
            return px >= fadingDismiss.x() && px <= fadingDismiss.x() + fadingDismiss.w()
                    && py >= fadingDismiss.y() && py <= fadingDismiss.y() + fadingDismiss.h();
        }
        @Override public void tick() {
            // A native child's saved parent may outlive a disconnected/replaced world.
            if (screen != this && Minecraft.getInstance().screen == this) Minecraft.getInstance().setScreen(null);
        }
        @Override public void render(GuiGraphics graphics, int x, int y, float delta) {
            if (desktop) renderDesktop(graphics, x, y, width, height);
        }
        @Override public void renderBackground(GuiGraphics graphics, int x, int y, float delta) {}
        @Override public void removed() {
            // Also handles external screens replacing the menu (inventory, world loading,
            // specialist editors), without discarding the workbench's unsaved draft.
            if(app!=null)app.suspendSurface();
            if(backend!=null)backend.releaseScreenResources();
            TARGET.clearItemIcons();
            fadingDismiss = null;
            fadingDismissPressed = tabHeld = false;
        }
        @Override public boolean isPauseScreen() { return false; }
        @Override public boolean mouseClicked(double x, double y, int button) {
            if (!desktop) return false;
            if (desktopMenuKey != null && desktopMenuKey.matchesMouse(button) && reopenOnBoundPress()) return true;
            if (button == 0 && DESKTOP_SURFACE.contentMix() < .5f && overFadingDismiss(x, y)) {
                fadingDismissPressed = true;
                return true;
            }
            if (!acceptsPointer()) return true;
            desktopPointer(x, y, width, height);
            if (button == 1) return !INPUT.down && app.beginPreviewPan(INPUT.x, INPUT.y);
            if (button != 0 || app.previewPanning()) return false;
            INPUT.pressed = true; INPUT.down = true; return true;
        }
        @Override public boolean mouseReleased(double x, double y, int button) {
            if (!desktop) return false;
            if (desktopMenuKey != null && desktopMenuKey.matchesMouse(button)) DESKTOP_KEY.update(false, false);
            if (button == 0 && fadingDismissPressed) {
                fadingDismissPressed = false;
                if (overFadingDismiss(x, y)) requestClose();
                return true;
            }
            if (!acceptsPointer()) return true;
            desktopPointer(x, y, width, height);
            if (button == 1) return app.panPreviewTo(INPUT.x, INPUT.y, true);
            if (button != 0 || !INPUT.down) return false;
            INPUT.released = true; INPUT.down = false; return true;
        }
        @Override public boolean mouseDragged(double x, double y, int button, double dx, double dy) {
            if (!desktop) return false;
            if (!acceptsPointer()) return true;
            desktopPointer(x, y, width, height);
            return button == 0 || button == 1 && app.panPreviewTo(INPUT.x, INPUT.y, false);
        }
        @Override public void mouseMoved(double x, double y) {
            if (desktop && acceptsPointer()) { desktopPointer(x, y, width, height); app.panPreviewTo(INPUT.x, INPUT.y, false); }
        }
        @Override public boolean mouseScrolled(double x, double y, double horizontal, double vertical) {
            if (!desktop) return false;
            if (!acceptsPointer()) return true;
            desktopPointer(x, y, width, height); INPUT.scroll += (float)vertical; return true;
        }
        @Override public boolean charTyped(char c, int mods) {
            if (app != null && !VISIBILITY.closing() && (!desktop || desktopContentInteractive())) app.character(c);
            return true;
        }
        @Override public boolean keyPressed(int key, int scan, int mods) {
            if (desktop && desktopMenuKey != null && desktopMenuKey.matches(key, scan) && reopenOnBoundPress()) return true;
            if (app != null && !VISIBILITY.closing()) {
                if (desktop && key == GLFW_KEY_TAB) {
                    if (tabHeld) return true;
                    tabHeld = true;
                } else if (desktop && key != GLFW_KEY_ESCAPE && !desktopContentInteractive()) return true;
                if (desktop && app.wantsTextInput() && Screen.isPaste(key))
                    Minecraft.getInstance().keyboardHandler.getClipboard().codePoints().forEach(app::character);
                else app.key(key, org.lwjgl.glfw.GLFW.GLFW_PRESS, mods);
                if (app.screenName().equals("closed")) requestClose();
            }
            return true;
        }
        @Override public boolean keyReleased(int key, int scan, int mods) {
            if (key == GLFW_KEY_TAB) tabHeld = false;
            if (desktop && desktopMenuKey != null && desktopMenuKey.matches(key, scan)) DESKTOP_KEY.update(false, false);
            return super.keyReleased(key, scan, mods);
        }
        @Override public void onClose() { requestClose(); }
    }
}
