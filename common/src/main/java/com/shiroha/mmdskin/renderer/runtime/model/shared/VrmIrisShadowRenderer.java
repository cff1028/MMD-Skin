package com.shiroha.mmdskin.renderer.runtime.model.shared;

import com.mojang.blaze3d.systems.RenderSystem;
import com.shiroha.mmdskin.NativeFunc;
import net.minecraft.client.renderer.CompiledShaderProgram;
import org.apache.logging.log4j.LogManager;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.lwjgl.system.MemoryStack;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.List;

import static org.lwjgl.opengl.GL33C.*;

/** Native Iris geometry bridge: pack-owned shadow distortion and entity G-buffer encodings. */
final class VrmIrisShadowRenderer implements AutoCloseable {
    private final VrmMaterialTextures textures;
    private final VrmShadowUv shadowUv = new VrmShadowUv();
    private final VrmIrisVertexColor vertexColor = new VrmIrisVertexColor();
    private int vao;
    private boolean warnedAlphaContract;

    VrmIrisShadowRenderer(VrmMaterialTextures textures) { this.textures = textures; }

    boolean drawBaseColor(NativeFunc nf, VrmMaterial[] materials, ByteBuffer submeshes, int submeshCount,
                          int elementSize, int indexType, int indices, int positions, int normals,
                          int uv0, int uv1, int colors, FloatBuffer projection, FloatBuffer modelView,
                          float animationTime, boolean features, SubMeshDrawHelper.AlphaResolver opacity,
                          int packedLight) {
        CompiledShaderProgram shader = RenderSystem.getShader();
        if (shader == null) return false;
        return drawBaseColor(access(shader), nf, materials, submeshes, submeshCount, elementSize,
                indexType, indices, positions, normals, uv0, uv1, colors, projection, modelView,
                animationTime, features, opacity, packedLight);
    }

    boolean draw(NativeFunc nf, VrmMaterial[] materials, ByteBuffer submeshes, int submeshCount,
                 int elementSize, int indexType, int indices, int positions, int normals,
                 int uv0, int uv1, int colors, FloatBuffer projection, FloatBuffer modelView,
                 float animationTime, boolean features, SubMeshDrawHelper.AlphaResolver opacity) {
        CompiledShaderProgram shader = RenderSystem.getShader();
        if (shader == null) return false;
        return draw(access(shader), nf, materials, submeshes, submeshCount, elementSize, indexType, indices,
                positions, normals, uv0, uv1, colors, projection, modelView, animationTime, features, opacity);
    }

    private static ProgramAccess access(CompiledShaderProgram shader) {
        return new ProgramAccess() {
            public int id() { return shader.getProgramId(); }
            public void apply() { shader.apply(); }
            public void clear() { shader.clear(); }
        };
    }

    interface ProgramAccess {
        int id();
        void apply();
        void clear();
    }

    boolean draw(ProgramAccess shader, NativeFunc nf, VrmMaterial[] materials, ByteBuffer submeshes,
                 int submeshCount, int elementSize, int indexType, int indices, int positions,
                 int normals, int uv0, int uv1, int colors, FloatBuffer projection, FloatBuffer modelView,
                 float animationTime, boolean features, SubMeshDrawHelper.AlphaResolver opacity) {
        return draw(shader, nf, materials, submeshes, submeshCount, elementSize, indexType, indices,
                positions, normals, uv0, uv1, colors, projection, modelView, animationTime, features,
                opacity, false, 0x00F000F0);
    }

    boolean drawBaseColor(ProgramAccess shader, NativeFunc nf, VrmMaterial[] materials, ByteBuffer submeshes,
                         int submeshCount, int elementSize, int indexType, int indices, int positions,
                         int normals, int uv0, int uv1, int colors, FloatBuffer projection, FloatBuffer modelView,
                         float animationTime, boolean features, SubMeshDrawHelper.AlphaResolver opacity,
                         int packedLight) {
        return draw(shader, nf, materials, submeshes, submeshCount, elementSize, indexType, indices,
                positions, normals, uv0, uv1, colors, projection, modelView, animationTime, features,
                opacity, true, packedLight);
    }

