package com.shiroha.mmdskin.compat.vr.mirror;

import com.mojang.blaze3d.ProjectionType;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.resource.GraphicsResourceAllocator;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.*;
import com.shiroha.mmdskin.NativeFunc;
import com.shiroha.mmdskin.compat.vr.VrRenderState;
import com.shiroha.mmdskin.compat.vr.VrGlCompat;
import com.shiroha.mmdskin.compat.vr.VivecraftReflectionBridge;
import com.shiroha.mmdskin.compat.vr.VRDataProvider;
import com.shiroha.mmdskin.compat.vr.VrLinkedActions;
import com.shiroha.mmdskin.player.model.PlayerModelResolver;
import com.shiroha.mmdskin.renderer.api.RenderContext;
import com.shiroha.mmdskin.renderer.compat.IrisCompat;
import com.shiroha.mmdskin.renderer.compat.IrisMaterialPass;
import com.shiroha.mmdskin.renderer.integration.ModelPropertyHelper;
import com.shiroha.mmdskin.renderer.integration.player.ItemRenderHelper;
import com.shiroha.mmdskin.renderer.integration.player.PlayerMixinDelegate;
import com.shiroha.mmdskin.renderer.integration.player.PlayerRenderHelper;
import com.shiroha.mmdskin.renderer.runtime.model.MMDModelManager;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.CoreShaders;
import net.minecraft.client.renderer.FogParameters;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.ShaderDefines;
import net.minecraft.client.renderer.ShaderProgram;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec3;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.joml.Matrix4f;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL;
import org.lwjgl.system.MemoryStack;

public final class VrMirrorRenderer {
    private static final Logger LOGGER = LogManager.getLogger();
    private static final class View {
        VrMirrorTarget target;
        final VrMirrorCapture.Resolution resolution = new VrMirrorCapture.Resolution();
        final IrisMirrorSceneCompat.ShaderView shader = new IrisMirrorSceneCompat.ShaderView();
        VrMirrorGeometry.Uv uv = VrMirrorGeometry.Uv.FULL;
        VrMirrorEyeFrame frame;
    }
    private static final View ordinary = new View();
    private static final View[] shaderViews = {new View(), new View(), new View()};
    private static View output = ordinary;
    private static ByteBufferBuilder itemBuffer;
    private static MultiBufferSource.BufferSource items;
    private static boolean rendering;
    private static boolean drawingAvatar;
    private static boolean scenePrepared;
    private static VrMirrorCapture capture;
    private static int textureLimit;
    private static final ShaderProgram SCENE_SURFACE = new ShaderProgram(
            ResourceLocation.fromNamespaceAndPath("mmdskin", "core/mirror_surface"), DefaultVertexFormat.POSITION_TEX, ShaderDefines.EMPTY);
    private static VrMirrorGeometry sceneMirror;
    private static Camera eyeCamera;
    private static Matrix4f eyeView;
    private static float eyePartialTick;
    private static boolean eyePending;
    private static final VrMirrorFallback fallback = new VrMirrorFallback();

    private VrMirrorRenderer() {}

    public static boolean isDrawingAvatar() { return drawingAvatar; }

    /** Crop only the final image. Refraction, bloom and temporal effects can sample the full input. */
    public static VrMirrorGeometry.PixelRect displayPixels(int width, int height) {
        return IrisMirrorSceneCompat.isShaded() && output.target != null
                && output.target.width == width && output.target.height == height
                ? output.uv.pixels(width, height) : null;
    }

    /** Requested quality is retained so a replacement context can use its full capabilities. */
    public static VrMirrorController.Mode effectiveMode() {
        return fallback.effectiveMode(VrMirrorController.mode());
    }

    private static boolean checkCaptureSupport() {
        if (fallback.useContext(GL.getCapabilities())) forgetContextResources();
        if (VrGlCompat.supportsDepthRange() && VrGlCompat.supportsClearDepth()
                && VrGlCompat.supportsFramebufferCapture()) return true;
        LOGGER.warn("MMD mirror disabled: renderer is missing depth-state or framebuffer entry points");
        showMessage("message.mmdskin.vr_mirror.unsupported",
                "当前渲染器缺少镜子所需的深度或帧缓冲功能，已关闭镜子。");
        VrMirrorController.reset();
        return false;
    }

