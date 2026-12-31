package com.shiroha.mmdskin.player.runtime;

import com.shiroha.mmdskin.config.UIConstants;
import com.shiroha.mmdskin.renderer.runtime.animation.MMDAnimManager;
import com.shiroha.mmdskin.renderer.runtime.model.MMDModelManager;
import com.shiroha.mmdskin.player.animation.AnimationStateManager;
import com.shiroha.mmdskin.player.animation.PendingAnimSignalCache;
import com.shiroha.mmdskin.player.model.PlayerModelResolver;
import com.shiroha.mmdskin.renderer.api.IMMDModel;
import com.shiroha.mmdskin.stage.client.sync.StageAnimSyncHelper;
import com.shiroha.mmdskin.ui.network.PlayerModelSyncManager;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.world.entity.player.Player;

public final class MmdSkinRendererPlayerHelper {
    private static final float STAGE_TRANSITION_TIME = 0.3f;

    public static boolean isUsingMmdModel(Player player) {
        if (player == null) return false;
        String playerName = player.getName().getString();
        Minecraft mc = Minecraft.getInstance();
        boolean isLocalPlayer = mc.player != null && mc.player.getUUID().equals(player.getUUID());
        String selectedModel = PlayerModelSyncManager.getPlayerModel(player.getUUID(), playerName, isLocalPlayer);
        return selectedModel != null && !selectedModel.isEmpty() && !selectedModel.equals(UIConstants.DEFAULT_MODEL_NAME);
    }

    private MmdSkinRendererPlayerHelper() {
    }

    public static void ResetPhysics(Player player) {
        PlayerModelResolver.Result resolved = PlayerModelResolver.resolve(player);
        if (resolved == null) return;

        resetModelAnimationState(player, resolved.model());
    }

    public static boolean CustomAnim(Player player, String id) {
        PlayerModelResolver.Result resolved = PlayerModelResolver.resolve(player);
        return resolved != null && playCustomAnimation(resolved.model(), id);
    }

    public static boolean playCustomAnimation(MMDModelManager.Model modelData, String id) {
        IMMDModel model = modelData.model;
        long animation = MMDAnimManager.GetAnimModel(model, id);
        if (animation == 0) return false;

        modelData.entityData.playCustomAnim = true;
        modelData.entityData.invalidateStateLayers();
        model.changeAnim(animation, 0);
        clearOverlayLayers(model);
        return true;
    }

    public static void startStageAnimation(MMDModelManager.Model modelData, long animHandle) {
        if (modelData == null || modelData.model == null || modelData.entityData == null || animHandle == 0) return;

        IMMDModel model = modelData.model;
        clearOverlayLayers(model);
        model.resetPhysics();
        modelData.entityData.invalidateStateLayers();
        model.transitionAnim(animHandle, 0, STAGE_TRANSITION_TIME);
        modelData.entityData.playCustomAnim = true;
        modelData.entityData.playStageAnim = true;
    }

    public static void resetModelAnimationState(MMDModelManager.Model modelData) {
        resetModelAnimationState(null, modelData);
    }

    public static void resetModelAnimationState(Player player, MMDModelManager.Model modelData) {
        if (modelData == null || modelData.model == null || modelData.entityData == null) return;

        IMMDModel model = modelData.model;
        modelData.entityData.playCustomAnim = false;
        modelData.entityData.playStageAnim = false;
        model.changeAnim(MMDAnimManager.GetAnimModel(model, "idle"), 0);
        clearOverlayLayers(model);
        model.resetPhysics();
        modelData.entityData.invalidateStateLayers();

        if (player instanceof AbstractClientPlayer clientPlayer) {
            AnimationStateManager.updateAnimationState(clientPlayer, modelData);
        }
    }

    public static void suppressDefaultAnimationState(MMDModelManager.Model modelData) {
        if (modelData == null || modelData.model == null || modelData.entityData == null) {
            return;
        }

        modelData.entityData.playCustomAnim = false;
        modelData.entityData.playStageAnim = false;
        modelData.model.changeAnim(0, 0);
        clearOverlayLayers(modelData.model);
        modelData.model.resetPhysics();
        modelData.entityData.invalidateStateLayers();
    }

    private static void clearOverlayLayers(IMMDModel model) {
        model.setLayerLoop(1, true);
        model.changeAnim(0, 1);
        model.changeAnim(0, 2);
    }

    public static void onDisconnect() {
        com.shiroha.mmdskin.compat.vr.DesktopPoseDriver.reset();
        StageAnimSyncHelper.onDisconnect();
        PendingAnimSignalCache.onDisconnect();
    }
}