    private boolean draw(ProgramAccess shader, NativeFunc nf, VrmMaterial[] materials, ByteBuffer submeshes,
                         int submeshCount, int elementSize, int indexType, int indices, int positions,
                         int normals, int uv0, int uv1, int colors, FloatBuffer projection, FloatBuffer modelView,
                         float animationTime, boolean features, SubMeshDrawHelper.AlphaResolver opacity,
                         boolean basePass, int packedLight) {
        int program = shader.id();
        if (program == 0 || glGetProgrami(program, GL_LINK_STATUS) == GL_FALSE) return false;
        int position = attribute(program, "iris_Position", "Position");
        if (position < 0) return false;
        int normal = attribute(program, "iris_Normal", "Normal");
        int uv = attribute(program, "iris_UV0", "UV0");
        int color = attribute(program, "iris_Color", "Color");
        int light = attribute(program, "iris_UV2", "UV2");
        int overlay = attribute(program, "iris_UV1", "UV1");
        int alphaTest = glGetUniformLocation(program, "iris_currentAlphaTest");
        int texture0 = RenderSystem.getShaderTexture(0);
        try (VrmGlState ignored = new VrmGlState()) {
            Uniforms previousUniforms = new Uniforms(program);
            float[] previousColor = genericFloat(color);
            int[] previousLight = genericInt(light), previousOverlay = genericInt(overlay);
            if (vao == 0) vao = glGenVertexArrays();
            try {
                glBindBuffer(GL_ARRAY_BUFFER, positions);
                int vertices = glGetBufferParameteri(GL_ARRAY_BUFFER, GL_BUFFER_SIZE) / 12;
                Matrix4f view = new Matrix4f(modelView.duplicate().rewind());
                Matrix4f proj = new Matrix4f(projection.duplicate().rewind());
                for (int i = 0; i < submeshCount; i++) {
                    int at = i * 20, materialId = submeshes.getInt(at);
                    if (materialId < 0 || materialId >= materials.length || materials[materialId] == null
                            || submeshes.get(at + 16) == 0) continue;
                    VrmMaterial material = materials[materialId];
                    float visible = opacity.resolve(materialId, 1);
                    if (!(visible > 0) || basePass && (material.alphaMode == 2 || visible < 1)) continue;
                    int count = submeshes.getInt(at + 8);
                    if (count <= 0) continue;
                    // Opaque casters use white alpha, so their texture transforms need no GPU pass.
                    int mappedUv = !basePass && material.alphaMode == 0 ? uv0
                            : shadowUv.prepare(material, uv0, uv1, vertices, animationTime, features);
                    if (mappedUv == 0) return false;
                    boolean constantColor = material.kind.equals("mtoon") || !basePass && material.alphaMode == 0;
                    int mappedColor = color < 0 || constantColor ? colors
                            : vertexColor.prepare(material, colors, vertices);
                    if (color >= 0 && !constantColor && mappedColor == 0) return false;
                    int texture = basePass ? textures.irisBaseColor(nf, material) : textures.shadowBase(nf, material);
                    RenderSystem.setShaderTexture(0, texture);
                    shader.apply();
                    // Keep the pack's selected framebuffer and every MRT routing slot intact.
                    glUseProgram(program);
                    glBindVertexArray(vao);
                    array(position, positions, 3); array(normal, normals, 3); array(uv, mappedUv, 2);
                    if (color >= 0) {
                        if (constantColor) {
                            glDisableVertexAttribArray(color);
                            glVertexAttrib4f(color, material.baseColor[0], material.baseColor[1],
                                    material.baseColor[2], material.alphaMode == 0 ? 1 : material.baseColor[3]);
                        } else array(color, mappedColor, 4);
                    }
                    constantInt(light, packedLight & 0xffff, packedLight >>> 16); constantInt(overlay, 0, 0);
                    glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, indices);
                    try (MemoryStack parameters = MemoryStack.stackPush()) { matrices(program, proj, view, parameters); }
                    int tint = uniform(program, "iris_ColorModulator", "ColorModulator");
                    if (tint >= 0) {
                        if (color >= 0) glUniform4f(tint, 1, 1, 1, 1);
                        else glUniform4f(tint, material.baseColor[0], material.baseColor[1],
                                material.baseColor[2], material.alphaMode == 0 ? 1 : material.baseColor[3]);
                    }
                    if (alphaTest >= 0) glUniform1f(alphaTest, material.alphaMode == 1 ? material.alphaCutoff : 0);
                    else if (material.alphaMode == 1 && !warnedAlphaContract) {
                        warnedAlphaContract = true;
                        LogManager.getLogger().warn("Iris geometry shader does not expose iris_currentAlphaTest; its own alpha-discard rule is used for VRM cutouts");
                    }
                    glActiveTexture(GL_TEXTURE0);
                    glBindTexture(GL_TEXTURE_2D, texture);
                    glBindSampler(0, textures.shadowSampler(material));
                    glColorMask(basePass, basePass, basePass, basePass);
                    glDisable(GL_BLEND); glEnable(GL_DEPTH_TEST); glDepthMask(true);
                    if (basePass) glDepthFunc(GL_LEQUAL);
                    VrmGlState.enabled(GL_CULL_FACE, material.cullMode != 0);
                    glCullFace(material.cullMode == 1 ? GL_FRONT : GL_BACK);
                    // OPAQUE ignores texture alpha, but its RGB must reach the pack's transparent
                    // composition. Scope the swizzle on our owned texture; late VRM draws retain it.
                    boolean opaqueBase = basePass && material.alphaMode == 0;
                    int alphaSwizzle = opaqueBase ? glGetTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_SWIZZLE_A) : GL_ALPHA;
                    try {
                        if (opaqueBase) glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_SWIZZLE_A, GL_ONE);
                        glDrawElements(GL_TRIANGLES, count, indexType, (long) submeshes.getInt(at + 4) * elementSize);
                    } finally {
                        if (opaqueBase) glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_SWIZZLE_A, alphaSwizzle);
                    }
                }
                return true;
            } finally {
                // Let Iris unwind its managed blend/sampler state before restoring the caller.
                // Reapplying also restores its CPU-side uniform cache; raw uniforms below only
                // restore values we overrode without changing CompiledShaderProgram's buffers.
                try { shader.clear(); } finally {
                    RenderSystem.setShaderTexture(0, texture0);
                    shader.apply();
                    glUseProgram(program);
                    previousUniforms.restore();
                    if (previousColor != null) glVertexAttrib4fv(color, previousColor);
                    if (previousLight != null) glVertexAttribI4iv(light, previousLight);
                    if (previousOverlay != null) glVertexAttribI4iv(overlay, previousOverlay);
                }
            }
        }
    }

    private static int attribute(int program, String iris, String vanilla) {
        int at = glGetAttribLocation(program, iris);
        return at >= 0 ? at : glGetAttribLocation(program, vanilla);
    }
    private static int uniform(int program, String iris, String vanilla) {
        int at = glGetUniformLocation(program, iris);
        return at >= 0 ? at : glGetUniformLocation(program, vanilla);
    }
    private static void array(int location, int buffer, int width) {
        if (location < 0) return;
        glEnableVertexAttribArray(location); glBindBuffer(GL_ARRAY_BUFFER, buffer);
        glVertexAttribPointer(location, width, GL_FLOAT, false, 0, 0);
    }
    private static void constantInt(int location, int x, int y) {
        if (location < 0) return;
        glDisableVertexAttribArray(location); glVertexAttribI4i(location, x, y, 0, 1);
    }
    private static float[] genericFloat(int location) {
        if (location < 0) return null;
        float[] value = new float[4]; glGetVertexAttribfv(location, GL_CURRENT_VERTEX_ATTRIB, value); return value;
    }
    private static int[] genericInt(int location) {
        if (location < 0) return null;
        int[] value = new int[4]; glGetVertexAttribIiv(location, GL_CURRENT_VERTEX_ATTRIB, value); return value;
    }
    private static void matrices(int program, Matrix4f projection, Matrix4f view, MemoryStack stack) {
        matrix(program, "iris_ModelViewMat", "ModelViewMat", view, stack);
        matrix(program, "iris_ProjMat", "ProjMat", projection, stack);
        matrix(program, "iris_ModelViewMatInverse", "ModelViewMatInverse", new Matrix4f(view).invert(), stack);
        matrix(program, "iris_ProjMatInverse", "ProjMatInverse", new Matrix4f(projection).invert(), stack);
        int normal = uniform(program, "iris_NormalMat", "NormalMat");
        if (normal >= 0) glUniformMatrix3fv(normal, false, view.normal(new Matrix3f()).get(stack.mallocFloat(9)));
    }
    private static void matrix(int program, String iris, String vanilla, Matrix4f value, MemoryStack stack) {
        int at = uniform(program, iris, vanilla);
        if (at >= 0) glUniformMatrix4fv(at, false, value.get(stack.mallocFloat(16)));
    }

    private record SavedUniform(int location, int size, float[] value) {
        void restore() {
            switch (size) {
                case 16 -> glUniformMatrix4fv(location, false, value);
                case 9 -> glUniformMatrix3fv(location, false, value);
                case 4 -> glUniform4fv(location, value);
                default -> glUniform1f(location, value[0]);
            }
        }
    }
    private static final class Uniforms {
        private final List<SavedUniform> values = new ArrayList<>();
        Uniforms(int program) {
            capture(program, "iris_ModelViewMat", "ModelViewMat", 16);
            capture(program, "iris_ProjMat", "ProjMat", 16);
            capture(program, "iris_ModelViewMatInverse", "ModelViewMatInverse", 16);
            capture(program, "iris_ProjMatInverse", "ProjMatInverse", 16);
            capture(program, "iris_NormalMat", "NormalMat", 9);
            capture(program, "iris_ColorModulator", "ColorModulator", 4);
            capture(program, "iris_currentAlphaTest", "iris_currentAlphaTest", 1);
        }
        void capture(int program, String iris, String vanilla, int size) {
            int at = uniform(program, iris, vanilla);
            if (at < 0) return;
            float[] value = new float[size]; glGetUniformfv(program, at, value);
            values.add(new SavedUniform(at, size, value));
        }
        void restore() { values.forEach(SavedUniform::restore); }
    }

    long getVramUsage() { return shadowUv.getVramUsage() + vertexColor.getVramUsage(); }

    @Override public void close() {
        shadowUv.close();
        vertexColor.close();
        if (vao != 0) glDeleteVertexArrays(vao);
        vao = 0;
    }
}
