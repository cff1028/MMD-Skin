package com.shiroha.mmdskin.renderer.runtime.model.shared;

import com.mojang.blaze3d.systems.RenderSystem;
import com.shiroha.mmdskin.NativeFunc;
import com.shiroha.mmdskin.config.ConfigManager;
import com.shiroha.mmdskin.renderer.compat.IrisMaterialPass;
import com.shiroha.mmdskin.renderer.compat.IrisCompat;
import net.minecraft.client.renderer.FogParameters;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.system.MemoryStack;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import static org.lwjgl.opengl.GL33C.*;

public final class VrmModelRenderer implements AutoCloseable {
    public interface PreviewImages { int texture(String path, boolean srgb); }
    public static boolean isSrgbSlot(int slot) { return (VrmMaterialTextures.SRGB_SLOTS & (1 << slot)) != 0; }
    private VrmMaterialShader shader = new VrmMaterialShader();
    private final VrmMaterialTextures textures = new VrmMaterialTextures();
    private final VrmIrisShadowRenderer shadow = new VrmIrisShadowRenderer(textures);
    private final VrmMaterial[] materials;
    private final String[] json;
    private final int vao;
    private final Vector3f[] centers;
    private final ByteBuffer centersBuffer;
    private long revision = Long.MIN_VALUE;
    private float animationTime;
    private boolean closed;

    public VrmModelRenderer(NativeFunc nf, long model) {
        int count = (int) nf.GetMaterialCount(model);
        materials = new VrmMaterial[count];
        json = new String[count];
        centers = new Vector3f[(int) nf.GetSubMeshCount(model)];
        for (int i = 0; i < centers.length; i++) centers[i] = new Vector3f();
        // First refresh supplies posed centers for both CPU and GPU skinning.
        centersBuffer = MemoryUtil.memAlloc(centers.length * 12).order(ByteOrder.nativeOrder());
        vao = glGenVertexArrays();
    }

    /** The preview owns its uploaded textures. Missing images stay missing on the draw thread. */
    public void usePreparedPreview(PreviewImages images, String[] source, VrmMaterial[] parsed, VrmPreviewPipeline pipeline) {
        textures.previewImages = images;
        textures.previewPipeline = pipeline;
        this.shader = pipeline.shader;
        System.arraycopy(source, 0, json, 0, json.length);
        System.arraycopy(parsed, 0, materials, 0, materials.length);
    }

    public boolean draw(NativeFunc nf, long model, long updateRevision,
                        ByteBuffer submeshes, int submeshCount, int elementSize, int indexType,
                        int indices, int positions, int normals, int uv0, int uv1, int colors,
                        FloatBuffer projection, FloatBuffer modelView, float intensity, Vector3f light,
                        SubMeshDrawHelper.AlphaResolver opacity) {
        return draw(nf, model, updateRevision, submeshes, submeshCount, elementSize, indexType,
                indices, positions, normals, uv0, uv1, colors, projection, modelView, intensity,
                light, opacity, 0x00F000F0);
    }

