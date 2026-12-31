package com.shiroha.mmdskin.renderer.integration.player;

import com.mojang.blaze3d.vertex.PoseStack;
import com.shiroha.mmdskin.compat.vr.VRArmHider;
import com.shiroha.mmdskin.compat.vr.VRDataProvider;
import com.shiroha.mmdskin.compat.vr.VivecraftReflectionBridge;
import com.shiroha.mmdskin.compat.vr.mirror.VrMirrorRenderer;
import com.shiroha.mmdskin.compat.vr.mirror.VrMirrorScenePass;
import com.shiroha.mmdskin.compat.vr.pointer.VivecraftPointerBridge;
import com.shiroha.mmdskin.config.ConfigManager;
import com.shiroha.mmdskin.config.HeldItemRuntime;
import com.shiroha.mmdskin.config.HeldItemTransform;
import com.shiroha.mmdskin.renderer.runtime.bridge.ModelRuntimeBridge;
import com.shiroha.mmdskin.renderer.runtime.bridge.ModelRuntimeBridgeHolder;
import com.shiroha.mmdskin.renderer.runtime.model.MMDModelManager.Model;
import com.shiroha.mmdskin.ui.spatial.SpatialMenuVrBridge;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.function.BiConsumer;

public class ItemRenderHelper {

    private static final float DEG_TO_RAD = (float) Math.PI / 180F;

    public static HandItemPreview.Head headForHeldItems(AbstractClientPlayer player, PoseStack playerPose, float partialTick) {
        if (!HeldItemUiVisibility.sampleLocal(player)
                || !(HeldItemUiVisibility.hasPreview() || HeldItemUiVisibility.gameplayHeadFade())) return null;
        Vec3 head = VivecraftReflectionBridge.getWorldRenderHeadPosition(player);
        var world = SpatialMenuVrBridge.renderWorldFrame();
        if (head == null || world == null) return null;
        var relative = head.subtract(VRDataProvider.getRenderOrigin(player, partialTick)).toVector3f();
        return new HandItemPreview.Head(playerPose.last().pose().transformPosition(relative), world.scale());
    }

    public static void renderItems(AbstractClientPlayer player, Model model,
                                   PoseStack matrixStack, MultiBufferSource vertexConsumers, int packedLight) {
        renderItems(player, model, matrixStack, vertexConsumers, packedLight, null);
    }

    public static void renderItems(AbstractClientPlayer player, Model model, PoseStack matrixStack,
                                   MultiBufferSource vertexConsumers, int packedLight, HandItemPreview.Head head) {
        boolean local = HeldItemUiVisibility.sampleLocal(player);
        boolean previewing = local && HeldItemUiVisibility.hasPreview();
        float realAlpha = local ? HeldItemUiVisibility.realAlpha() : 1;
        if (realAlpha > 0) {
            if (local && HeldItemUiVisibility.gameplayHeadFade() && head != null) {
                renderRealHands(player, model, matrixStack, vertexConsumers, packedLight, previewing, realAlpha, head);
            } else {
                HeldItemFadeBuffer.render(vertexConsumers, realAlpha, items ->
                        renderRealHands(player, model, matrixStack, items, packedLight, previewing, 1, null));
            }
        }
        if (!previewing || controllerOwnsPreview()) return;
        for (HumanoidArm arm : HumanoidArm.values()) {
            var preview = HeldItemUiVisibility.hand(arm);
            if (preview.item() != null && preview.alpha() > 0) {
                var hand = arm == HumanoidArm.RIGHT ? InteractionHand.MAIN_HAND : InteractionHand.OFF_HAND;
                renderHandItem(player, model, matrixStack, vertexConsumers, packedLight, hand, preview.item(), preview.alpha(), head);
            }
        }
    }

    private static void renderRealHands(AbstractClientPlayer player, Model model, PoseStack pose, MultiBufferSource buffers,
                                        int light, boolean previewing, float alpha, HandItemPreview.Head head) {
        if (!previewing || !HeldItemUiVisibility.replacesReal(HumanoidArm.RIGHT))
            renderHandItem(player, model, pose, buffers, light, InteractionHand.MAIN_HAND, null, alpha, head);
        if (!previewing || !HeldItemUiVisibility.replacesReal(HumanoidArm.LEFT))
            renderHandItem(player, model, pose, buffers, light, InteractionHand.OFF_HAND, null, alpha, head);
    }

    private static boolean controllerOwnsPreview() {
        return Minecraft.getInstance().options.getCameraType().isFirstPerson()
                && !VRArmHider.shouldHideVRArms() && !VrMirrorScenePass.isRendering() && !VrMirrorRenderer.isDrawingAvatar();
    }