    private static void showMessage(String key, String message) {
        var player = Minecraft.getInstance().player;
        if (player != null) player.displayClientMessage(
                net.minecraft.network.chat.Component.translatableWithFallback(key, message), true);
    }

    /** Queue a world-space mirror once per eye, before Vivecraft composites any GUI layers. */
    public static void beginEye(Camera camera, Matrix4f view, float partialTick) {
        if (VrMirrorScenePass.isRendering() || rendering) return;
        eyePending = VrMirrorController.isEnabled();
        if (eyePending) {
            eyeCamera = camera;
            eyeView = new Matrix4f(view);
            eyePartialTick = partialTick;
        }
    }

    /** Called in the world target before Vivecraft switches to its GUI/hand targets. */
    public static void renderBeforeUi() {
        if (!eyePending || VrMirrorScenePass.isRendering() || rendering) return;
        // Vivecraft may ask before Iris resolves its private MRTs. Leave the eye queued
        // for finishEye, after the main world has reached the final color target.
        if (IrisMaterialPass.isCollecting()) return;
        eyePending = false;
        render(eyeCamera, eyeView, eyePartialTick);
    }

    /** Non-Vivecraft/fallback passes still get a mirror, never a second late overlay. */
    public static void finishEye() {
        if (VrMirrorScenePass.isRendering() || rendering) return;
        renderBeforeUi();
        eyeCamera = null;
        eyeView = null;
    }

    /** Run the additional world pass before the eye's own LevelRenderer starts. */
    public static void prepareScene(GraphicsResourceAllocator allocator, DeltaTracker delta,
                                    Camera camera, GameRenderer renderer, Matrix4f eyeView, Matrix4f eyeProjection,
                                    VrMirrorScenePass.AfterLevel afterLevel) {
        if (VrMirrorScenePass.isRendering() || IrisCompat.isRenderingShadows()) return;
        scenePrepared = false;
        sceneMirror = null;
        if (VrMirrorController.mode() != VrMirrorController.Mode.HIGH || IrisMaterialPass.isCollecting()) return;
        if (!checkCaptureSupport()) return;
        VrMirrorController.updateInteraction();
        if (effectiveMode() != VrMirrorController.Mode.HIGH) return;
        VrMirrorGeometry mirror = VrMirrorController.geometry();
        if (mirror == null || !mirror.isVisibleFrom(camera.getPosition(), eyeView, eyeProjection)) return;
        capture = capturePlan(mirror, camera, eyeView, eyeProjection);
        if (capture == null) return;
        boolean shaded = IrisCompat.isIrisShaderActive();
        output = shaded ? shaderViews[VivecraftReflectionBridge.eyeIndex()] : ordinary;
        var view = mirror.reflectedView(camera.getPosition(), renderer.getRenderDistance() * 4, capture.region());
        if (view == null) return;
        var frame = shaded ? VrMirrorEyeFrame.create(mirror, camera.getPosition(), eyeView, eyeProjection,
                capture, renderer.getRenderDistance() * 4, textureLimit) : null;
        var desired = frame == null ? capture.surfaceSize(textureLimit) : frame.size();
        var size = frame == null ? output.resolution.update(desired.width(), desired.height(), System.nanoTime()) : desired;
        setSceneSurface(frame, frame == null ? VrMirrorGeometry.Uv.FULL : frame.bounds());
        try (VrRenderState saved = new VrRenderState()) {
            prepareDesktopPose(delta.getGameTimeDeltaPartialTick(false));
            beginCapture(frame == null ? view : frame.view(), size, false);
            VrMirrorScenePass.render(output.target, view, frame, allocator, delta, renderer, afterLevel,
                    frame == null ? null : output.shader);
            sceneMirror = mirror;
            scenePrepared = true;
        } catch (RuntimeException | LinkageError failure) {
            if (shaded && output.shader.disable(failure)) return;
            if (fallback.sceneFailed()) {
                LOGGER.warn("Full-scene VR mirror failed; keeping the avatar mirror for this graphics context", failure);
                showMessage("message.mmdskin.vr_mirror.scene_failed",
                        "当前渲染器无法绘制完整场景，镜子已降级为 LOW 人物模式。重新开启镜子可重试。");
            }
        }
    }

