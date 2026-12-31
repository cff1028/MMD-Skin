package com.shiroha.mmdskin.renderer.compat;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Set;
import com.shiroha.mmdskin.compat.vr.mirror.VrMirrorRenderer;
import org.apache.logging.log4j.LogManager;
import org.joml.Vector3f;
import org.joml.Vector4f;

import static org.lwjgl.opengl.GL33C.*;

/**
 * Per-eye depth layers isolate geometry behind glass and water. A separate color attachment records the
 * pack's response to the base material.
 */
public final class IrisSceneColor implements AutoCloseable {
    private static final float[] NO_MEASUREMENT = new float[4];
    private Bindings api;
    private boolean unavailable;
    private int framebuffer;
    private int baseFramebuffer, baseTexture, baseWidth, baseHeight;
    private int displayCopy, copyWidth, copyHeight, copyFormat;
    private boolean resolvedTarget;
    private int attachedColor, attachedWidth, attachedHeight, colorFormat;
    private boolean complete;
    private IrisSceneLayout layout = IrisSceneLayout.RESOLVED;
    private Object pool, compositeRenderer;
    private boolean alternate;
    private Object lightingPass;
    private Field passFramebuffer;
    private Method framebufferId;
    private int lightingAttachment;
    private int jitterProgram, jitterLocation = -1;
    private final float[] jitter = new float[2];
    private Object celestialUniforms;
    private Method shadowLightPosition;

