package com.shiroha.mmdskin.renderer.integration.player;

import com.mojang.blaze3d.ProjectionType;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.blaze3d.vertex.VertexSorting;
import com.shiroha.mmdskin.compat.vr.VrRenderState;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.FogParameters;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import org.joml.Matrix4f;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/** A short-lived, item-only batch. Other models and their queued vertices keep their original alpha. */
public final class HeldItemFadeBuffer implements MultiBufferSource, AutoCloseable {
    // Render-thread only. A world batch must follow the ordinary entity/block-entity buffers:
    // otherwise even a nearly transparent item can hide background entities drawn later.
    private static final Map<MultiBufferSource.BufferSource, List<HeldItemFadeBuffer>> WORLD = new IdentityHashMap<>();
    private final float alpha;
    private final Map<RenderType, Layer> current = new IdentityHashMap<>();
    private final List<Layer> layers = new ArrayList<>();
    private boolean finished;
    private boolean closed;
    private DrawContext context;

    HeldItemFadeBuffer(float alpha) { this.alpha = Math.clamp(alpha, 0, 1); }

    public static void render(MultiBufferSource original, float alpha, Consumer<MultiBufferSource> render) {
        Objects.requireNonNull(original);
        Objects.requireNonNull(render);
        if (!Float.isFinite(alpha) || alpha >= 1) { render.accept(original); return; }
        if (alpha <= 0) return;
        HeldItemFadeBuffer faded = new HeldItemFadeBuffer(alpha);
        boolean queued = false;
        try {
            render.accept(faded);
            Minecraft minecraft = original instanceof MultiBufferSource.BufferSource ? Minecraft.getInstance() : null;
            if (minecraft != null && original == minecraft.renderBuffers().bufferSource()) {
                faded.context = DrawContext.capture();
                enqueueWorld((MultiBufferSource.BufferSource) original, faded);
                queued = true;
            } else {
                // Private foreground/mirror buffers can still hold the other, fully opaque hand.
                // Its depth and color must reach the target before the preview samples the scene.
                if (original instanceof MultiBufferSource.BufferSource source) source.endBatch();
                faded.draw();
            }
        } finally {
            if (!queued) faded.close();
        }
    }

    /** Called only after the primary BufferSource's no-argument endBatch has submitted its layers. */
    public static void flushWorld(MultiBufferSource.BufferSource source) {
        flushWorld(source, HeldItemFadeBuffer::draw);
    }

    /** World-end fallback also covers wrappers whose manager has already switched active sources. */
    public static void flushWorldPass() {
        flushWorldPass(HeldItemFadeBuffer::draw);
    }

    static void flushWorldPass(Consumer<HeldItemFadeBuffer> draw) {
        List<HeldItemFadeBuffer> batches = new ArrayList<>();
        WORLD.values().forEach(batches::addAll);
        WORLD.clear();
        drawAndClose(batches, draw);
    }

    static void enqueueWorld(MultiBufferSource.BufferSource source, HeldItemFadeBuffer batch) {
        if (batch.closed || batch.finished) throw new IllegalStateException("Held-item batch is already finished");
        WORLD.computeIfAbsent(source, ignored -> new ArrayList<>()).add(batch);
    }

    static void flushWorld(MultiBufferSource.BufferSource source, Consumer<HeldItemFadeBuffer> draw) {
        // Detach first: reentrant endBatch calls cannot draw a batch twice or carry it to the next eye.
        List<HeldItemFadeBuffer> batches = WORLD.remove(source);
        if (batches == null) return;
        drawAndClose(batches, draw);
    }

    private static void drawAndClose(List<HeldItemFadeBuffer> batches, Consumer<HeldItemFadeBuffer> draw) {
        try {
            for (HeldItemFadeBuffer batch : batches) draw.accept(batch);
        } finally {
            for (HeldItemFadeBuffer batch : batches) batch.close();
        }
    }

    /** Release an aborted pass's pending geometry before starting the next render pass/eye. */
    public static void discardWorld() {
        if (WORLD.isEmpty()) return;
        List<HeldItemFadeBuffer> discarded = new ArrayList<>();
        WORLD.values().forEach(discarded::addAll);
        WORLD.clear();
        for (HeldItemFadeBuffer batch : discarded) batch.close();
    }

    public static void releaseResources() { HeldItemFadeTarget.release(); }