    public boolean draw(NativeFunc nf, long model, long updateRevision,
                        ByteBuffer submeshes, int submeshCount, int elementSize, int indexType,
                        int indices, int positions, int normals, int uv0, int uv1, int colors,
                        FloatBuffer projection, FloatBuffer modelView, float intensity, Vector3f light,
                        SubMeshDrawHelper.AlphaResolver opacity, int packedLight) {
        if (closed) return false;
        boolean materialFeatures = ConfigManager.isVrmMaterialsEnabled();
        refresh(nf, model, updateRevision);
        if (textures.previewImages == null && IrisCompat.isRenderingShadows()) {
            return shadow.draw(nf, materials, submeshes, submeshCount, elementSize, indexType,
                    indices, positions, normals, uv0, uv1, colors, projection, modelView,
                    animationTime, materialFeatures, opacity);
        }
        if (textures.previewImages == null ? !shader.init() : shader.getProgram() == 0) return false;
        Matrix4f view = new Matrix4f(modelView);
        List<Draw> draws = new ArrayList<>();
        for (int i = 0; i < submeshCount; i++) {
            int at = i * 20;
            int materialId = submeshes.getInt(at);
            if (materialId < 0 || materialId >= materials.length || materials[materialId] == null
                    || submeshes.get(at + 16) == 0) continue;
            float alpha = opacity.resolve(materialId, 1.0f);
            if (alpha <= 0.0f) continue;
            VrmMaterial material = materials[materialId];
            Vector3f center = i < centers.length ? centers[i] : new Vector3f();
            float z = view.transformPosition(center, new Vector3f()).z;
            draws.add(new Draw(i, material, alpha, z));
        }
        draws.sort(DRAW_ORDER);
        FogParameters fog = RenderSystem.getShaderFog();
        if (textures.previewImages == null && IrisMaterialPass.isCollecting()) {
            // Give the pack ordinary opaque/cutout colors and depth before it composites water
            // and glass. The pack alone defines the G-buffer layout for this draw.
            shadow.drawBaseColor(nf, materials, submeshes, submeshCount, elementSize, indexType,
                    indices, positions, normals, uv0, uv1, colors, projection, modelView,
                    animationTime, materialFeatures, opacity, packedLight);
            // Visibility (including the first-person mask), expressions and matrices must
            // survive subsequent shadow/mirror/UI draws without advancing the native pose.
            ByteBuffer batch = ByteBuffer.allocate(submeshCount * 20).order(submeshes.order());
            batch.put(submeshes.duplicate().clear().limit(batch.capacity())).flip();
            Matrix4f proj = new Matrix4f(projection);
            Vector3f direction = new Vector3f(light);
            float time = animationTime;
            IrisMaterialPass.submit(view.m32(), () -> {
                if (closed) return;
                try (MemoryStack stack = MemoryStack.stackPush()) {
                    drawPrepared(nf, batch, elementSize, indexType, indices, positions, normals, uv0, uv1, colors,
                            IrisMaterialPass.projection(proj, stack.mallocFloat(16)), view.get(stack.mallocFloat(16)), intensity,
                            direction, time, fog, materialFeatures, draws);
                }
            });
            return true;
        }
        drawPrepared(nf, submeshes, elementSize, indexType, indices, positions, normals, uv0, uv1, colors,
                projection, modelView, intensity, light, animationTime, fog, materialFeatures, draws);
        return true;
    }