    public static boolean controllerPreviewActive() {
        var mc = Minecraft.getInstance();
        return HeldItemUiVisibility.sampleLocal(mc.player) && HeldItemUiVisibility.hasPreview() && controllerOwnsPreview()
                && mc.getCameraEntity() == mc.player && mc.player.isAlive() && !mc.player.isSpectator();
    }

    public static boolean replacesControllerItem(InteractionHand hand) {
        return controllerPreviewActive() && HeldItemUiVisibility.replacesReal(
                SpatialMenuVrBridge.physicalLeft(hand == InteractionHand.MAIN_HAND ? 0 : 1) ? HumanoidArm.LEFT : HumanoidArm.RIGHT);
    }

    /** Draw even when Vivecraft's menu hides the ordinary hand renderer. */
    public static void renderControllerPreviews(AbstractClientPlayer player, VivecraftPointerBridge.Frame frame,
                                                MultiBufferSource buffers, int light) {
        var view = frame.view();
        Vec3 hmd = VivecraftReflectionBridge.getWorldRenderHeadPosition(player);
        var head = hmd == null ? null : new HandItemPreview.Head(
                view.view().transformPosition(hmd.subtract(view.eye()).toVector3f()), view.worldScale());
        for (var controller : frame.controllers()) {
            var preview = HeldItemUiVisibility.hand(controller.physicalLeft() ? HumanoidArm.LEFT : HumanoidArm.RIGHT);
            var item = preview.item();
            if (item == null || preview.alpha() <= 0) continue;
            Matrix4f rotation = SpatialMenuVrBridge.renderControllerRotation(controller.index());
            if (rotation == null) continue;
            Vec3 origin = controller.origin().subtract(view.eye());
            PoseStack stack = new PoseStack();
            stack.mulPose(view.view());
            stack.translate(origin.x, origin.y, origin.z);
            stack.mulPose(rotation);
            // 10 grip units on the standard MMD avatar span 0.9 world units.
            applyItemTransform(stack, item.transform(), .9f * view.worldScale());
            drawStack(player, item.stack(), controller.physicalLeft(), stack, buffers, light, preview.alpha(), head);
        }
    }

    public static void renderWorkbenchItem(AbstractClientPlayer player, Model model, PoseStack pose,
                                           MultiBufferSource buffers, int light, HandItemPreview sample) {
        if (sample == null) return;
        InteractionHand hand = sample.arm() == HumanoidArm.LEFT ? InteractionHand.OFF_HAND : InteractionHand.MAIN_HAND;
        renderHandItem(player, model, pose, buffers, light, hand, sample, 1, null);
    }

    private static void renderHandItem(AbstractClientPlayer player, Model model,
                                         PoseStack matrixStack, MultiBufferSource vertexConsumers,
                                         int packedLight, InteractionHand hand, HandItemPreview sample, float alpha,
                                         HandItemPreview.Head head) {
        ItemStack itemStack = sample == null ? player.getItemInHand(hand) : sample.stack();
        if (itemStack.isEmpty()) {
            return;
        }

        boolean isMainHand = (hand == InteractionHand.MAIN_HAND);
        ModelRuntimeBridge runtimeBridge = ModelRuntimeBridgeHolder.get();
        long modelHandle = model.model.getModelHandle();
        long handMat = isMainHand ? model.entityData.rightHandMat : model.entityData.leftHandMat;

        var itemConfig = sample == null ? HeldItemRuntime.resolve(model.getModelName(), itemStack).transform() : sample.transform();
        String state = sample == null ? getHandState(player, hand) : "idle";
        Quaternionf itemRotation = configuredRotation(model, hand, itemStack, state);
        // The workbench calibrates the grip at rest. A swing-specific item rotation
        // pivots about that grip, including when the model defines its own idle axes.
        Quaternionf gripRotation = "swinging".equals(state) ? configuredRotation(model, hand, itemStack, "idle") : itemRotation;
        Vector3f grip = gripRotation.transform(new Vector3f(itemConfig.offsetX(), itemConfig.offsetY(), itemConfig.offsetZ()).mul(10));
        ByteBuffer buffer = model.entityData.matBuffer.clear().order(ByteOrder.nativeOrder());
        if (!runtimeBridge.populateHandGripMatrix(modelHandle, handMat, isMainHand, grip.x, grip.y, grip.z)
                || !runtimeBridge.copyMatrixToBuffer(handMat, buffer)) return;

        matrixStack.pushPose();
        try {
            matrixStack.mulPose(new Matrix4f().set(buffer));
            matrixStack.mulPose(itemRotation);
            applyItemRotationAndScale(matrixStack, itemConfig, 10);
            drawStack(player, itemStack, !isMainHand, matrixStack, vertexConsumers, packedLight, alpha, head);

        } finally {
            matrixStack.popPose();
        }
    }

