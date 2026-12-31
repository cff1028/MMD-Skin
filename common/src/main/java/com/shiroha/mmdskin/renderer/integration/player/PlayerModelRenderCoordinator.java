package com.shiroha.mmdskin.renderer.integration.player;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import com.shiroha.mmdskin.NativeFunc;
import com.shiroha.mmdskin.bonesync.BoneSyncManager;
import com.shiroha.mmdskin.bonesync.PoseFrame;
import com.shiroha.mmdskin.bridge.runtime.NativeModelBridgePorts;
import com.shiroha.mmdskin.compat.vr.DesktopPoseDriver;
import com.shiroha.mmdskin.compat.vr.DesktopPosePolicy;
import com.shiroha.mmdskin.compat.vr.RemotePosePlayback;
import com.shiroha.mmdskin.compat.vr.VRArmHider;
import com.shiroha.mmdskin.compat.vr.mirror.VrMirrorScenePass;
import com.shiroha.mmdskin.config.ConfigManager;
import com.shiroha.mmdskin.config.ModelConfigManager;
import com.shiroha.mmdskin.player.animation.AnimationStateManager;
import com.shiroha.mmdskin.player.animation.PendingAnimSignalCache;
import com.shiroha.mmdskin.player.runtime.FirstPersonManager;
import com.shiroha.mmdskin.player.runtime.MmdSkinRendererPlayerHelper;
import com.shiroha.mmdskin.renderer.api.IMMDModel;
import com.shiroha.mmdskin.renderer.api.RenderContext;
import com.shiroha.mmdskin.renderer.api.RenderParams;
import com.shiroha.mmdskin.renderer.compat.IrisMaterialPass;
import com.shiroha.mmdskin.renderer.integration.ModelPropertyHelper;
import com.shiroha.mmdskin.renderer.integration.player.PlayerRenderSelectionResolver.View;
import com.shiroha.mmdskin.renderer.runtime.bridge.ModelRuntimeBridge;
import com.shiroha.mmdskin.renderer.runtime.bridge.ModelRuntimeBridgeHolder;
import com.shiroha.mmdskin.renderer.runtime.model.AbstractMMDModel;
import com.shiroha.mmdskin.renderer.runtime.model.MMDModelManager;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.CoreShaders;
import net.minecraft.client.renderer.MultiBufferSource;

final class PlayerModelRenderCoordinator {

    private PlayerModelRenderCoordinator() {
    }

    /** Called before entering the reflected scene, where all model draws are pose reuse only. */
    static void prepareLocalMirrorPose(MMDModelManager.Model modelData, LocalPlayer player, float tickDelta) {
        if (VRArmHider.isLocalVrRuntimeActive() || VrMirrorScenePass.isRendering()) return;
        modelData.loadModelProperties(false);
        float scale = ModelPropertyHelper.getModelSize(modelData.properties)[0]
                * ModelConfigManager.getLiveConfig(modelData.getModelName()).modelScale;
        syncVrState(modelData, player, tickDelta, false, .09f * scale);
        boolean desktop = syncDesktopPoseState(modelData, player, false);
        AnimationStateManager.updateAnimationState(player, modelData, desktop);
        if (desktop && !DesktopPoseDriver.update(modelData, player, tickDelta, .09f * scale)) {
            disableDesktopPose(modelData, player);
            AnimationStateManager.updateAnimationState(player, modelData);
        }
        RenderParams params = PlayerRenderHelper.calculateRenderParams(player, modelData, tickDelta);
        modelData.model.render(player, params.bodyYaw, params.bodyPitch, params.translation,
                tickDelta, new PoseStack(), net.minecraft.client.renderer.LightTexture.FULL_BRIGHT, RenderContext.VR_POSE_ONLY);
    }