    public void configure(Object pipeline, Object programs) {
        try {
            // Ask the same supplier Iris uses for shadowLightPosition. Its vector is already
            // in this eye's view space and includes the active pack's sun path rotation.
            var type = Class.forName("net.irisshaders.iris.uniforms.CelestialUniforms", false,
                    pipeline.getClass().getClassLoader());
            float rotation = (float) pipeline.getClass().getMethod("getSunPathRotation").invoke(pipeline);
            celestialUniforms = type.getConstructor(float.class).newInstance(rotation);
            shadowLightPosition = type.getMethod("getShadowLightPosition");
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
            shadowLightPosition = null;
        }
        try {
            pool = field(pipeline, "renderTargets");
            api = new Bindings(pool.getClass());
            layout = IrisSceneLayout.resolve(programs);
            if (!hasOpaqueColor()) return;
            var flipped = (Set<?>) pipeline.getClass().getMethod("getFlippedAfterTranslucent").invoke(pipeline);
            alternate = flipped.contains(layout.buffer());
            if (layout.jittered()) {
                try {
                    findJitterUniform(pipeline);
                } catch (ReflectiveOperationException ignored) {
                    // The slope tolerance also supports programs without an accessible jitter uniform.
                }
            }
            if (layout.afterComposite()) {
                compositeRenderer = field(pipeline, "compositeRenderer");
                // Match the compiled pass and its real MRT routing, including any disabled/compute passes.
                for (Object pass : (List<?>) field(compositeRenderer, "passes")) {
                    if (!"composite".equals(field(pass, "name"))) continue;
                    int[] outputs = (int[]) field(pass, "drawBuffers");
                    for (int i = 0; i < outputs.length; i++) {
                        if (outputs[i] != layout.buffer()) continue;
                        lightingPass = pass;
                        passFramebuffer = lookup(pass, "framebuffer");
                        framebufferId = passFramebuffer.getType().getMethod("getId");
                        lightingAttachment = GL_COLOR_ATTACHMENT0 + i;
                        return;
                    }
                }
                layout = IrisSceneLayout.RESOLVED;
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
            useResolved(failure);
        }
    }

    private void findJitterUniform(Object pipeline) throws ReflectiveOperationException {
        // A deferred lighting pass has just received this eye's actual pack-defined TAA offset.
        for (Object pass : (List<?>) field(field(pipeline, "deferredRenderer"), "passes")) {
            Object program = field(pass, "program");
            if (program == null) continue;
            int id = (int) program.getClass().getMethod("getProgramId").invoke(program);
            int location = glGetUniformLocation(id, "taaOffset");
            if (location >= 0) {
                jitterProgram = id;
                jitterLocation = location;
                return;
            }
        }
    }

    private static Object field(Object owner, String name) throws ReflectiveOperationException {
        return lookup(owner, name).get(owner);
    }

    private static Field lookup(Object owner, String name) throws NoSuchFieldException {
        for (Class<?> type = owner.getClass(); type != null; type = type.getSuperclass()) {
            try {
                var f = type.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (NoSuchFieldException ignored) {}
        }
        throw new NoSuchFieldException(name);
    }

    IrisSceneLayout layout() { return layout; }
    boolean hasOpaqueColor() { return !unavailable && layout.buffer() >= 0; }
    float jitterX() { return jitter[0]; }
    float jitterY() { return jitter[1]; }
    boolean awaitsComposite() { return hasOpaqueColor() && lightingPass != null; }
    boolean isLightingOutput(Object renderer) {
        if (!awaitsComposite() || renderer != compositeRenderer) return false;
        try {
            // Iris replaces a pass's framebuffer when the window or an eye target changes size.
            int id = (int) framebufferId.invoke(passFramebuffer.get(lightingPass));
            return glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING) == id;
        } catch (ReflectiveOperationException | RuntimeException failure) {
            useResolved(failure);
            return false;
        }
    }

    boolean bindOpaque() {
        if (!hasOpaqueColor() || api == null) return false;
        try {
            Object color = api.target.invoke(pool, layout.buffer());
            if (color == null) return false;
            int texture = layout.afterComposite() ? glGetFramebufferAttachmentParameteri(GL_DRAW_FRAMEBUFFER, lightingAttachment,
                    GL_FRAMEBUFFER_ATTACHMENT_OBJECT_NAME) : (int) (alternate ? api.altTexture : api.mainTexture).invoke(color);
            if (!bindLayers(texture, (int) api.colorWidth.invoke(color), (int) api.colorHeight.invoke(color), false, false)) return false;
            if (jitterLocation >= 0) glGetUniformfv(jitterProgram, jitterLocation, jitter);
            return true;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
            useResolved(failure);
            return false;
        }
    }

    boolean bindResolved(int texture, int fallbackDepth, int width, int height) {
        if (unavailable) return false;
        try {
            if (api != null && bindLayers(texture, width, height, true, fallbackDepth > 0)) return true;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
            api = null;
            useResolved(failure);
        }
        // Even packs without a separate opaque snapshot have the displayed entity and its
        // world depth. A shared depth layer admits visible receivers only.
        return fallbackDepth > 0 && bindTextures(texture, width, height, fallbackDepth, fallbackDepth, true);
    }

    boolean srgbTexture() { return colorFormat == GL_SRGB8 || colorFormat == GL_SRGB8_ALPHA8; }

    void readLightDirection(Vector3f direction) {
        direction.zero();
        if (shadowLightPosition == null) return;
        try {
            var position = (Vector4f) shadowLightPosition.invoke(celestialUniforms);
            direction.set(position.x, position.y, position.z);
            if (direction.isFinite() && direction.lengthSquared() > 0) direction.normalize();
            else direction.zero();
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
            shadowLightPosition = null;
        }
    }

    private boolean bindLayers(int texture, int width, int height, boolean resolved, boolean allowSharedDepth) throws ReflectiveOperationException {
        if (texture == 0 || width <= 0 || height <= 0
                || width != (int) api.width.invoke(pool) || height != (int) api.height.invoke(pool)) return false;
        int front = (int) api.depth.invoke(pool);
        int opaque = (int) api.depthId.invoke(api.opaqueDepth.invoke(pool));
        if (front == opaque && !allowSharedDepth) return false;
        return bindTextures(texture, width, height, front, opaque, resolved);
    }

    private boolean bindTextures(int texture, int width, int height, int front, int opaque, boolean resolved) {
        if (texture <= 0 || width <= 0 || height <= 0 || front <= 0 || opaque <= 0
                || texture == front || texture == opaque) return false;
        if (framebuffer == 0) framebuffer = glGenFramebuffers();
        glBindFramebuffer(GL_FRAMEBUFFER, framebuffer);
        if (texture != attachedColor || width != attachedWidth || height != attachedHeight) {
            glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, texture, 0);
            glReadBuffer(GL_COLOR_ATTACHMENT0);
            glDrawBuffer(GL_COLOR_ATTACHMENT0);
            int component = glGetFramebufferAttachmentParameteri(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0,
                    GL_FRAMEBUFFER_ATTACHMENT_COMPONENT_TYPE);
            complete = component != GL_INT && component != GL_UNSIGNED_INT
                    && glCheckFramebufferStatus(GL_FRAMEBUFFER) == GL_FRAMEBUFFER_COMPLETE;
            bindTexture(IrisMaterialPass.SCENE_TEXTURE_UNIT, texture);
            colorFormat = glGetTexLevelParameteri(GL_TEXTURE_2D, 0, GL_TEXTURE_INTERNAL_FORMAT);
            attachedColor = texture;
            attachedWidth = width;
            attachedHeight = height;
        }
        if (!complete) return false;
        resolvedTarget = resolved;
        if (resolved) copyDisplay(width, height);
        else bindTexture(IrisMaterialPass.SCENE_TEXTURE_UNIT, texture);
        bindTexture(IrisMaterialPass.FRONT_DEPTH_TEXTURE_UNIT, front);
        bindTexture(IrisMaterialPass.OPAQUE_DEPTH_TEXTURE_UNIT, opaque);
        if (baseFramebuffer == 0) baseFramebuffer = glGenFramebuffers();
        if (baseTexture == 0) baseTexture = glGenTextures();
        if (baseWidth != width || baseHeight != height) {
            bindTexture(IrisMaterialPass.BASE_TEXTURE_UNIT, baseTexture);
            int unpack = glGetInteger(GL_PIXEL_UNPACK_BUFFER_BINDING);
            glBindBuffer(GL_PIXEL_UNPACK_BUFFER, 0);
            try {
                glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA16F, width, height, 0, GL_RGBA, GL_FLOAT, 0L);
            } finally {
                glBindBuffer(GL_PIXEL_UNPACK_BUFFER, unpack);
            }
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
            glBindFramebuffer(GL_DRAW_FRAMEBUFFER, baseFramebuffer);
            glFramebufferTexture2D(GL_DRAW_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, baseTexture, 0);
            glDrawBuffer(GL_COLOR_ATTACHMENT0);
            if (glCheckFramebufferStatus(GL_DRAW_FRAMEBUFFER) != GL_FRAMEBUFFER_COMPLETE) return false;
            clearReference();
            baseWidth = width;
            baseHeight = height;
        }
        if (srgbTexture()) glEnable(GL_FRAMEBUFFER_SRGB); else glDisable(GL_FRAMEBUFFER_SRGB);
        glViewport(0, 0, width, height);
        return true;
    }

    // Only the display fallback needs an image copy. The native HDR image can be sampled
    // directly while drawing to the independent light reference framebuffer.
    private void copyDisplay(int width, int height) {
        if (displayCopy == 0) displayCopy = glGenTextures();
        bindTexture(IrisMaterialPass.SCENE_TEXTURE_UNIT, displayCopy);
        if (width != copyWidth || height != copyHeight || colorFormat != copyFormat) {
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
            glCopyTexImage2D(GL_TEXTURE_2D, 0, colorFormat, 0, 0, width, height, 0);
            copyWidth = width;
            copyHeight = height;
            copyFormat = colorFormat;
        } else {
            var rect = VrMirrorRenderer.displayPixels(width, height);
            if (rect == null) glCopyTexSubImage2D(GL_TEXTURE_2D, 0, 0, 0, 0, 0, width, height);
            else glCopyTexSubImage2D(GL_TEXTURE_2D, 0, rect.x(), rect.y(), rect.x(), rect.y(), rect.width(), rect.height());
        }
    }

    void beginBaseReference() {
        bindTexture(IrisMaterialPass.BASE_TEXTURE_UNIT, 0);
        glBindFramebuffer(GL_DRAW_FRAMEBUFFER, baseFramebuffer);
        clearReference();
    }

    private static void clearReference() {
        glDisable(GL_SCISSOR_TEST);
        glColorMask(true, true, true, true);
        glClearBufferfv(GL_COLOR, 0, NO_MEASUREMENT);
    }

    void beginCoveredMaterials() {
        bindTexture(IrisMaterialPass.SCENE_TEXTURE_UNIT, resolvedTarget ? displayCopy : 0);
        glBindFramebuffer(GL_DRAW_FRAMEBUFFER, framebuffer);
        bindTexture(IrisMaterialPass.BASE_TEXTURE_UNIT, baseTexture);
    }

    void endDepthSampling() {
        // The final material draw uses the world's depth attachment for hardware depth testing.
        // Unbind it from the samplers before attaching it for drawing.
        bindTexture(IrisMaterialPass.FRONT_DEPTH_TEXTURE_UNIT, 0);
        bindTexture(IrisMaterialPass.OPAQUE_DEPTH_TEXTURE_UNIT, 0);
    }

    private static void bindTexture(int unit, int texture) {
        glActiveTexture(GL_TEXTURE0 + unit);
        glBindTexture(GL_TEXTURE_2D, texture);
        glBindSampler(unit, 0);
    }

    private void useResolved(Throwable failure) {
        layout = IrisSceneLayout.RESOLVED;
        lightingPass = null;
        LogManager.getLogger().debug("Using the resolved Iris display image for translucent materials", failure);
    }

    @Override public void close() {
        if (framebuffer != 0) glDeleteFramebuffers(framebuffer);
        if (baseFramebuffer != 0) glDeleteFramebuffers(baseFramebuffer);
        if (baseTexture != 0) glDeleteTextures(baseTexture);
        if (displayCopy != 0) glDeleteTextures(displayCopy);
        baseTexture = baseFramebuffer = displayCopy = framebuffer = 0;
        unavailable = true;
        lightingPass = compositeRenderer = pool = null;
        celestialUniforms = null;
    }

    private static final class Bindings {
        final Method target, mainTexture, altTexture, depth, opaqueDepth, depthId, width, height, colorWidth, colorHeight;

        Bindings(Class<?> pool) throws ReflectiveOperationException {
            target = pool.getMethod("get", int.class);
            depth = pool.getMethod("getDepthTexture");
            opaqueDepth = pool.getMethod("getDepthTextureNoTranslucents");
            depthId = opaqueDepth.getReturnType().getMethod("getTextureId");
            width = pool.getMethod("getCurrentWidth");
            height = pool.getMethod("getCurrentHeight");
            Class<?> color = target.getReturnType();
            mainTexture = color.getMethod("getMainTexture");
            altTexture = color.getMethod("getAltTexture");
            colorWidth = color.getMethod("getWidth");
            colorHeight = color.getMethod("getHeight");
        }
    }
}