    public static void render(Camera camera, Matrix4f viewMatrix, float partialTick) {
        Minecraft mc = Minecraft.getInstance();
        if (!VrMirrorController.isEnabled() || rendering || VrMirrorScenePass.isRendering() || mc.player == null || mc.level == null
                || IrisCompat.isRenderingShadows()) return;
        if (!checkCaptureSupport()) return;
        // Drag input belongs to this eye's capture. Polling again here could put the
        // new surface at a different pose from the reflected camera used to draw it.
        if (!scenePrepared) VrMirrorController.updateInteraction();
        VrMirrorGeometry mirror = scenePrepared ? sceneMirror : VrMirrorController.geometry();
        if (mirror == null || (!scenePrepared && !mirror.isVisibleFrom(camera.getPosition(), viewMatrix,
                RenderSystem.getProjectionMatrix()))) return;
        rendering = true;
        boolean failed = false;
        try (VrRenderState saved = new VrRenderState()) {
            if (effectiveMode() != VrMirrorController.Mode.HIGH || !scenePrepared) {
                output = ordinary;
                capture = capturePlan(mirror, camera, viewMatrix, RenderSystem.getProjectionMatrix());
                if (capture != null) renderAvatar(mirror.reflectedView(camera.getPosition(), 64, capture.region()), partialTick);
            }
            saved.restoreTargetAndMatrices();
            RenderSystem.getModelViewStack().identity();
            RenderSystem.enableDepthTest();
            RenderSystem.depthFunc(GL11.GL_LEQUAL);
            RenderSystem.depthMask(true);
            RenderSystem.disableCull();
            RenderSystem.disableBlend();
            RenderSystem.setShaderColor(1, 1, 1, 1);
            int border = VrMirrorController.isGrabbed() ? 0xFFFFCA69
                    : VrMirrorController.isHighlighted() ? 0xFF72DDF7 : 0xFF344B61;
            drawFrame(mirror, camera.getPosition(), viewMatrix, border);
            if (capture != null && output.target != null) drawSurface(mirror, camera.getPosition(), viewMatrix);
            VrMirrorControls.renderControls(mirror, camera.getPosition(), viewMatrix);
        } catch (RuntimeException | LinkageError e) {
            LOGGER.error("MMD VR mirror rendering failed; closing mirror", e);
            showMessage("message.mmdskin.vr_mirror.capture_failed",
                    "当前镜子绘制失败，已关闭镜子并保留正常游戏画面。详情见日志。");
            failed = true;
        } finally {
            rendering = false;
        }
        if (failed) VrMirrorController.reset();
    }

