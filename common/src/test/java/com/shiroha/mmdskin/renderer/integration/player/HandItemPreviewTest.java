package com.shiroha.mmdskin.renderer.integration.player;

import com.mojang.blaze3d.vertex.PoseStack;
import com.shiroha.mmdskin.config.HeldItemTransform;
import net.minecraft.SharedConstants;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;

class HandItemPreviewTest {
    private static final long MS = 1_000_000L;
    private static final float EPS = .00001f;
    static {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }
    private static final HandItemPreview RIGHT = sample(HumanoidArm.RIGHT, HeldItemTransform.defaults());
    private static final HandItemPreview LEFT = sample(HumanoidArm.LEFT, HeldItemTransform.defaults());

    private static HandItemPreview sample(HumanoidArm arm, HeldItemTransform transform) {
        return new HandItemPreview(arm, new ItemStack(arm == HumanoidArm.RIGHT ? Items.DIAMOND_SWORD : Items.SHIELD), transform);
    }

    @Test void visibleHandIsReplacedAndRestoredOnTheSameFrame() {
        var hand = new HandItemPreview.Hand();
        hand.sample(RIGHT, 1, 0, 0);
        assertTrue(hand.replacesReal(false));
        assertEquals(1, hand.alpha());
        assertSame(RIGHT, hand.item());
        hand.sample(null, 2, MS, 0);
        assertFalse(hand.replacesReal(false));
        assertNull(hand.item());
    }

    @Test void hiddenHandRetainsTheLastSampleAndDraftUntilFullyFaded() {
        var hand = new HandItemPreview.Hand();
        var edited = sample(HumanoidArm.RIGHT, RIGHT.transform().with(1, .3f));
        hand.sample(RIGHT, 1, 0, 200);
        assertEquals(0, hand.alpha());
        hand.sample(edited, 2, 100 * MS, 200);
        assertEquals(.5f, hand.alpha());
        hand.sample(null, 3, 100 * MS, 200);
        assertTrue(hand.replacesReal(true));
        assertFalse(hand.replacesReal(false), "Closing the whole menu can start restoring the actual stack");
        assertSame(edited, hand.item());
        hand.sample(null, 4, 200 * MS, 200);
        assertEquals(.25f, hand.alpha());
        hand.sample(null, 5, 300 * MS, 200);
        assertNull(hand.item());
        assertFalse(hand.replacesReal(true));
    }

    @Test void handSwapAndRapidReentryContinueIndependently() {
        var right = new HandItemPreview.Hand();
        var left = new HandItemPreview.Hand();
        right.sample(RIGHT, 1, 0, 100);
        right.sample(null, 2, 100 * MS, 100);
        left.sample(LEFT, 2, 100 * MS, 100);
        right.sample(null, 3, 125 * MS, 100);
        left.sample(LEFT, 3, 125 * MS, 100);
        assertEquals(.75f, right.alpha());
        assertEquals(.25f, left.alpha());
        right.sample(RIGHT, 4, 125 * MS, 100);
        assertEquals(.75f, right.alpha());
        right.sample(RIGHT, 5, 175 * MS, 100);
        assertEquals(.875f, right.alpha());
        left.sample(null, 5, 175 * MS, 0);
        assertNull(left.item());
        right.reset();
        assertNull(right.item());
        assertFalse(right.replacesReal(false));
    }

    private static PreviewItemBounds blade() {
        var bounds = new PreviewItemBounds();
        // Resolved item coordinates place a long blade off the grip, with a thin cross-section.
        bounds.include(.2f, -.02f, -.02f);
        bounds.include(1, .02f, .02f);
        return bounds;
    }

    private static HandItemPreview.Head head(float x, float y, float z, float scale) {
        return new HandItemPreview.Head(new Vector3f(x, y, z), scale);
    }

