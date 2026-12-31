package com.shiroha.mmdskin.renderer.integration.player;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.platform.GlStateManager;
import com.shiroha.mmdskin.compat.vr.VrRenderState;
import com.shiroha.mmdskin.compat.vr.VrGlCompat;
import com.shiroha.mmdskin.ui.spatial.render.NanoVgGlState;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GLCapabilities;
import org.lwjgl.system.MemoryStack;
import org.apache.logging.log4j.LogManager;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import static org.lwjgl.opengl.ARBImaging.GL_BLEND_COLOR;
import static org.lwjgl.opengl.GL33C.*;

/** Fade the completed item image, discarding every pixel unchanged from the identical scene copy. */
final class HeldItemFadeTarget {
    private static final List<HeldItemFadeTarget> CACHE = new ArrayList<>();
    private static GLCapabilities cacheContext;
    private static boolean warnedFailure;
    private final GLCapabilities context = GL.getCapabilities();
    private int framebuffer, resolvedFramebuffer, texture, colorBuffer, depthBuffer, stencilBuffer;
    private int beforeFramebuffer, beforeResolvedFramebuffer, beforeTexture, beforeColorBuffer;
    private int program, vertexArray;
    private Layout layout;

    private record Layout(int width, int height, int color, int depth, int stencil, int samples, boolean copyDepth) {}

    static void compose(float alpha, Consumer<Runnable> drawItems) {
        compose(alpha, drawItems, null);
    }