    private static void renderAvatar(VrMirrorGeometry.ReflectedView view, float partialTick) {
        Minecraft mc = Minecraft.getInstance();
        var desired = capture.surfaceSize(Math.min(3072, textureLimit));
        beginCapture(view, output.resolution.update(desired.width(), desired.height(), System.nanoTime()), true);
        if (itemBuffer == null) {
            itemBuffer = new ByteBufferBuilder(1 << 20);
            items = MultiBufferSource.immediate(itemBuffer);
        }
        String name = VrLinkedActions.currentModelName();
        if (name == null) {
            if (!com.shiroha.mmdskin.compat.vr.VRArmHider.isLocalVrRuntimeActive()) renderVanillaAvatar(view, partialTick);
            return;
        }
        var model = MMDModelManager.GetModel(name, PlayerModelResolver.getCacheKey(mc.player));
        if (model == null) return;
        model.loadModelProperties(false);
        PlayerMixinDelegate.prepareLocalMirrorPose(model, partialTick);

        Vec3 origin = VRDataProvider.getRenderOrigin(mc.player, partialTick).subtract(view.eye());
        PoseStack stack = new PoseStack();
        stack.mulPose(view.rotation());
        stack.translate(origin.x, origin.y, origin.z);
        var heldItemHead = ItemRenderHelper.headForHeldItems(mc.player, stack, partialTick);
        float size = ModelPropertyHelper.getModelSize(model.properties)[0];
        stack.scale(size, size, size);
        var params = PlayerRenderHelper.calculateRenderParams(mc.player, model, partialTick);
        NativeFunc nativeApi = NativeFunc.GetInst();
        long handle = model.model.getModelHandle();
        boolean eyeMask = nativeApi.IsFirstPersonMode(handle);
        try {
            drawingAvatar = true;
            nativeApi.SetFirstPersonMode(handle, false);
            RenderSystem.setShader(CoreShaders.RENDERTYPE_ENTITY_TRANSLUCENT);
            model.model.render(mc.player, params.bodyYaw, params.bodyPitch, params.translation, partialTick,
                    stack, LightTexture.FULL_BRIGHT, RenderContext.MIRROR);
            ItemRenderHelper.renderItems(mc.player, model, stack, items, LightTexture.FULL_BRIGHT, heldItemHead);
            items.endBatch();
        } finally {
            drawingAvatar = false;
            nativeApi.SetFirstPersonMode(handle, eyeMask);
        }
    }

    private static void prepareDesktopPose(float partialTick) {
        if (com.shiroha.mmdskin.compat.vr.VRArmHider.isLocalVrRuntimeActive()) return;
        String name = VrLinkedActions.currentModelName();
        var player = Minecraft.getInstance().player;
        if (name == null || player == null) return;
        var model = MMDModelManager.GetModel(name, PlayerModelResolver.getCacheKey(player));
        if (model != null) PlayerMixinDelegate.prepareLocalMirrorPose(model, partialTick);
    }

    private static void renderVanillaAvatar(VrMirrorGeometry.ReflectedView view, float partialTick) {
        Minecraft mc = Minecraft.getInstance();
        var dispatcher = mc.getEntityRenderDispatcher();
        Camera previousCamera = dispatcher.camera;
        var previousRotation = new org.joml.Quaternionf(dispatcher.cameraOrientation());
        try {
            drawingAvatar = true;
            dispatcher.camera = new VrMirrorScenePass.ReflectedCamera(view, partialTick);
            dispatcher.overrideCameraOrientation(new org.joml.Quaternionf(dispatcher.camera.rotation()));
            Vec3 origin = VRDataProvider.getRenderOrigin(mc.player, partialTick).subtract(view.eye());
            PoseStack pose = new PoseStack();pose.mulPose(view.rotation());
            pose.translate(origin.x, origin.y, origin.z);
            // Render the entity directly: LOW omits dispatcher terrain shadows and
            // hitboxes, and never changes the dispatcher's saved shadow preference.
            renderVanillaPlayer(dispatcher.getRenderer(mc.player), mc.player, partialTick, pose);
            items.endBatch();
        } finally {
            dispatcher.camera = previousCamera;
            dispatcher.overrideCameraOrientation(previousRotation);
            drawingAvatar = false;
        }
    }

    private static <S extends net.minecraft.client.renderer.entity.state.EntityRenderState> void renderVanillaPlayer(
            net.minecraft.client.renderer.entity.EntityRenderer<? super net.minecraft.client.player.LocalPlayer, S> renderer,
            net.minecraft.client.player.LocalPlayer player, float partialTick, PoseStack pose) {
        S state = renderer.createRenderState(player, partialTick);
        Vec3 offset = renderer.getRenderOffset(state);
        pose.translate(offset.x, offset.y, offset.z);
        renderer.render(state, pose, items, LightTexture.FULL_BRIGHT);
    }

