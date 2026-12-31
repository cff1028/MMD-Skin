package com.shiroha.mmdskin.renderer.runtime.model.shared;

import com.shiroha.mmdskin.renderer.compat.IrisMaterialPass;
import com.shiroha.mmdskin.renderer.pipeline.shader.ToonRenderHelper;
import com.shiroha.mmdskin.renderer.pipeline.shader.ToonShaderCpu;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.lwjgl.system.MemoryStack;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

import static org.lwjgl.opengl.GL33C.*;

/** Snapshot ordinary Toon draw parameters; geometry buffers remain owned by the model until flush. */
public final class IrisToonRenderer implements AutoCloseable {
    private final int vao = glGenVertexArrays();
    private boolean closed;

    public void submit(ToonShaderCpu shader, ByteBuffer submeshes, int count, int elementSize, int indexType,
                       int indices, int positions, int normals, int uv, MMDMaterial[] materials, int missingTexture,
                       Matrix4f projection, Matrix4f modelView, float intensity, Vector3f direction,
                       SubMeshDrawHelper.AlphaResolver opacity) {
        List<Part> parts = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            int at = i * 20;
            int id = submeshes.getInt(at);
            if (id < 0 || id >= materials.length || submeshes.get(at + 16) == 0) continue;
            float alpha = opacity.resolve(id, submeshes.getFloat(at + 12));
            if (alpha < .001f) continue;
            MMDMaterial material = materials[id];
            int texture = material == null || material.tex == 0 ? missingTexture : material.tex;
            parts.add(new Part(submeshes.getInt(at + 8), (long) submeshes.getInt(at + 4) * elementSize,
                    texture, submeshes.get(at + 17) != 0, material != null && material.isFacialFeature(), alpha));
        }
        Matrix4f proj = new Matrix4f(projection), view = new Matrix4f(modelView);
        Vector3f light = new Vector3f(direction);
        boolean outline = ToonRenderHelper.isOutlineEnabled();
        IrisMaterialPass.submit(view.m32(), () -> {
            if (closed || !shader.isInitialized()) return;
            try (VrmGlState state = new VrmGlState(); MemoryStack stack = MemoryStack.stackPush()) {
                glDrawBuffer(glGetInteger(GL_DRAW_BUFFER0));
                glColorMask(true, true, true, IrisMaterialPass.writesAlpha());
                glBindVertexArray(vao);
                attribute(0, positions, 3);
                attribute(1, normals, 3);
                attribute(2, uv, 2);
                glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, indices);
                glActiveTexture(GL_TEXTURE0);
                glBindSampler(0, 0);
                glEnable(GL_DEPTH_TEST);
                glDepthFunc(GL_LEQUAL);
                glDepthMask(IrisMaterialPass.writesSurfaceData());
                VrmGlState.enabled(GL_BLEND, !IrisMaterialPass.isBaseReference());
                glBlendEquationSeparate(GL_FUNC_ADD, GL_FUNC_ADD);
                glBlendFuncSeparate(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA, GL_ONE, GL_ONE_MINUS_SRC_ALPHA);
                var p = IrisMaterialPass.projection(proj, stack.mallocFloat(16));
                var v = view.get(stack.mallocFloat(16));
                shader.useMain();
                shader.setProjectionMatrix(p);
                shader.setModelViewMatrix(v);
                ToonRenderHelper.setupToonUniforms(shader, intensity, light);
                for (Part part : parts) {
                    if (IrisMaterialPass.isBaseReference() && part.opacity < 1.0f) continue;
                    VrmGlState.enabled(GL_CULL_FACE, !part.twoSided);
                    glCullFace(GL_BACK);
                    glBindTexture(GL_TEXTURE_2D, part.texture);
                    glDrawElements(GL_TRIANGLES, part.count, indexType, part.offset);
                }
                if (outline && !IrisMaterialPass.isBaseReference()) {
                    shader.useOutline();
                    shader.setOutlineProjectionMatrix(p);
                    shader.setOutlineModelViewMatrix(v);
                    ToonRenderHelper.setupOutlineUniforms(shader);
                    glDepthMask(false);
                    glEnable(GL_CULL_FACE);
                    glCullFace(GL_FRONT);
                    for (Part part : parts) {
                        if (part.facial) continue;
                        glBindTexture(GL_TEXTURE_2D, part.texture);
                        glDrawElements(GL_TRIANGLES, part.count, indexType, part.offset);
                    }
                }
            }
        });
    }

    private record Part(int count, long offset, int texture, boolean twoSided, boolean facial, float opacity) {}

    private static void attribute(int slot, int buffer, int components) {
        glBindBuffer(GL_ARRAY_BUFFER, buffer);
        glEnableVertexAttribArray(slot);
        glVertexAttribPointer(slot, components, GL_FLOAT, false, 0, 0);
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        glDeleteVertexArrays(vao);
    }
}