    static PlayerMixinDelegate.RenderAction render(PlayerRenderSelection selection,
                                                   AbstractClientPlayer player,
                                                   float entityYaw,
                                                   float tickDelta,
                                                   PoseStack matrixStack,
                                                   MultiBufferSource vertexConsumers,
                                                   int packedLight,
                                                   MMDModelManager.Model modelData,
                                                   View view) {
        IMMDModel model = modelData.model;
        modelData.loadModelProperties(false);

        float[] size = ModelPropertyHelper.getModelSize(modelData.properties);
        if (view == View.INVENTORY) {
            // The delegate selected a separate native instance. Never feed GUI entity
            // rotations into world VR tracking, eye caches or first-person masks.
            MMDModelManager.Model worldPose = selection.isLocalPlayer()
                    && FirstPersonManager.vrRuntime().isLocalPlayerInVr()
                    ? MMDModelManager.getLoadedModel(selection.selectedModel(), selection.playerCacheKey())
                    : null;
            matrixStack.pushPose();
            try {
                InventoryRenderHelper.renderInInventory(player, model, player.yBodyRot,
                        tickDelta, matrixStack, packedLight, size, worldPose == null ? null : worldPose.model);
                ItemRenderHelper.renderItems(player, modelData, matrixStack, vertexConsumers, packedLight);
                return PlayerMixinDelegate.RenderAction.CANCEL;
            } finally {
                matrixStack.popPose();
            }
        }
        if (!selection.isLocalPlayer()) {
            PendingAnimSignalCache.applyPending(player, modelData);
            syncRemotePose(modelData, player, tickDelta);
        }
        if (view == View.MIRROR) {
            return renderFullBody(player, tickDelta, matrixStack, vertexConsumers, packedLight, modelData, size[0],
                    PlayerRenderHelper.calculateRenderParams(player, modelData, tickDelta), RenderContext.MIRROR);
        }
        boolean localShadow = view == View.SHADOW && selection.isLocalPlayer();
        float combinedScale = size[0] * ModelConfigManager.getLiveConfig(selection.selectedModel()).modelScale;
        boolean isVr = selection.isLocalPlayer() && FirstPersonManager.vrRuntime().isLocalPlayerInVr();
        boolean desktopPose = false;
        if (selection.isLocalPlayer()) {
            if (isVr) disableDesktopPose(modelData, player);
            syncVrState(modelData, player, tickDelta, isVr, 0.09f * combinedScale);
            desktopPose = syncDesktopPoseState(modelData, player, isVr);
        }

        ModelRuntimeBridge runtimeBridge = ModelRuntimeBridgeHolder.get();
        if (!localShadow) runtimeBridge.preRenderFirstPerson(model.getModelHandle(), combinedScale, selection.isLocalPlayer());

        if (selection.isLocalPlayer() && !isVr) {
            AnimationStateManager.updateAnimationState(player, modelData, desktopPose);
            if (desktopPose && !DesktopPoseDriver.update(modelData, player, tickDelta, 0.09f * combinedScale)) {
                disableDesktopPose(modelData, player);
                AnimationStateManager.updateAnimationState(player, modelData);
            }
        }

        RenderParams params = PlayerRenderHelper.calculateRenderParams(player, modelData, tickDelta);
        if (localShadow) {
            return renderFullBody(player, tickDelta, matrixStack, vertexConsumers, packedLight, modelData, size[0],
                    params, RenderContext.WORLD);
        }
        boolean isFirstPerson = !isVr && selection.isLocalPlayer() && FirstPersonManager.isActive();
        boolean needsLocalRenderSync = selection.isLocalPlayer();

        matrixStack.pushPose();
        try {
            boolean aboveUi = selection.isLocalPlayer() && com.shiroha.mmdskin.compat.vr.VrFirstPersonUiLayer.shouldDefer();
            var heldItemHead = aboveUi ? null : ItemRenderHelper.headForHeldItems(player, matrixStack, tickDelta);
            matrixStack.scale(size[0], size[0], size[0]);
            AbstractMMDModel.setWorldEntityShader(model);
            RenderContext context = aboveUi ? RenderContext.VR_POSE_ONLY : isFirstPerson ? RenderContext.FIRST_PERSON : RenderContext.WORLD;
            model.render(player, params.bodyYaw, params.bodyPitch, params.translation, tickDelta, matrixStack, packedLight, context);

            if (needsLocalRenderSync) {
                runtimeBridge.postRenderFirstPerson(model.getModelHandle(), player, tickDelta);
                needsLocalRenderSync = false;
            }

            if (!aboveUi) ItemRenderHelper.renderItems(player, modelData, matrixStack, vertexConsumers, packedLight, heldItemHead);
            return PlayerMixinDelegate.RenderAction.CANCEL;
        } finally {
            try {
                if (needsLocalRenderSync) {
                    runtimeBridge.postRenderFirstPerson(model.getModelHandle(), player, tickDelta);
                }
            } finally {
                matrixStack.popPose();
            }
        }
    }

    private static PlayerMixinDelegate.RenderAction renderFullBody(AbstractClientPlayer player, float tickDelta,
                                                                   PoseStack matrixStack, MultiBufferSource vertexConsumers,
                                                                   int packedLight, MMDModelManager.Model modelData,
                                                                   float scale, RenderParams params, RenderContext context) {
        IMMDModel model = modelData.model;
        NativeFunc nativeApi = NativeFunc.GetInst();
        long handle = model.getModelHandle();
        boolean firstPersonMask = nativeApi.IsFirstPersonMode(handle);
        matrixStack.pushPose();
        try {
            if (firstPersonMask) nativeApi.SetFirstPersonMode(handle, false);
            var heldItemHead = ItemRenderHelper.headForHeldItems(player, matrixStack, tickDelta);
            matrixStack.scale(scale, scale, scale);
            if (IrisMaterialPass.usesExperimentalLighting()) {
                AbstractMMDModel.setWorldEntityShader(model);
            } else {
                RenderSystem.setShader(CoreShaders.RENDERTYPE_ENTITY_TRANSLUCENT);
            }
            model.render(player, params.bodyYaw, params.bodyPitch, params.translation,
                    tickDelta, matrixStack, packedLight, context);
            ItemRenderHelper.renderItems(player, modelData, matrixStack, vertexConsumers, packedLight, heldItemHead);
            return PlayerMixinDelegate.RenderAction.CANCEL;
        } finally {
            try {
                if (firstPersonMask) nativeApi.SetFirstPersonMode(handle, true);
            } finally {
                matrixStack.popPose();
            }
        }
    }