    static void applyItemTransform(PoseStack stack, HeldItemTransform config, float units) {
        stack.translate(config.offsetX() * units, config.offsetY() * units, config.offsetZ() * units);
        applyItemRotationAndScale(stack, config, units);
    }

    private static void applyItemRotationAndScale(PoseStack stack, HeldItemTransform config, float units) {
        stack.mulPose(new Quaternionf().rotationXYZ(config.rotationX() * DEG_TO_RAD,
                config.rotationY() * DEG_TO_RAD, config.rotationZ() * DEG_TO_RAD));
        float scale = units * config.scale();
        stack.scale(scale, scale, scale);
    }

    private static void drawStack(AbstractClientPlayer player, ItemStack item, boolean left, PoseStack stack,
                                  MultiBufferSource buffers, int light, float visibility, HandItemPreview.Head head) {
        ItemDisplayContext context = left ? ItemDisplayContext.THIRD_PERSON_LEFT_HAND : ItemDisplayContext.THIRD_PERSON_RIGHT_HAND;
        drawWithHeadFade(item, context, left, 0, stack, buffers, visibility, head, (pose, out) ->
                Minecraft.getInstance().getItemRenderer().renderStatic(player, item, context, left, pose, out,
                        player.level(), light, OverlayTexture.NO_OVERLAY, 0));
    }

    /**
     * Vivecraft supplies the final item pose in world axes relative to this eye, including use/swing
     * transforms.
     */
    public static void renderControllerItem(LivingEntity entity, ItemStack item, ItemDisplayContext context, boolean left,
                                            PoseStack pose, MultiBufferSource buffers, float visibility,
                                            BiConsumer<PoseStack, MultiBufferSource> draw) {
        HandItemPreview.Head head = null;
        if (ConfigManager.isHeldItemHeadFadeEnabled() && entity instanceof AbstractClientPlayer player
                && !item.isEmpty() && HeldItemUiVisibility.sampleLocal(player) && HeldItemUiVisibility.gameplayHeadFade()
                && Minecraft.getInstance().getCameraEntity() == player && !VrMirrorScenePass.isRendering() && !VrMirrorRenderer.isDrawingAvatar()) {
            head = SpatialMenuVrBridge.controllerRenderHead();
        }
        drawWithHeadFade(item, context, left, entity == null ? 0 : entity.getId() + context.ordinal(),
                pose, buffers, visibility, head, draw);
    }

    private static void drawWithHeadFade(ItemStack item, ItemDisplayContext context, boolean left, int seed, PoseStack pose,
                                         MultiBufferSource buffers, float visibility, HandItemPreview.Head head,
                                         BiConsumer<PoseStack, MultiBufferSource> draw) {
        if (visibility <= 0) return;
        float alpha = visibility;
        if (head != null) {
            var bounds = HeldItemUiVisibility.bounds(item, context, left, seed, out -> draw.accept(new PoseStack(), out));
            alpha *= bounds.proximityAlpha(pose.last().pose(), head);
        }
        HeldItemFadeBuffer.render(buffers, alpha, out -> draw.accept(pose, out));
    }

    private static Quaternionf configuredRotation(Model model, InteractionHand hand, ItemStack stack, String handState) {
        String descriptionId = stack.getItem().getDescriptionId();
        String itemId = descriptionId.substring(descriptionId.indexOf('.') + 1);
        return new Quaternionf().rotationX(90.0f * DEG_TO_RAD).rotateY(180.0f * DEG_TO_RAD)
                .rotateXYZ(getItemRotation(model, hand, itemId, handState, "x") * DEG_TO_RAD,
                        getItemRotation(model, hand, itemId, handState, "y") * DEG_TO_RAD,
                        getItemRotation(model, hand, itemId, handState, "z") * DEG_TO_RAD);
    }

    private static float getItemRotation(Model model, InteractionHand hand, String itemId, String handState, String axis) {
        String handStr = (hand == InteractionHand.MAIN_HAND) ? "Right" : "Left";

        String specificKey = itemId + "_" + handStr + "_" + handState + "_" + axis;
        String specificValue = model.properties.getProperty(specificKey);
        if (specificValue != null) {
            return parseFloatSafe(specificValue, 0.0f);
        }

        String defaultKey = "default_" + axis;
        String defaultValue = model.properties.getProperty(defaultKey);
        if (defaultValue != null) {
            return parseFloatSafe(defaultValue, 0.0f);
        }

        return 0.0f;
    }

    private static float parseFloatSafe(String value, float defaultValue) {
        try {
            return Float.parseFloat(value);
        } catch (NumberFormatException e) {
            return defaultValue;
        }
    }

    private static String getHandState(AbstractClientPlayer player, InteractionHand hand) {
        if (hand == player.getUsedItemHand() && player.isUsingItem()) {
            return "using";
        } else if (hand == player.swingingArm && player.swinging) {
            return "swinging";
        }
        return "idle";
    }

}
