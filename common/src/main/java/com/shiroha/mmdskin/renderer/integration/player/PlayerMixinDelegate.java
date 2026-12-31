package com.shiroha.mmdskin.renderer.integration.player;

import com.mojang.blaze3d.vertex.PoseStack;
import com.shiroha.mmdskin.compat.vr.DesktopPoseDriver;
import com.shiroha.mmdskin.multiplayer.model.ClientModelTransfers;
import com.shiroha.mmdskin.player.model.PlayerModelResolver;
import com.shiroha.mmdskin.player.runtime.FirstPersonManager;
import com.shiroha.mmdskin.renderer.integration.player.PlayerRenderSelectionResolver.View;
import com.shiroha.mmdskin.renderer.runtime.model.MMDModelManager;
import com.shiroha.mmdskin.scene.client.SceneModelManager;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.util.Mth;

public final class PlayerMixinDelegate {
    private static boolean localShadowLoadQueued;

    private PlayerMixinDelegate() {}

    public static void prepareLocalMirrorPose(MMDModelManager.Model model, float tickDelta) {
        var player = Minecraft.getInstance().player;
        if (player != null) PlayerModelRenderCoordinator.prepareLocalMirrorPose(model, player, tickDelta);
    }

    public enum RenderAction {
        CANCEL,
        FALLTHROUGH,
        SUPER_RENDER,
        SKIP_LOCAL_BODY
    }

    public static RenderAction handleRender(
            AbstractClientPlayer player, float entityYaw, float tickDelta,
            PoseStack matrixStack, MultiBufferSource vertexConsumers, int packedLight,
            boolean isYsmActive) {
        View view = View.current(player);
        PlayerRenderSelection selection = PlayerRenderSelectionResolver.resolve(player, isYsmActive, view);
        if (selection.hasTerminalAction()) {
            if (selection.terminalAction() == RenderAction.SKIP_LOCAL_BODY) FirstPersonManager.reset();
            else if (view != View.INVENTORY) DesktopPoseDriver.releasePlayer(player);
            return selection.terminalAction();
        }

        String cacheKey = view == View.INVENTORY
                ? InventoryEntityRenderScope.previewCacheKey(selection.playerCacheKey())
                : selection.playerCacheKey();
        MMDModelManager.Model modelData = MMDModelManager.GetModel(selection.selectedModel(), cacheKey);

        if (modelData == null) {
            // A GUI preview loads its own native model; keep a vanilla figure visible in the meantime.
            if (view == View.INVENTORY || ClientModelTransfers.hasOffer(selection.selectedModel(), cacheKey))
                return RenderAction.FALLTHROUGH;
            if (view == View.SHADOW && selection.isLocalPlayer()) requestLocalShadowModel(player);
            DesktopPoseDriver.releasePlayer(player);
            if (MMDModelManager.isModelPending(selection.selectedModel(), cacheKey)) {
                return RenderAction.CANCEL;
            }
            return RenderAction.SUPER_RENDER;
        }

        return PlayerModelRenderCoordinator.render(
                selection,
                player,
                entityYaw,
                tickDelta,
                matrixStack,
                vertexConsumers,
                packedLight,
                modelData,
                view);
    }

    private static void requestLocalShadowModel(AbstractClientPlayer player) {
        if (localShadowLoadQueued) return;
        localShadowLoadQueued = true;
        Minecraft mc = Minecraft.getInstance();
        // A hidden body may only be submitted by Iris. Poll the normal asynchronous loader
        // outside the shadow framebuffer, where it can safely finish creating GL resources.
        mc.schedule(() -> {
            localShadowLoadQueued = false;
            if (mc.player == player) PlayerModelResolver.resolve(player);
        });
    }

    public static void renderSceneModel(AbstractClientPlayer player, float tickDelta,
                                         PoseStack matrixStack, int packedLight) {
        if (InventoryEntityRenderScope.isRendering(player)) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || !mc.player.getUUID().equals(player.getUUID())) return;

        SceneModelManager sceneMgr = SceneModelManager.getInstance();
        if (!sceneMgr.isActive() && !sceneMgr.isLoading()) return;

        double renderX = Mth.lerp(tickDelta, player.xo, player.getX());
        double renderY = Mth.lerp(tickDelta, player.yo, player.getY());
        double renderZ = Mth.lerp(tickDelta, player.zo, player.getZ());
        sceneMgr.renderScene(matrixStack, tickDelta, packedLight, renderX, renderY, renderZ);
    }
}
