package com.shiroha.mmdskin.ui.spatial.render;

import org.apache.logging.log4j.LogManager;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GLCapabilities;
import org.lwjgl.system.MemoryStack;
import java.util.function.IntSupplier;
import static org.lwjgl.opengl.GL33C.*;

/** Optional state is probed once per GL capabilities object, not inferred from the OS/version. */
record NanoVgGlFeatures(boolean polygonMode, boolean unpackBytes, boolean framebufferSrgb,
                        boolean logicOp, int clipDistances, boolean indexedMasks,
                        boolean indexedBlend, boolean arbBlend) {
    private static final ThreadLocal<Context> LAST = new ThreadLocal<>();
    private record Context(GLCapabilities capabilities, NanoVgGlFeatures features) {}

    static NanoVgGlFeatures current() {
        GLCapabilities gl = GL.getCapabilities();
        Context last = LAST.get();
        if (last != null && last.capabilities == gl) return last.features;
        // Isolate probe errors from pre-existing errors, and report those rather than hiding them.
        for (int i = 0, error; i < 16 && (error = glGetError()) != GL_NO_ERROR; i++)
            LogManager.getLogger().debug("[MMD UI] GL error before capability probe: {}", error);
        boolean polygon = gl.glPolygonMode != 0 && probe(() -> {
            glGetIntegerv(GL_POLYGON_MODE, new int[2]);
            return 0;
        });
        boolean unpack = probe(() -> glGetInteger(GL_UNPACK_SWAP_BYTES)) &&
                probe(() -> glGetInteger(GL_UNPACK_LSB_FIRST));
        boolean srgb = probe(() -> glIsEnabled(GL_FRAMEBUFFER_SRGB) ? 1 : 0);
        boolean logic = gl.glLogicOp != 0 && probe(() -> glIsEnabled(GL_COLOR_LOGIC_OP) ? 1 : 0);
        int[] clips = {0};
        if (!probe(() -> clips[0] = glGetInteger(GL_MAX_CLIP_DISTANCES))) clips[0] = 0;
        boolean masks = gl.glIsEnabledi != 0 && gl.glGetBooleani_v != 0 &&
                gl.glEnablei != 0 && gl.glDisablei != 0 && gl.glColorMaski != 0 &&
                probe(() -> glIsEnabledi(GL_BLEND, 0) ? 1 : 0) && probe(() -> {
                    try (MemoryStack stack = MemoryStack.stackPush()) {
                        glGetBooleani_v(GL_COLOR_WRITEMASK, 0, stack.malloc(4));
                        return 0;
                    }
                });
        boolean coreBlend = gl.glBlendFuncSeparatei != 0 && gl.glBlendEquationSeparatei != 0;
        boolean arbBlend = !coreBlend && gl.glBlendFuncSeparateiARB != 0 && gl.glBlendEquationSeparateiARB != 0;
        boolean blend = masks && (coreBlend || arbBlend) && probe(() -> glGetIntegeri(GL_BLEND_SRC_RGB, 0));
        NanoVgGlFeatures result = new NanoVgGlFeatures(polygon, unpack, srgb, logic,
                Math.max(0, Math.min(clips[0], 32)), masks, blend, blend && arbBlend);
        LAST.set(new Context(gl, result));
        LogManager.getLogger().info("[MMD UI] Renderer optional state: {}", result);
        return result;
    }

    private static boolean probe(IntSupplier query) {
        query.getAsInt();
        boolean supported = true;
        for (int i = 0, error; i < 16 && (error = glGetError()) != GL_NO_ERROR; i++) supported = false;
        return supported;
    }

    boolean enableState(int capability) {
        return capability != GL_FRAMEBUFFER_SRGB && capability != GL_COLOR_LOGIC_OP ||
                capability == GL_FRAMEBUFFER_SRGB && framebufferSrgb || capability == GL_COLOR_LOGIC_OP && logicOp;
    }
}
