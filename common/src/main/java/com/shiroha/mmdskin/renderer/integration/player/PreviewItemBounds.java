package com.shiroha.mmdskin.renderer.integration.player;

import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import org.apache.logging.log4j.LogManager;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector3f;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

final class PreviewItemBounds {
    private static final float FADE_DISTANCE_METRES = .30f;
    private static final float MIN_OPACITY = .50f;
    static final PreviewItemBounds UNIT_CUBE = new PreviewItemBounds();
    static {
        UNIT_CUBE.include(-.5f, -.5f, -.5f);
        UNIT_CUBE.include(.5f, .5f, .5f);
    }
    private final Vector3f min = new Vector3f(Float.POSITIVE_INFINITY);
    private final Vector3f max = new Vector3f(Float.NEGATIVE_INFINITY);

    private static PreviewItemBounds measure(ItemStack stack, Consumer<MultiBufferSource> drawAtOrigin) {
        var bounds = new PreviewItemBounds();
        try {
            drawAtOrigin.accept(type -> bounds.new Positions());
        } catch (RuntimeException | LinkageError failure) {
            // Some third-party renderers require their own buffer implementation. Keep their real draw
            // and use the item's transformed unit box for proximity until the selection changes.
            LogManager.getLogger().debug("Unable to measure VR held-item geometry for {}", stack, failure);
            return UNIT_CUBE;
        }
        return bounds.min.isFinite() && bounds.max.isFinite() ? bounds : UNIT_CUBE;
    }

    void include(float x, float y, float z) {
        min.set(Math.min(min.x, x), Math.min(min.y, y), Math.min(min.z, z));
        max.set(Math.max(max.x, x), Math.max(max.y, y), Math.max(max.z, z));
    }

    float proximityAlpha(Matrix4fc itemPose, HandItemPreview.Head head) {
        if (head == null || !min.isFinite() || !max.isFinite() || !(head.worldScale() > 0)) return 1;
        // Clamp in item space so a rotated long/thin item keeps its oriented bounds. Transform the
        // remaining displacement back to world units to account for both avatar and item scaling.
        Vector3f p = new Matrix4f(itemPose).invertAffine().transformPosition(head.position(), new Vector3f());
        if (!p.isFinite()) return 1;
        p.sub(Math.clamp(p.x, min.x, max.x), Math.clamp(p.y, min.y, max.y), Math.clamp(p.z, min.z, max.z));
        float distance = itemPose.transformDirection(p).length();
        float fraction = Math.clamp(distance / (FADE_DISTANCE_METRES * head.worldScale()), 0, 1);
        return MIN_OPACITY + (1 - MIN_OPACITY) * fraction;
    }

    /**
     * Share a resolved shape between stereo eyes and mirrors. Animated models are sampled again next
     * frame.
     */
    static final class Cache {
        // Vivecraft can use the same display hand for both controllers. A fading sample can
        // also share a hand with its returning game item. Keep each shape used this frame.
        private final List<Shape> shapes = new ArrayList<>(2);
        private Object resources;
        private long frame = Long.MIN_VALUE;

        PreviewItemBounds get(ItemStack item, ItemDisplayContext display, int modelSeed, Object generation,
                              long currentFrame, Consumer<MultiBufferSource> drawAtOrigin) {
            if (resources != generation) {
                shapes.clear();
                resources = generation;
            }
            if (frame != currentFrame) {
                shapes.removeIf(shape -> shape.frame != frame);
                frame = currentFrame;
            }
            for (Shape shape : shapes) {
                if (shape.context == display && shape.seed == modelSeed && ItemStack.matches(shape.stack, item)) {
                    if (shape.frame != frame && shape.bounds != UNIT_CUBE) shape.bounds = measure(item, drawAtOrigin);
                    shape.frame = frame;
                    return shape.bounds;
                }
            }
            var shape = new Shape(item.copy(), display, modelSeed, frame, measure(item, drawAtOrigin));
            shapes.add(shape);
            return shape.bounds;
        }

        void reset() { shapes.clear(); resources = null; frame = Long.MIN_VALUE; }

        private static final class Shape {
            final ItemStack stack;
            final ItemDisplayContext context;
            final int seed;
            long frame;
            PreviewItemBounds bounds;

            Shape(ItemStack stack, ItemDisplayContext context, int seed, long frame, PreviewItemBounds bounds) {
                this.stack = stack;
                this.context = context;
                this.seed = seed;
                this.frame = frame;
                this.bounds = bounds;
            }
        }
    }

    // Separate consumers also support simultaneous base and foil delegates. All we need is the
    // vertex position after Minecraft applies each layer's own display transform.
    private final class Positions implements VertexConsumer {
        public VertexConsumer addVertex(float x, float y, float z) { include(x, y, z); return this; }
        public VertexConsumer setColor(int r, int g, int b, int a) { return this; }
        public VertexConsumer setUv(float u, float v) { return this; }
        public VertexConsumer setUv1(int u, int v) { return this; }
        public VertexConsumer setUv2(int u, int v) { return this; }
        public VertexConsumer setNormal(float x, float y, float z) { return this; }
    }
}