    static void compose(float alpha, Consumer<Runnable> drawItems, Runnable copiedSceneTransform) {
        int source = glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING);
        int[] viewport = new int[4], scissor = new int[4];
        glGetIntegerv(GL_VIEWPORT, viewport);
        glGetIntegerv(GL_SCISSOR_BOX, scissor);
        if (viewport[2] <= 0 || viewport[3] <= 0) return;
        boolean clipped = glIsEnabled(GL_SCISSOR_TEST);
        try (DrawBindings bindings = new DrawBindings(); VrRenderState ignored = new VrRenderState()) {
            // These scopes contain raw GL only, so Minecraft's binding/state caches remain valid.
            HeldItemFadeTarget prepared = null;
            try (NanoVgGlState raw = new NanoVgGlState()) {
                try {
                    Layout requested = readLayout(source, viewport[2], viewport[3]);
                    prepared = acquire(requested);
                    prepared.ensureLayout(requested);
                    prepared.copyScene(source, viewport, copiedSceneTransform);
                    int error = glGetError();
                    if (error != GL_NO_ERROR) throw new IllegalStateException("Held-item scene copy GL error: " + error);
                } catch (RuntimeException | LinkageError failure) {
                    prepared = null;
                    if (!warnedFailure) {
                        warnedFailure = true;
                        LogManager.getLogger().warn("[MMD] Held-item fade target unavailable; keeping the original item visible", failure);
                    }
                }
            }
            if (prepared == null) { drawItems.accept(() -> {}); return; }
            HeldItemFadeTarget target = prepared;
            drawItems.accept(() -> {
                // RenderType.setupRenderState can select ITEM_ENTITY_TARGET or MAIN_TARGET.
                // Always redirect AFTER setup, while retaining its original shader/blend/depth rules.
                glBindFramebuffer(GL_DRAW_FRAMEBUFFER, target.framebuffer);
                RenderSystem.viewport(0, 0, viewport[2], viewport[3]);
                if (clipped) RenderSystem.enableScissor(scissor[0] - viewport[0], scissor[1] - viewport[1], scissor[2], scissor[3]);
            });
            try (NanoVgGlState raw = new NanoVgGlState()) {
                target.composite(source, viewport, scissor, clipped, bindings.mask, alpha);
            }
        }
    }

    private static HeldItemFadeTarget acquire(Layout requested) {
        if (cacheContext != GL.getCapabilities()) {
            CACHE.clear(); // Previous-context names cannot be deleted in this context.
            cacheContext = GL.getCapabilities();
            warnedFailure = false;
        }
        for (HeldItemFadeTarget target : CACHE) {
            if (requested.equals(target.layout)) {
                CACHE.remove(target);
                CACHE.add(target);
                return target;
            }
        }
        if (CACHE.size() == 2) CACHE.removeFirst().delete();
        HeldItemFadeTarget target = new HeldItemFadeTarget();
        CACHE.add(target);
        return target;
    }

    private static Layout readLayout(int source, int width, int height) {
        int draw = glGetInteger(GL_DRAW_BUFFER0);
        int colorAttachment = source == 0 ? defaultAttachment(draw) : draw;
        int component = attachment(colorAttachment, GL_FRAMEBUFFER_ATTACHMENT_COMPONENT_TYPE);
        int color;
        if (component == GL_FLOAT) {
            color = attachment(colorAttachment, GL_FRAMEBUFFER_ATTACHMENT_RED_SIZE) > 16 ? GL_RGBA32F : GL_RGBA16F;
        } else if (component == GL_UNSIGNED_NORMALIZED) {
            color = attachment(colorAttachment, GL_FRAMEBUFFER_ATTACHMENT_COLOR_ENCODING) == GL_SRGB ? GL_SRGB8_ALPHA8 : GL_RGBA8;
        } else {
            throw new IllegalStateException("Unsupported held-item fade color attachment: " + component);
        }
        int depthAttachment = source == 0 ? GL_DEPTH : GL_DEPTH_ATTACHMENT;
        int stencilAttachment = source == 0 ? GL_STENCIL : GL_STENCIL_ATTACHMENT;
        int depth = 0, stencil = 0;
        if (attachment(depthAttachment, GL_FRAMEBUFFER_ATTACHMENT_OBJECT_TYPE) != GL_NONE) {
            int bits = attachment(depthAttachment, GL_FRAMEBUFFER_ATTACHMENT_DEPTH_SIZE);
            boolean floating = attachment(depthAttachment, GL_FRAMEBUFFER_ATTACHMENT_COMPONENT_TYPE) == GL_FLOAT;
            boolean packed = attachment(depthAttachment, GL_FRAMEBUFFER_ATTACHMENT_STENCIL_SIZE) != 0;
            depth = packed ? (floating ? GL_DEPTH32F_STENCIL8 : GL_DEPTH24_STENCIL8)
                    : floating ? GL_DEPTH_COMPONENT32F : bits <= 16 ? GL_DEPTH_COMPONENT16
                    : bits <= 24 ? GL_DEPTH_COMPONENT24 : GL_DEPTH_COMPONENT32;
        }
        if (attachment(stencilAttachment, GL_FRAMEBUFFER_ATTACHMENT_OBJECT_TYPE) != GL_NONE
                && depth != GL_DEPTH24_STENCIL8 && depth != GL_DEPTH32F_STENCIL8) stencil = GL_STENCIL_INDEX8;
        boolean copyDepth = depth != 0;
        if (!copyDepth) depth = GL_DEPTH_COMPONENT24;
        return new Layout(width, height, color, depth, stencil, glGetInteger(GL_SAMPLES), copyDepth);
    }

    private static int defaultAttachment(int draw) {
        if (GL.getCapabilities().glDrawBuffer == 0) return GL_BACK;
        return switch (draw) {
            case GL_BACK, GL_BACK_LEFT -> GL_BACK_LEFT;
            case GL_FRONT, GL_FRONT_LEFT -> GL_FRONT_LEFT;
            default -> draw;
        };
    }

    private static int attachment(int point, int parameter) {
        return glGetFramebufferAttachmentParameteri(GL_DRAW_FRAMEBUFFER, point, parameter);
    }

    private void ensureLayout(Layout requested) {
        if (requested.equals(layout)) return;
        deleteTargets();
        layout = requested;
        try {
            glActiveTexture(GL_TEXTURE0);
            glBindBuffer(GL_PIXEL_UNPACK_BUFFER, 0);
            texture = glGenTextures();
            glBindTexture(GL_TEXTURE_2D, texture);
            glTexImage2D(GL_TEXTURE_2D, 0, layout.color, layout.width, layout.height, 0, GL_RGBA, GL_UNSIGNED_BYTE, 0L);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
            resolvedFramebuffer = glGenFramebuffers();
            glBindFramebuffer(GL_FRAMEBUFFER, resolvedFramebuffer);
            glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, texture, 0);
            requireComplete();
            if (layout.samples > 0) {
                // Match the source sample count for the depth/stencil copy, resolve only after drawing.
                framebuffer = glGenFramebuffers();
                glBindFramebuffer(GL_FRAMEBUFFER, framebuffer);
                colorBuffer = renderbuffer(layout.color);
                glFramebufferRenderbuffer(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_RENDERBUFFER, colorBuffer);
            } else framebuffer = resolvedFramebuffer;
            if (layout.depth != 0) {
                depthBuffer = renderbuffer(layout.depth);
                int point = packedDepth() ? GL_DEPTH_STENCIL_ATTACHMENT : GL_DEPTH_ATTACHMENT;
                glFramebufferRenderbuffer(GL_FRAMEBUFFER, point, GL_RENDERBUFFER, depthBuffer);
            }
            if (layout.stencil != 0) {
                stencilBuffer = renderbuffer(layout.stencil);
                glFramebufferRenderbuffer(GL_FRAMEBUFFER, GL_STENCIL_ATTACHMENT, GL_RENDERBUFFER, stencilBuffer);
            }
            requireComplete();
            // Both scene copies have identical color formats and sample counts. The untouched
            // copy is the comparison baseline; it never receives item geometry or scene depth.
            beforeTexture = glGenTextures();
            glBindTexture(GL_TEXTURE_2D, beforeTexture);
            glTexImage2D(GL_TEXTURE_2D, 0, layout.color, layout.width, layout.height, 0, GL_RGBA, GL_UNSIGNED_BYTE, 0L);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
            beforeResolvedFramebuffer = glGenFramebuffers();
            glBindFramebuffer(GL_FRAMEBUFFER, beforeResolvedFramebuffer);
            glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, beforeTexture, 0);
            requireComplete();
            if (layout.samples > 0) {
                beforeFramebuffer = glGenFramebuffers();
                glBindFramebuffer(GL_FRAMEBUFFER, beforeFramebuffer);
                beforeColorBuffer = renderbuffer(layout.color);
                glFramebufferRenderbuffer(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_RENDERBUFFER, beforeColorBuffer);
                requireComplete();
            } else beforeFramebuffer = beforeResolvedFramebuffer;
            if (program == 0) {
                program = createProgram();
                vertexArray = glGenVertexArrays();
            }
        } catch (RuntimeException | Error failure) {
            deleteTargets();
            throw failure;
        }
    }

    private boolean packedDepth() { return layout.depth == GL_DEPTH24_STENCIL8 || layout.depth == GL_DEPTH32F_STENCIL8; }

    private int renderbuffer(int format) {
        int buffer = glGenRenderbuffers();
        glBindRenderbuffer(GL_RENDERBUFFER, buffer);
        if (layout.samples > 0) glRenderbufferStorageMultisample(GL_RENDERBUFFER, layout.samples, format, layout.width, layout.height);
        else glRenderbufferStorage(GL_RENDERBUFFER, format, layout.width, layout.height);
        return buffer;
    }

    private static void requireComplete() {
        int status = glCheckFramebufferStatus(GL_FRAMEBUFFER);
        if (status != GL_FRAMEBUFFER_COMPLETE) throw new IllegalStateException("Held-item fade framebuffer incomplete: " + status);
    }

    private void copyScene(int source, int[] viewport, Runnable copiedSceneTransform) {
        glBindFramebuffer(GL_READ_FRAMEBUFFER, source);
        int previousRead = glGetInteger(GL_READ_BUFFER);
        try {
            // ensureLayout changed the draw framebuffer; query the source's draw buffer explicitly.
            glBindFramebuffer(GL_DRAW_FRAMEBUFFER, source);
            int sourceColor = glGetInteger(GL_DRAW_BUFFER0);
            glReadBuffer(sourceColor);
            glDisable(GL_SCISSOR_TEST);
            // Use exactly the same source, rectangle, format, samples, state and color-only
            // operation twice. Comparing against the original eye texture would confuse a
            // copy/encoding conversion with item coverage on GLES translation layers.
            copyColor(beforeFramebuffer, viewport);
            copyColor(framebuffer, viewport);
            if (copiedSceneTransform != null) {
                transformCopy(beforeFramebuffer, copiedSceneTransform);
                transformCopy(framebuffer, copiedSceneTransform);
            }
            // Depth/stencil are independent of the common color conversion path.
            glBindFramebuffer(GL_READ_FRAMEBUFFER, source);
            glBindFramebuffer(GL_DRAW_FRAMEBUFFER, framebuffer);
            int mask = 0;
            if (layout.copyDepth) mask |= GL_DEPTH_BUFFER_BIT;
            if (layout.stencil != 0 || packedDepth()) mask |= GL_STENCIL_BUFFER_BIT;
            if (!layout.copyDepth) {
                glDepthMask(true);
                VrGlCompat.clearDepth(1);
                glClear(GL_DEPTH_BUFFER_BIT);
            }
            if (mask != 0) glBlitFramebuffer(viewport[0], viewport[1], viewport[0] + viewport[2], viewport[1] + viewport[3],
                    0, 0, layout.width, layout.height, mask, GL_NEAREST);
        } finally {
            glBindFramebuffer(GL_READ_FRAMEBUFFER, source);
            glReadBuffer(previousRead);
        }
    }

    private void copyColor(int destination, int[] viewport) {
        glBindFramebuffer(GL_DRAW_FRAMEBUFFER, destination);
        glBlitFramebuffer(viewport[0], viewport[1], viewport[0] + viewport[2], viewport[1] + viewport[3],
                0, 0, layout.width, layout.height, GL_COLOR_BUFFER_BIT, GL_NEAREST);
    }

    private void transformCopy(int destination, Runnable transform) {
        try (NanoVgGlState ignored = new NanoVgGlState()) {
            glBindFramebuffer(GL_DRAW_FRAMEBUFFER, destination);
            glViewport(0, 0, layout.width, layout.height);
            glDisable(GL_SCISSOR_TEST);
            glColorMask(true, true, true, true);
            transform.run();
        }
    }

    private void resolveColor(int multisample, int resolved) {
        glBindFramebuffer(GL_READ_FRAMEBUFFER, multisample);
        glBindFramebuffer(GL_DRAW_FRAMEBUFFER, resolved);
        glBlitFramebuffer(0, 0, layout.width, layout.height, 0, 0, layout.width, layout.height, GL_COLOR_BUFFER_BIT, GL_NEAREST);
    }

    private void composite(int source, int[] viewport, int[] scissor, boolean clipped, boolean[] mask, float alpha) {
        float[] blendColor = new float[4];
        glGetFloatv(GL_BLEND_COLOR, blendColor);
        glBindFramebuffer(GL_DRAW_FRAMEBUFFER, source);
        int[] drawBuffers = new int[source == 0 ? 1 : glGetInteger(GL_MAX_DRAW_BUFFERS)];
        for (int i = 0; i < drawBuffers.length; i++) drawBuffers[i] = glGetInteger(GL_DRAW_BUFFER0 + i);
        int activeTexture = glGetInteger(GL_ACTIVE_TEXTURE);
        glActiveTexture(GL_TEXTURE1);
        int previousTexture1 = glGetInteger(GL_TEXTURE_BINDING_2D), previousSampler1 = glGetInteger(GL_SAMPLER_BINDING);
        glActiveTexture(activeTexture);
        try {
            glDisable(GL_SCISSOR_TEST);
            if (layout.samples > 0) {
                resolveColor(beforeFramebuffer, beforeResolvedFramebuffer);
                resolveColor(framebuffer, resolvedFramebuffer);
            }
            glBindFramebuffer(GL_DRAW_FRAMEBUFFER, source);
            // A fullscreen shader has only location 0; never overwrite other Iris MRT attachments.
            selectDrawBuffers(new int[]{drawBuffers[0]});
            glViewport(viewport[0], viewport[1], viewport[2], viewport[3]);
            if (clipped) {
                glScissor(scissor[0], scissor[1], scissor[2], scissor[3]);
                glEnable(GL_SCISSOR_TEST);
            }
            glDisable(GL_DEPTH_TEST);
            glDepthMask(false);
            glDisable(GL_STENCIL_TEST);
            glDisable(GL_CULL_FACE);
            glColorMask(mask[0], mask[1], mask[2], mask[3]);
            glEnable(GL_BLEND);
            glBlendEquationSeparate(GL_FUNC_ADD, GL_FUNC_ADD);
            glBlendColor(0, 0, 0, alpha);
            glBlendFuncSeparate(GL_CONSTANT_ALPHA, GL_ONE_MINUS_CONSTANT_ALPHA, GL_CONSTANT_ALPHA, GL_ONE_MINUS_CONSTANT_ALPHA);
            glUseProgram(program);
            glActiveTexture(GL_TEXTURE0);
            glBindSampler(0, 0);
            glBindTexture(GL_TEXTURE_2D, texture);
            glUniform1i(glGetUniformLocation(program, "image"), 0);
            glActiveTexture(GL_TEXTURE1);
            glBindSampler(1, 0);
            glBindTexture(GL_TEXTURE_2D, beforeTexture);
            glUniform1i(glGetUniformLocation(program, "baseline"), 1);
            glUniform2i(glGetUniformLocation(program, "viewportOrigin"), viewport[0], viewport[1]);
            glUniform1i(glGetUniformLocation(program, "restoreEncoded"),
                    layout.color == GL_SRGB8_ALPHA8 && !NanoVgGlState.framebufferSrgbEnabled() ? 1 : 0);
            glBindVertexArray(vertexArray);
            glDrawArrays(GL_TRIANGLES, 0, 3);
            // The temporary depth is for item self-occlusion only. Keep scene depth unchanged.
        } finally {
            glActiveTexture(GL_TEXTURE1);
            glBindTexture(GL_TEXTURE_2D, previousTexture1);
            glBindSampler(1, previousSampler1);
            glActiveTexture(activeTexture);
            glBindFramebuffer(GL_DRAW_FRAMEBUFFER, source);
            selectDrawBuffers(drawBuffers);
            glBlendColor(blendColor[0], blendColor[1], blendColor[2], blendColor[3]);
        }
    }

    private static void selectDrawBuffers(int[] buffers) {
        if (buffers.length == 1 && GL.getCapabilities().glDrawBuffer != 0) glDrawBuffer(buffers[0]);
        else glDrawBuffers(buffers);
    }

    private static int createProgram() {
        int vertex = 0, fragment = 0, result = 0;
        try {
            vertex = compile(GL_VERTEX_SHADER, """
                    #version 330 core
                    out vec2 uv;
                    void main() {
                        vec2 p = vec2((gl_VertexID << 1) & 2, gl_VertexID & 2);
                        uv = p;
                        gl_Position = vec4(p * 2.0 - 1.0, 0.0, 1.0);
                    }
                    """);
            fragment = compile(GL_FRAGMENT_SHADER, """
                    #version 330 core
                    uniform sampler2D image;
                    uniform sampler2D baseline;
                    uniform ivec2 viewportOrigin;
                    uniform bool restoreEncoded;
                    in vec2 uv;
                    out vec4 color;
                    void main() {
                        ivec2 pixel = ivec2(gl_FragCoord.xy) - viewportOrigin;
                        vec4 before = texelFetch(baseline, pixel, 0);
                        vec4 after = texelFetch(image, pixel, 0);
                        // Do not write unchanged scene pixels at all. This comparison precedes
                        // every output conversion, so shared copy/resolve errors cannot darken
                        // the uncovered background or cutout holes during the fade.
                        if (any(isnan(before)) || any(isinf(before)) ||
                            any(isnan(after)) || any(isinf(after)) || all(equal(before, after))) discard;
                        color = after;
                        if (restoreEncoded) {
                            vec3 low = color.rgb * 12.92;
                            vec3 high = 1.055 * pow(max(color.rgb, vec3(0)), vec3(1.0 / 2.4)) - 0.055;
                            color.rgb = mix(high, low, lessThanEqual(color.rgb, vec3(0.0031308)));
                        }
                    }
                    """);
            result = glCreateProgram();
            glAttachShader(result, vertex);
            glAttachShader(result, fragment);
            glLinkProgram(result);
            if (glGetProgrami(result, GL_LINK_STATUS) == GL_FALSE)
                throw new IllegalStateException("Held-item compositor link: " + glGetProgramInfoLog(result));
            return result;
        } catch (RuntimeException | Error failure) {
            if (result != 0) glDeleteProgram(result);
            throw failure;
        } finally {
            if (vertex != 0) glDeleteShader(vertex);
            if (fragment != 0) glDeleteShader(fragment);
        }
    }

    private static int compile(int type, String text) {
        int shader = glCreateShader(type);
        glShaderSource(shader, text);
        glCompileShader(shader);
        if (glGetShaderi(shader, GL_COMPILE_STATUS) == GL_FALSE) {
            String error = glGetShaderInfoLog(shader);
            glDeleteShader(shader);
            throw new IllegalStateException("Held-item compositor compile: " + error);
        }
        return shader;
    }

    private void deleteTargets() {
        if (beforeFramebuffer != 0 && beforeFramebuffer != beforeResolvedFramebuffer) glDeleteFramebuffers(beforeFramebuffer);
        if (beforeResolvedFramebuffer != 0) glDeleteFramebuffers(beforeResolvedFramebuffer);
        if (beforeTexture != 0) glDeleteTextures(beforeTexture);
        if (beforeColorBuffer != 0) glDeleteRenderbuffers(beforeColorBuffer);
        if (framebuffer != 0 && framebuffer != resolvedFramebuffer) glDeleteFramebuffers(framebuffer);
        if (resolvedFramebuffer != 0) glDeleteFramebuffers(resolvedFramebuffer);
        if (texture != 0) glDeleteTextures(texture);
        if (colorBuffer != 0) glDeleteRenderbuffers(colorBuffer);
        if (depthBuffer != 0) glDeleteRenderbuffers(depthBuffer);
        if (stencilBuffer != 0) glDeleteRenderbuffers(stencilBuffer);
        framebuffer = resolvedFramebuffer = texture = colorBuffer = depthBuffer = stencilBuffer = 0;
        beforeFramebuffer = beforeResolvedFramebuffer = beforeTexture = beforeColorBuffer = 0;
        layout = null;
    }

    static void release() {
        if (CACHE.isEmpty()) return;
        GLCapabilities current;
        try { current = GL.getCapabilities(); }
        catch (IllegalStateException missingContext) { CACHE.clear(); cacheContext = null; return; }
        if (cacheContext == current) {
            try (NanoVgGlState ignored = new NanoVgGlState()) {
                for (HeldItemFadeTarget target : CACHE) target.delete();
            }
        }
        CACHE.clear();
        cacheContext = null;
    }

    private void delete() {
        deleteTargets();
        if (program != 0) glDeleteProgram(program);
        if (vertexArray != 0) glDeleteVertexArrays(vertexArray);
        program = vertexArray = 0;
    }

    /** The item shader changes actual texture bindings as well as RenderSystem's sampler IDs. */
    private static final class DrawBindings implements AutoCloseable {
        private final int active = glGetInteger(GL_ACTIVE_TEXTURE);
        private final int[] textures = new int[12];
        private final boolean[] mask = new boolean[4];
        DrawBindings() {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                var bytes = stack.malloc(4);
                glGetBooleanv(GL_COLOR_WRITEMASK, bytes);
                for (int i = 0; i < 4; i++) mask[i] = bytes.get(i) != 0;
            }
            for (int i = 0; i < textures.length; i++) {
                RenderSystem.activeTexture(GL_TEXTURE0 + i);
                textures[i] = glGetInteger(GL_TEXTURE_BINDING_2D);
            }
            RenderSystem.activeTexture(active);
        }
        @Override public void close() {
            for (int i = 0; i < textures.length; i++) {
                RenderSystem.activeTexture(GL_TEXTURE0 + i);
                GlStateManager._bindTexture(textures[i]);
            }
            RenderSystem.activeTexture(active);
            RenderSystem.colorMask(mask[0], mask[1], mask[2], mask[3]);
        }
    }
}