    private void drawPrepared(NativeFunc nf, ByteBuffer submeshes, int elementSize, int indexType,
                              int indices, int positions, int normals, int uv0, int uv1, int colors,
                              FloatBuffer projection, FloatBuffer modelView, float intensity, Vector3f light,
                              float time, FogParameters fog, boolean materialFeatures, List<Draw> draws) {
        try (VrmGlState ignored = new VrmGlState()) {
            // These are final surface colors, not a shader pack's private normal/material encodings.
            glDrawBuffer(glGetInteger(GL_DRAW_BUFFER0));
            boolean preview = textures.previewImages != null;
            boolean baseReference = !preview && IrisMaterialPass.isBaseReference();
            glColorMask(true, true, true, preview || IrisMaterialPass.writesAlpha());
            glBindVertexArray(vao);
            attribute(0, positions, 3);
            attribute(1, normals, 3);
            attribute(2, uv0, 2);
            attribute(3, uv1, 2);
            attribute(4, colors, 4);
            glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, indices);
            glEnable(GL_DEPTH_TEST);
            glBlendEquationSeparate(GL_FUNC_ADD, GL_FUNC_ADD);
            glBlendFuncSeparate(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA, GL_ONE, GL_ONE_MINUS_SRC_ALPHA);
            shader.use(projection, modelView, intensity, light.x, light.y, light.z, time);
            shader.setFog(fog.start(), fog.end(), fog.red(), fog.green(), fog.blue(), fog.alpha(), fog.shape().getIndex());
            for (Draw draw : draws) {
                VrmMaterial material = draw.material;
                boolean blend = material.alphaMode == 2 || draw.opacity < 1.0f;
                if (baseReference && blend) continue;
                int available = textures.bind(nf, material, materialFeatures);
                VrmGlState.enabled(GL_BLEND, blend);
                glDepthMask((preview || IrisMaterialPass.writesSurfaceData()) && (!blend || material.transparentWithZWrite));
                int at = draw.submesh * 20;
                int count = submeshes.getInt(at + 8);
                long offset = (long) submeshes.getInt(at + 4) * elementSize;
                if (!baseReference && materialFeatures && material.outlineMode != 0 && material.outlineWidth > 0) {
                    glEnable(GL_CULL_FACE);
                    glCullFace(GL_FRONT);
                    shader.apply(material, draw.opacity, true, available, available & VrmMaterialTextures.SRGB_SLOTS, materialFeatures);
                    glDrawElements(GL_TRIANGLES, count, indexType, offset);
                }
                VrmGlState.enabled(GL_CULL_FACE, material.cullMode != 0);
                glCullFace(material.cullMode == 1 ? GL_FRONT : GL_BACK);
                shader.apply(material, draw.opacity, false, available, available & VrmMaterialTextures.SRGB_SLOTS, materialFeatures);
                glDrawElements(GL_TRIANGLES, count, indexType, offset);
            }
        }
    }

    record Draw(int submesh, VrmMaterial material, float opacity, float viewZ) {}
    // Render queue takes precedence; within a transparent queue, farther geometry comes first.
    static final Comparator<Draw> DRAW_ORDER = Comparator
            .comparingInt((Draw d) -> d.material.alphaMode != 2 && d.opacity < 1 ? 3000 : d.material.renderQueue)
            .thenComparingDouble(d -> d.material.alphaMode == 2 || d.opacity < 1 ? d.viewZ : 0)
            .thenComparingInt(Draw::submesh);

    private void refresh(NativeFunc nf, long model, long updateRevision) {
        if (revision == updateRevision) return;
        animationTime = nf.GetVrmMaterialTime(model);
        if (nf.CopyVrmSubmeshCenters(model, centersBuffer)) {
            for (int i = 0; i < centers.length; i++) {
                centers[i].set(centersBuffer.getFloat(i * 12), centersBuffer.getFloat(i * 12 + 4),
                        centersBuffer.getFloat(i * 12 + 8));
            }
        }
        for (int i = 0; i < materials.length; i++) {
            if (materials[i] != null && !materials[i].hasExpressions) continue;
            String current = nf.GetVrmMaterialJson(model, i);
            if (!java.util.Objects.equals(current, json[i])) {
                materials[i] = VrmMaterial.fromJson(current);
                json[i] = current;
            }
        }
        revision = updateRevision;
    }

    private static void attribute(int location, int buffer, int count) {
        glEnableVertexAttribArray(location);
        glBindBuffer(GL_ARRAY_BUFFER, buffer);
        glVertexAttribPointer(location, count, GL_FLOAT, false, 0, 0);
    }

    /**
     * Keep shader failure fallback usable, without duplicating base textures during normal VRM
     * rendering.
     */
    public void loadFallbackTextures(NativeFunc nf, MMDMaterial[] fallback) {
        try (VrmGlState ignored = new VrmGlState()) {
            for (int i = 0; i < Math.min(materials.length, fallback.length); i++) {
                if (materials[i] == null || fallback[i] == null) continue;
                String path = materials[i].textures[0].path;
                if (!path.isBlank()) fallback[i].tex = textures.image(nf, path, false);
            }
        }
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        shadow.close();
        textures.close();
        if (textures.previewImages == null) shader.close();
        glDeleteVertexArrays(vao);
        MemoryUtil.memFree(centersBuffer);
    }

    public long getTextureVramUsage() { return textures.getVramUsage() + shadow.getVramUsage(); }
}
