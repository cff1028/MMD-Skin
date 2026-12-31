package com.shiroha.mmdskin.renderer.runtime.model.shared;

import org.joml.Matrix4f;
import org.lwjgl.system.MemoryStack;

import static org.lwjgl.opengl.GL33C.*;

/** Shared menu material pipeline. Some GL drivers defer code generation until the first draw. */
public final class VrmPreviewPipeline implements AutoCloseable {
    final VrmMaterialShader shader = new VrmMaterialShader(true);
    private int colorPlaceholder, dataPlaceholder;

    int placeholder(int slot) {
        return VrmModelRenderer.isSrgbSlot(slot) ? colorPlaceholder : dataPlaceholder;
    }

    public boolean warm() {
        if (!shader.init()) return false;
        try (var state = new VrmGlState(); var stack = MemoryStack.stackPush()) {
            int renderbuffer = glGetInteger(GL_RENDERBUFFER_BINDING);
            int unpack = glGetInteger(GL_PIXEL_UNPACK_BUFFER_BINDING);
            boolean stencil = glIsEnabled(GL_STENCIL_TEST), discard = glIsEnabled(GL_RASTERIZER_DISCARD);
            int framebuffer = glGenFramebuffers(), color = glGenRenderbuffers(), depth = glGenRenderbuffers();
            int vao = glGenVertexArrays(), buffer = glGenBuffers();
            try {
                glBindBuffer(GL_PIXEL_UNPACK_BUFFER, 0);
                glActiveTexture(GL_TEXTURE0);
                colorPlaceholder = placeholderTexture(GL_SRGB8_ALPHA8);
                dataPlaceholder = placeholderTexture(GL_RGBA8);
                for (int slot = 0; slot < VrmMaterial.TEXTURE_SLOTS.length; slot++) {
                    glActiveTexture(GL_TEXTURE0 + slot);
                    glBindTexture(GL_TEXTURE_2D, placeholder(slot));
                    glBindSampler(slot, 0);
                }
                glBindFramebuffer(GL_FRAMEBUFFER, framebuffer);
                attach(color, GL_RGBA8, GL_COLOR_ATTACHMENT0);
                attach(depth, GL_DEPTH_COMPONENT24, GL_DEPTH_ATTACHMENT);
                if (glCheckFramebufferStatus(GL_FRAMEBUFFER) != GL_FRAMEBUFFER_COMPLETE) return true;
                glViewport(0, 0, 4, 4);
                glDisable(GL_SCISSOR_TEST);
                glDisable(GL_STENCIL_TEST);
                glDisable(GL_RASTERIZER_DISCARD);
                glDisable(GL_FRAMEBUFFER_SRGB);
                glDisable(GL_CULL_FACE);
                glDisable(GL_POLYGON_OFFSET_FILL);
                glEnable(GL_DEPTH_TEST);
                glDepthMask(true);
                glColorMask(true, true, true, true);
                glBlendEquationSeparate(GL_FUNC_ADD, GL_FUNC_ADD);
                glBlendFuncSeparate(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA, GL_ONE, GL_ONE_MINUS_SRC_ALPHA);
                glBindVertexArray(vao);
                glBindBuffer(GL_ARRAY_BUFFER, buffer);
                glBufferData(GL_ARRAY_BUFFER, new float[] {
                        -1,-1,0, 1,-1,0, 0,1,0,   0,0,1, 0,0,1, 0,0,1,
                        0,0, 1,0, .5f,1,   1,1,1,1, 1,1,1,1, 1,1,1,1}, GL_STATIC_DRAW);
                int[] components = {3, 3, 2, 2, 4}, offsets = {0, 9, 18, 18, 24};
                for (int i = 0; i < components.length; i++) {
                    glEnableVertexAttribArray(i);
                    glVertexAttribPointer(i, components[i], GL_FLOAT, false, 0, (long) offsets[i] * Float.BYTES);
                }
                var identity = new Matrix4f().get(stack.mallocFloat(16));
                shader.use(identity, identity, 1, 0, 0, 1, 0);
                shader.apply(VrmMaterial.fromJson("{}"), 1, false, 0, 0, true);
                // The menu's independent target uses ordinary RGBA8 with opaque or blended depths.
                glDepthFunc(GL_LEQUAL);
                glClearBufferfv(GL_DEPTH, 0, stack.floats(1));
                glDisable(GL_BLEND);
                glDrawArrays(GL_TRIANGLES, 0, 3);
                glEnable(GL_BLEND);
                glDrawArrays(GL_TRIANGLES, 0, 3);
                glDepthMask(false);
                glDrawArrays(GL_TRIANGLES, 0, 3);
                glFlush();
                return true;
            } finally {
                VrmGlState.enabled(GL_STENCIL_TEST, stencil);
                VrmGlState.enabled(GL_RASTERIZER_DISCARD, discard);
                glBindBuffer(GL_PIXEL_UNPACK_BUFFER, unpack);
                glBindRenderbuffer(GL_RENDERBUFFER, renderbuffer);
                glDeleteBuffers(buffer);
                glDeleteVertexArrays(vao);
                glDeleteFramebuffers(framebuffer);
                glDeleteRenderbuffers(color);
                glDeleteRenderbuffers(depth);
            }
        }
    }

    private static int placeholderTexture(int format) {
        int id = glGenTextures();
        glBindTexture(GL_TEXTURE_2D, id);
        for (int level = 0; level < 3; level++)
            glTexImage2D(GL_TEXTURE_2D, level, format, 4 >> level, 4 >> level, 0, GL_RGBA, GL_UNSIGNED_BYTE, 0L);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAX_LEVEL, 2);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR_MIPMAP_NEAREST);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
        return id;
    }

    private static void attach(int buffer, int format, int attachment) {
        glBindRenderbuffer(GL_RENDERBUFFER, buffer);
        glRenderbufferStorage(GL_RENDERBUFFER, format, 4, 4);
        glFramebufferRenderbuffer(GL_FRAMEBUFFER, attachment, GL_RENDERBUFFER, buffer);
    }

    @Override public void close() {
        if (colorPlaceholder != 0) glDeleteTextures(colorPlaceholder);
        if (dataPlaceholder != 0) glDeleteTextures(dataPlaceholder);
        colorPlaceholder = dataPlaceholder = 0;
        shader.close();
    }
}