    private static void beginCapture(VrMirrorGeometry.ReflectedView view, VrMirrorCapture.Size size, boolean avatarOnly) {
        VrMirrorTarget target = output.target;
        try {
            if (target == null) {
                // Publish before resize: failed FBO creation must not leak its object names.
                output.target = target = new VrMirrorTarget();
                target.setClearColor(0.045f, 0.06f, 0.08f, 1);
                target.resize(size.width(), size.height());
                target.setFilterMode(GL11.GL_LINEAR);
            } else if (target.width != size.width() || target.height != size.height()) {
                target.resize(size.width(), size.height());
                target.setFilterMode(GL11.GL_LINEAR);
            }
        } catch (RuntimeException | LinkageError failure) {
            // resize updates dimensions before it can fail; never reuse that partial target in LOW mode.
            RenderTarget failed = target;
            output.target = null;
            try { if (failed != null) failed.destroyBuffers(); }
            catch (RuntimeException | LinkageError cleanup) { failure.addSuppressed(cleanup); }
            throw failure;
        }
        GL11.glDisable(GL11.GL_STENCIL_TEST);
        RenderSystem.disableScissor();
        RenderSystem.depthMask(true);
        RenderSystem.depthFunc(GL11.GL_LEQUAL);
        // renderLevel clears both attachments in its frame graph. LOW draws the avatar directly.
        if (avatarOnly) target.clear();
        else VrGlCompat.clearDepth(1);
        target.bindWrite(true);
        RenderSystem.setProjectionMatrix(view.projection(), ProjectionType.PERSPECTIVE);
        RenderSystem.getModelViewStack().identity();
        RenderSystem.setShaderFog(FogParameters.NO_FOG);
        RenderSystem.enableDepthTest();
        RenderSystem.depthMask(true);
        RenderSystem.setShaderColor(1, 1, 1, 1);
    }