    @Test void stereoPassesReuseEachResolvedShapeAndRefreshAnimatedItemsNextFrame() {
        var cache = new PreviewItemBounds.Cache();
        Object resources = new Object();
        ItemStack sword = new ItemStack(Items.DIAMOND_SWORD);
        var display = ItemDisplayContext.FIRST_PERSON_RIGHT_HAND;
        Consumer<MultiBufferSource> draw = out -> out.getBuffer(null).addVertex(0, 0, 0);
        var initial = cache.get(sword, display, 0, resources, 4, draw);
        var shield = cache.get(new ItemStack(Items.SHIELD), display, 0, resources, 4, draw);
        assertNotSame(initial, shield);
        assertSame(initial, cache.get(sword, display, 0, resources, 4, draw));
        var animated = cache.get(sword, display, 0, resources, 5, draw);
        assertNotSame(initial, animated);
        assertNotSame(animated, cache.get(sword, ItemDisplayContext.NONE, 0, resources, 5, draw));
        assertNotSame(animated, cache.get(sword, display, 1, resources, 5, draw));
        sword.set(DataComponents.CUSTOM_NAME, Component.literal("Variant"));
        var variant = cache.get(sword, display, 0, resources, 5, draw);
        assertNotSame(animated, variant);
        sword.setCount(2);
        var counted = cache.get(sword, display, 0, resources, 5, draw);
        assertNotSame(variant, counted);
        assertNotSame(counted, cache.get(sword, display, 0, new Object(), 5, draw));
    }

    @Test void physicalDistanceStartsAtThirtyCentimetresAndStopsAtFiftyPercent() {
        var blade = blade();
        var pose = new Matrix4f();
        assertEquals(1, blade.proximityAlpha(pose, head(1.5f, 0, 0, 1)), EPS);
        assertEquals(1, blade.proximityAlpha(pose, head(1.3f, 0, 0, 1)), EPS);
        assertEquals(.75f, blade.proximityAlpha(pose, head(1.15f, 0, 0, 1)), EPS);
        assertEquals(.5f, blade.proximityAlpha(pose, head(.9f, 0, 0, 1)), EPS);
        assertEquals(.75f, blade.proximityAlpha(new Matrix4f().scaling(3), head(3.45f, 0, 0, 3)), EPS);
    }

    @Test void sameGripDifferentDraftScaleRotationOrOffsetChangesOcclusion() {
        var bounds = blade();
        var head = head(1.35f, 0, 0, 1);
        assertEquals(1, bounds.proximityAlpha(new Matrix4f(), head), EPS);
        for (var draft : new HeldItemTransform[]{RIGHT.transform().with(0, 2), RIGHT.transform().with(1, .5f)}) {
            var stack = new PoseStack();
            ItemRenderHelper.applyItemTransform(stack, draft, 1);
            assertEquals(.5f, bounds.proximityAlpha(stack.last().pose(), head), EPS);
        }
        var rotated = new PoseStack();
        ItemRenderHelper.applyItemTransform(rotated, RIGHT.transform().with(0, 2).with(6, 90), 1);
        assertEquals(1, bounds.proximityAlpha(rotated.last().pose(), head), EPS);
        assertEquals(.5f, bounds.proximityAlpha(rotated.last().pose(), head(0, 1.35f, 0, 1)), EPS);
    }

    @Test void distanceAndTimeFadeMultiplyAndBothEyesUseTheSameHeadCenter() {
        var hand = new HandItemPreview.Hand();
        hand.sample(RIGHT, 1, 0, 100);
        hand.sample(RIGHT, 2, 50 * MS, 100);
        for (float eyeOffset : new float[]{-.032f, .032f}) {
            var view = new Matrix4f().rotationY(.45f).translate(eyeOffset, .2f, .4f);
            var head = new HandItemPreview.Head(view.transformPosition(new Vector3f(.9f, 0, 0)), 1);
            assertEquals(.25f, hand.alpha() * blade().proximityAlpha(view, head), EPS);
        }
    }
}