    private static void syncVrState(MMDModelManager.Model modelData,
                                    AbstractClientPlayer player,
                                    float tickDelta,
                                    boolean isVr,
                                    float worldUnitsPerModelUnit) {
        IMMDModel model = modelData.model;
        if (!(model instanceof AbstractMMDModel abstractModel)) {
            return;
        }

        if (isVr) {
            LocalPlayer localPlayer = net.minecraft.client.Minecraft.getInstance().player;
            if (localPlayer != null && localPlayer.getUUID().equals(player.getUUID())) {
                FirstPersonManager.vrRuntime().applyMmdRenderState(true);
            }
            if (!abstractModel.isVrActive()) {
                MmdSkinRendererPlayerHelper.suppressDefaultAnimationState(modelData);
                FirstPersonManager.vrRuntime().setModelVrEnabled(model.getModelHandle(), true);
                abstractModel.setVrActive(true);
            }
            FirstPersonManager.vrRuntime().updateModelVr(
                    model.getModelHandle(),
                    player,
                    tickDelta,
                    ConfigManager.getVRArmIKStrength() * ModelConfigManager.getLiveConfig(modelData.getModelName()).vrArmIkStrength,
                    worldUnitsPerModelUnit
            );
            return;
        }

        LocalPlayer localPlayer = net.minecraft.client.Minecraft.getInstance().player;
        if (localPlayer != null && localPlayer.getUUID().equals(player.getUUID())) {
            FirstPersonManager.vrRuntime().applyMmdRenderState(false);
        }
        if (abstractModel.isVrActive()) {
            FirstPersonManager.vrRuntime().setModelVrEnabled(model.getModelHandle(), false);
            abstractModel.setVrActive(false);
            MmdSkinRendererPlayerHelper.resetModelAnimationState(player, modelData);
        }
    }

    private static boolean syncDesktopPoseState(MMDModelManager.Model modelData,
                                                AbstractClientPlayer player,
                                                boolean isVr) {
        if (!(modelData.model instanceof AbstractMMDModel model)) return false;
        DesktopPoseDriver.prepare(modelData, player);
        // isVr above means MMD tracking is enabled; desktop poses must also stay
        // off in a real headset session whose MMD VR-link toggle was disabled.
        boolean enabled = !isVr && !VRArmHider.isLocalVrRuntimeActive() && ConfigManager.isDesktopVRPoseEnabled()
                && !InventoryEntityRenderScope.isRendering(player) && DesktopPosePolicy.eligible(player, modelData);
        if (!enabled) {
            disableDesktopPose(modelData, player);
            return false;
        }
        enableDesktopPose(modelData, model);
        return true;
    }

    private static void enableDesktopPose(MMDModelManager.Model modelData, AbstractMMDModel model) {
        if (!model.isDesktopPoseActive()) {
            // Clear only the automatic body/crouch layers. Item actions continue
            // on layer 1; custom/stage animation is explicitly excluded above.
            model.changeAnim(0, 0);
            model.changeAnim(0, 2);
            modelData.entityData.invalidateStateLayers();
            model.setDesktopPoseActive(true);
        }
    }

    private static void disableDesktopPose(MMDModelManager.Model modelData, AbstractClientPlayer player) {
        if (modelData.model instanceof AbstractMMDModel model && model.isDesktopPoseActive()) {
            DesktopPoseDriver.stop(model.getModelHandle(), player);
            model.setDesktopPoseActive(false);
            // Re-select the original body animations next frame without touching
            // an explicitly selected custom/stage animation or its playback time.
            modelData.entityData.invalidateStateLayers();
        }
    }

    private static void syncRemotePose(MMDModelManager.Model modelData, AbstractClientPlayer player, float partialTick) {
        if (!(modelData.model instanceof AbstractMMDModel model)) {
            AnimationStateManager.updateAnimationState(player, modelData);
            return;
        }
        RemotePosePlayback playback = model.remotePose();
        if (!playback.beginFrame(RemotePosePlayback.frameId(player, partialTick))) return;
        PoseFrame pose = BoneSyncManager.remote(player.getUUID(), modelData.getModelName());
        if (pose instanceof PoseFrame.Desktop && !DesktopPosePolicy.eligible(player, modelData)) pose = null;
        boolean vr = pose instanceof PoseFrame.Vr;
        boolean desktop = pose instanceof PoseFrame.Desktop;
        if (!desktop) disableDesktopPose(modelData, player);
        if (model.isVrActive() != vr) {
            NativeModelBridgePorts.modelPort().setVrEnabled(model.getModelHandle(), vr);
            model.setVrActive(vr);
            if (vr && !modelData.entityData.playCustomAnim && !modelData.entityData.playStageAnim)
                MmdSkinRendererPlayerHelper.suppressDefaultAnimationState(modelData);
            else modelData.entityData.invalidateStateLayers();
        }
        if (desktop) enableDesktopPose(modelData, model);
        playback.setPose(pose);
        if (!vr) AnimationStateManager.updateAnimationState(player, modelData, desktop);
    }
}