    private void draw() {
        if (context == null) {
            drawCurrent(RenderSystem.getProjectionType().vertexSorting());
        } else {
            DrawContext previous = DrawContext.capture();
            try {
                context.apply();
                drawCurrent(context.projectionType.vertexSorting());
            } finally {
                previous.apply();
            }
        }
    }

    private void drawCurrent(VertexSorting sorting) {
        HeldItemFadeTarget.compose(alpha, target ->
                finish((type, mesh) -> drawLayer(type, target, () -> drawMesh(mesh, target)), sorting));
    }

    private static void drawMesh(MeshData mesh, Runnable target) {
        var shader = RenderSystem.getShader();
        if (shader == null) return;
        shader.setDefaultUniforms(mesh.drawState().mode(), RenderSystem.getModelViewMatrix(),
                RenderSystem.getProjectionMatrix(), Minecraft.getInstance().getWindow());
        try {
            shader.apply();
            // Iris ExtendedShader/FallbackShader.apply may bind a G-buffer even after RenderType setup.
            target.run();
            BufferUploader.draw(mesh);
        } finally {
            shader.clear();
        }
    }

    @Override public VertexConsumer getBuffer(RenderType type) {
        if (closed || finished) throw new IllegalStateException("Held-item batch is already finished");
        Layer layer = current.get(type);
        if (layer == null || !type.canConsolidateConsecutiveGeometry()) {
            layer = new Layer(type);
            current.put(type, layer);
            layers.add(layer);
        }
        // Native material alpha must stay intact until self-occlusion and special layers are complete.
        return layer.vertices;
    }

    /** Keep simultaneously returned base/foil consumers alive; a shared scratch buffer cannot do that. */
    void finish(BiConsumer<RenderType, MeshData> draw, VertexSorting sorting) {
        if (closed || finished) throw new IllegalStateException("Held-item batch is already finished");
        finished = true;
        // Foil uses depth EQUAL. All bases (including shield/banner special layers) must be drawn first.
        for (boolean foil : new boolean[]{false, true}) {
            for (Layer layer : layers) {
                if (isGlint(layer.type) != foil) continue;
                try (MeshData mesh = layer.vertices.build()) {
                    if (mesh == null) continue;
                    if (layer.type.mode() == VertexFormat.Mode.QUADS && sorting != null)
                        mesh.sortQuads(layer.memory, sorting);
                    draw.accept(layer.type, mesh);
                }
            }
        }
    }

    static boolean isGlint(RenderType type) {
        return type == RenderType.glint() || type == RenderType.glintTranslucent()
                || type == RenderType.entityGlint() || type == RenderType.armorEntityGlint();
    }

    /** State changes belong to the actual draw, never the earlier vertex submission. */
    static void drawLayer(RenderType type, Runnable target, Runnable draw) {
        try (VrRenderState ignored = new VrRenderState()) {
            try {
                type.setupRenderState();
                target.run();
                draw.run();
            } finally {
                type.clearRenderState();
            }
        }
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        for (Layer layer : layers) layer.memory.close();
        layers.clear();
        current.clear();
        context = null;
    }

    private static final class Layer {
        final RenderType type;
        final ByteBufferBuilder memory;
        final BufferBuilder vertices;

        Layer(RenderType type) {
            this.type = Objects.requireNonNull(type);
            memory = new ByteBufferBuilder(Math.clamp(type.bufferSize(), 4096, 65536));
            vertices = new BufferBuilder(memory, type.mode(), type.format());
        }
    }

    /** Preserve the submitting eye's uniforms, but let each RenderType choose its current target. */
    private record DrawContext(Matrix4f projection, ProjectionType projectionType, Matrix4f modelView,
                               FogParameters fog, float[] color, float glintAlpha) {
        static DrawContext capture() {
            return new DrawContext(new Matrix4f(RenderSystem.getProjectionMatrix()), RenderSystem.getProjectionType(),
                    new Matrix4f(RenderSystem.getModelViewMatrix()), RenderSystem.getShaderFog(),
                    RenderSystem.getShaderColor().clone(), RenderSystem.getShaderGlintAlpha());
        }

        void apply() {
            RenderSystem.setProjectionMatrix(projection, projectionType);
            RenderSystem.getModelViewStack().set(modelView);
            RenderSystem.setShaderFog(fog);
            RenderSystem.setShaderColor(color[0], color[1], color[2], color[3]);
            RenderSystem.setShaderGlintAlpha(glintAlpha);
        }
    }

}
