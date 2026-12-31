package com.shiroha.mmdskin.renderer.runtime.model.shared;

import static org.lwjgl.opengl.GL33C.*;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL40C;
import org.lwjgl.opengl.ARBDrawBuffersBlend;

/** Raw GL scope: restores actual state without changing Minecraft's cached state. */
public final class VrmGlState implements AutoCloseable {
    private final int program = glGetInteger(GL_CURRENT_PROGRAM);
    private final int vao = glGetInteger(GL_VERTEX_ARRAY_BINDING);
    private final int arrayBuffer = glGetInteger(GL_ARRAY_BUFFER_BINDING);
    private final int activeTexture = glGetInteger(GL_ACTIVE_TEXTURE);
    private final int[] textures, samplers;
    private final boolean blend = glIsEnabled(GL_BLEND), cull = glIsEnabled(GL_CULL_FACE);
    private final boolean depth = glIsEnabled(GL_DEPTH_TEST), depthMask = glGetBoolean(GL_DEPTH_WRITEMASK);
    private final int cullFace = glGetInteger(GL_CULL_FACE_MODE);
    private final int srcRgb = glGetInteger(GL_BLEND_SRC_RGB), dstRgb = glGetInteger(GL_BLEND_DST_RGB);
    private final int srcAlpha = glGetInteger(GL_BLEND_SRC_ALPHA), dstAlpha = glGetInteger(GL_BLEND_DST_ALPHA);
    private final int eqRgb = glGetInteger(GL_BLEND_EQUATION_RGB), eqAlpha = glGetInteger(GL_BLEND_EQUATION_ALPHA);
    private final int drawFbo = glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING);
    private final int readFbo = glGetInteger(GL_READ_FRAMEBUFFER_BINDING);
    private final int[] viewport = new int[4];
    private final boolean scissor = glIsEnabled(GL_SCISSOR_TEST);
    private final int depthFunc = glGetInteger(GL_DEPTH_FUNC);
    private final boolean polygonOffset = glIsEnabled(GL_POLYGON_OFFSET_FILL);
    private final float polygonFactor = glGetFloat(GL_POLYGON_OFFSET_FACTOR);
    private final float polygonUnits = glGetFloat(GL_POLYGON_OFFSET_UNITS);
    private final int frontFace = glGetInteger(GL_FRONT_FACE);
    private final boolean srgb = glIsEnabled(GL_FRAMEBUFFER_SRGB);
    private final boolean independentBlend = GL.getCapabilities().OpenGL40 || GL.getCapabilities().GL_ARB_draw_buffers_blend;
    private final int[] drawBuffers = new int[glGetInteger(GL_MAX_DRAW_BUFFERS)];
    private final boolean[] blendEnabled = new boolean[drawBuffers.length];
    private final boolean[][] masks = new boolean[drawBuffers.length][4];
    private final boolean[] globalMask = new boolean[4];
    private final int[][] blendParameters = new int[drawBuffers.length][6];

    public VrmGlState() {
        this(11);
    }

    /** Include any additional texture units the enclosing render pass will bind. */
    public VrmGlState(int textureUnitCount) {
        textures = new int[textureUnitCount];
        samplers = new int[textureUnitCount];
        glGetIntegerv(GL_VIEWPORT, viewport);
        try (var stack = org.lwjgl.system.MemoryStack.stackPush()) {
            var mask = stack.malloc(4);
            glGetBooleanv(GL_COLOR_WRITEMASK, mask);
            for (int c = 0; c < 4; c++) globalMask[c] = mask.get(c) != 0;
            int[] parameters = {GL_BLEND_SRC_RGB, GL_BLEND_DST_RGB, GL_BLEND_SRC_ALPHA,
                    GL_BLEND_DST_ALPHA, GL_BLEND_EQUATION_RGB, GL_BLEND_EQUATION_ALPHA};
            for (int i = 0; i < drawBuffers.length; i++) {
                drawBuffers[i] = glGetInteger(GL_DRAW_BUFFER0 + i);
                blendEnabled[i] = glIsEnabledi(GL_BLEND, i);
                glGetBooleani_v(GL_COLOR_WRITEMASK, i, mask);
                for (int c = 0; c < 4; c++) masks[i][c] = mask.get(c) != 0;
                if (independentBlend) {
                    for (int p = 0; p < parameters.length; p++)
                        blendParameters[i][p] = glGetIntegeri(parameters[p], i);
                }
            }
        }
        for (int i = 0; i < textures.length; i++) {
            glActiveTexture(GL_TEXTURE0 + i);
            textures[i] = glGetInteger(GL_TEXTURE_BINDING_2D);
            samplers[i] = glGetInteger(GL_SAMPLER_BINDING);
        }
        glActiveTexture(activeTexture);
    }

    public boolean framebufferSrgb() { return srgb; }

    @Override public void close() {
        glBindFramebuffer(GL_DRAW_FRAMEBUFFER, drawFbo);
        glBindFramebuffer(GL_READ_FRAMEBUFFER, readFbo);
        if (drawFbo == 0) glDrawBuffer(drawBuffers[0]);
        else glDrawBuffers(drawBuffers);
        glViewport(viewport[0], viewport[1], viewport[2], viewport[3]);
        enabled(GL_SCISSOR_TEST, scissor);
        enabled(GL_FRAMEBUFFER_SRGB, srgb);
        glDepthFunc(depthFunc);
        enabled(GL_POLYGON_OFFSET_FILL, polygonOffset);
        glPolygonOffset(polygonFactor, polygonUnits);
        glFrontFace(frontFace);
        glUseProgram(program);
        glBindVertexArray(vao);
        glBindBuffer(GL_ARRAY_BUFFER, arrayBuffer);
        for (int i = 0; i < textures.length; i++) {
            glActiveTexture(GL_TEXTURE0 + i);
            glBindTexture(GL_TEXTURE_2D, textures[i]);
            glBindSampler(i, samplers[i]);
        }
        glActiveTexture(activeTexture);
        enabled(GL_BLEND, blend);
        enabled(GL_CULL_FACE, cull);
        enabled(GL_DEPTH_TEST, depth);
        glDepthMask(depthMask);
        glCullFace(cullFace);
        glBlendFuncSeparate(srcRgb, dstRgb, srcAlpha, dstAlpha);
        glBlendEquationSeparate(eqRgb, eqAlpha);
        // Some drivers retain a non-indexed query mirror separately from mask 0.
        // Restore that first, then retain every attachment's independent mask.
        glColorMask(globalMask[0], globalMask[1], globalMask[2], globalMask[3]);
        for (int i = 0; i < drawBuffers.length; i++) {
            if (blendEnabled[i]) glEnablei(GL_BLEND, i); else glDisablei(GL_BLEND, i);
            glColorMaski(i, masks[i][0], masks[i][1], masks[i][2], masks[i][3]);
            if (independentBlend) {
                int[] b = blendParameters[i];
                if (GL.getCapabilities().OpenGL40) {
                    GL40C.glBlendFuncSeparatei(i, b[0], b[1], b[2], b[3]);
                    GL40C.glBlendEquationSeparatei(i, b[4], b[5]);
                } else {
                    ARBDrawBuffersBlend.glBlendFuncSeparateiARB(i, b[0], b[1], b[2], b[3]);
                    ARBDrawBuffersBlend.glBlendEquationSeparateiARB(i, b[4], b[5]);
                }
            }
        }
    }

    static void enabled(int capability, boolean enabled) {
        if (enabled) glEnable(capability); else glDisable(capability);
    }
}