    private static VrMirrorCapture capturePlan(VrMirrorGeometry mirror, Camera camera, Matrix4f view, Matrix4f projection) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            var viewport = stack.mallocInt(4);
            GL11.glGetIntegerv(GL11.GL_VIEWPORT, viewport);
            if (textureLimit == 0) textureLimit = Math.min(GL11.glGetInteger(GL11.GL_MAX_TEXTURE_SIZE),
                    GL11.glGetInteger(GL30.GL_MAX_RENDERBUFFER_SIZE));
            return VrMirrorCapture.plan(mirror, camera.getPosition(), view, projection,
                    viewport.get(2), viewport.get(3), textureLimit);
        }
    }

    private static void drawFrame(VrMirrorGeometry mirror, Vec3 camera, Matrix4f view, int color) {
        RenderSystem.setShader(CoreShaders.POSITION_COLOR);
        BufferBuilder builder = Tesselator.getInstance().begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_COLOR);
        float x = VrMirrorGeometry.WIDTH / 2 + .025f;
        float y = VrMirrorGeometry.HEIGHT / 2 + .025f;
        colorVertex(builder, view, mirror.point(-x, -y).subtract(camera), color);
        colorVertex(builder, view, mirror.point(x, -y).subtract(camera), color);
        colorVertex(builder, view, mirror.point(x, y).subtract(camera), color);
        colorVertex(builder, view, mirror.point(-x, y).subtract(camera), color);
        BufferUploader.drawWithShader(builder.buildOrThrow());
    }

    static void setSceneSurface(VrMirrorEyeFrame frame, VrMirrorGeometry.Uv bounds) {
        output.frame = frame;
        output.uv = bounds;
    }

    private static void drawSurface(VrMirrorGeometry mirror, Vec3 camera, Matrix4f view) {
        // The world owns the capture alpha (the sky may have zero). Only the physical
        // surface is opaque. LOW still discards transparent background pixels.
        var surface = RenderSystem.setShader(scenePrepared ? SCENE_SURFACE : CoreShaders.POSITION_TEX);
        if (scenePrepared && surface != null) {
            var frame = output.frame;
            if (frame == null) {
                surface.safeGetUniform("MirrorOrigin").set(0f, 0f, 1f);
                surface.safeGetUniform("MirrorRight").set(1f, 0f, 0f);
                surface.safeGetUniform("MirrorUp").set(0f, 1f, 0f);
            } else {
                surface.safeGetUniform("MirrorOrigin").set(frame.uvOrigin());
                surface.safeGetUniform("MirrorRight").set(frame.uvRight());
                surface.safeGetUniform("MirrorUp").set(frame.uvUp());
            }
        }
        RenderSystem.setShaderTexture(0, output.target.getColorTextureId());
        BufferBuilder builder = Tesselator.getInstance().begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_TEX);
        var region = capture.region();
        Vec3 offset = mirror.normal().scale(VrMirrorGeometry.SURFACE_OFFSET).subtract(camera);
        // The virtual camera looks out of the back of the plane: reverse U for a mirror, not a video screen.
        var uv = scenePrepared && output.frame == null ? output.uv : VrMirrorGeometry.Uv.FULL;
        textureVertex(builder, view, mirror.point(region.left(), region.bottom()).add(offset), uv.right(), uv.bottom());
        textureVertex(builder, view, mirror.point(region.right(), region.bottom()).add(offset), uv.left(), uv.bottom());
        textureVertex(builder, view, mirror.point(region.right(), region.top()).add(offset), uv.left(), uv.top());
        textureVertex(builder, view, mirror.point(region.left(), region.top()).add(offset), uv.right(), uv.top());
        BufferUploader.drawWithShader(builder.buildOrThrow());
    }

    private static void colorVertex(BufferBuilder builder, Matrix4f view, Vec3 pos, int color) {
        builder.addVertex(view, (float) pos.x, (float) pos.y, (float) pos.z).setColor(color);
    }

    private static void textureVertex(BufferBuilder builder, Matrix4f view, Vec3 pos, float u, float v) {
        builder.addVertex(view, (float) pos.x, (float) pos.y, (float) pos.z).setUv(u, v);
    }

    public static void release() {
        checkReleaseContext();
        fallback.reset();
        SodiumMirrorCompat.clearPending();
        scenePrepared = false;
        capture = null;
        eyePending = false;
        eyeCamera = null;
        eyeView = null;
        releaseShaderViews();
        releaseTarget(ordinary);
        if (itemBuffer != null) { itemBuffer.close(); itemBuffer = null; items = null; }
    }

    public static void releaseShaderViews() {
        checkReleaseContext();
        for (View eye : shaderViews) {
            eye.shader.close();
            releaseTarget(eye);
        }
        scenePrepared = false;
        sceneMirror = null;
        output = ordinary;
    }

    private static void checkReleaseContext() {
        boolean allocated = ordinary.target != null;
        for (View eye : shaderViews) allocated |= eye.target != null;
        if (allocated && fallback.useContext(GL.getCapabilities())) forgetContextResources();
    }

    private static void releaseTarget(View eye) {
        eye.resolution.reset();
        eye.frame = null;
        VrMirrorTarget target = eye.target;
        if (target != null) {
            int draw = GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING);
            int read = GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING);
            if (target.ownsFramebuffer(draw)) draw = 0;
            if (target.ownsFramebuffer(read)) read = 0;
            try { target.destroyBuffers(); }
            catch (RuntimeException | LinkageError failure) { LOGGER.warn("Unable to release mirror capture target", failure); }
            finally {
                eye.target = null;
                GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, draw);
                GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, read);
            }
        }
    }

    /** Old GL names may refer to unrelated objects in a new context. Leave them untouched. */
    private static void forgetContextResources() {
        textureLimit = 0;
        for (View eye : shaderViews) {
            eye.shader.forget();
            eye.target = null;
            eye.resolution.reset();
            eye.frame = null;
        }
        output = ordinary;
        ordinary.target = null;
        ordinary.resolution.reset();
        scenePrepared = false;
        capture = null;
        SodiumMirrorCompat.clearPending();
        if (itemBuffer != null) { itemBuffer.close(); itemBuffer = null; items = null; }
    }

}
