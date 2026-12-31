package com.shiroha.mmdskin.renderer.integration.player;

import com.shiroha.mmdskin.compat.vr.VRArmHider;
import com.shiroha.mmdskin.compat.vr.mirror.VrMirrorScenePass;
import com.shiroha.mmdskin.config.UIConstants;
import com.shiroha.mmdskin.player.model.PlayerModelResolver;
import com.shiroha.mmdskin.player.runtime.FirstPersonManager;
import com.shiroha.mmdskin.renderer.compat.IrisCompat;
import com.shiroha.mmdskin.ui.network.PlayerModelSyncManager;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.AbstractClientPlayer;

final class PlayerRenderSelectionResolver {

    private PlayerRenderSelectionResolver() {
    }

    enum View {
        WORLD, INVENTORY, MIRROR, SHADOW;

        static View current(AbstractClientPlayer player) {
            if (InventoryEntityRenderScope.isRendering(player)) return INVENTORY;
            // A reflected shadow also reuses the pose prepared for the mirror.
            if (VrMirrorScenePass.isRendering()) return MIRROR;
            return IrisCompat.isRenderingShadows() ? SHADOW : WORLD;
        }
    }

    static PlayerRenderSelection resolve(AbstractClientPlayer player, boolean isYsmActive, View view) {
        Minecraft minecraft = Minecraft.getInstance();
        boolean isLocalPlayer = minecraft.player != null && minecraft.player.getUUID().equals(player.getUUID());
        String playerName = player.getName().getString();
        String selectedModel = PlayerModelSyncManager.getPlayerModel(player.getUUID(), playerName, isLocalPlayer);
        boolean localEye = view == View.WORLD && isLocalPlayer;
        var policy = new PolicyInput(view, isLocalPlayer, minecraft.options.getCameraType().isFirstPerson(),
                localEye && FirstPersonManager.shouldRenderFirstPerson(), localEye && VRArmHider.isLocalPlayerInVR(),
                shouldUseVanillaRenderer(selectedModel, player), isYsmActive);
        var earlyAction = resolvePolicy(policy);
        if (earlyAction != null) return PlayerRenderSelection.terminal(earlyAction);

        if (view != View.INVENTORY && !PlayerPerformanceGate.allowsMmd(player)) {
            return PlayerRenderSelection.terminal(PlayerMixinDelegate.RenderAction.FALLTHROUGH);
        }

        return PlayerRenderSelection.render(selectedModel, PlayerModelResolver.getCacheKey(player), isLocalPlayer);
    }

    record PolicyInput(View view, boolean localPlayer, boolean firstPersonCamera,
                       boolean renderDesktopBody, boolean localVr, boolean vanillaModel, boolean ysmActive) {}

    /** Only the local eye applies the first-person body settings. */
    static PlayerMixinDelegate.RenderAction resolvePolicy(PolicyInput input) {
        if (input.view == View.WORLD) {
            if (input.localPlayer && input.firstPersonCamera && !input.renderDesktopBody && !input.localVr)
                return PlayerMixinDelegate.RenderAction.SKIP_LOCAL_BODY;
            if (input.localPlayer && input.renderDesktopBody && (input.vanillaModel || input.ysmActive))
                return PlayerMixinDelegate.RenderAction.CANCEL;
        }
        if (input.vanillaModel || input.ysmActive) return PlayerMixinDelegate.RenderAction.FALLTHROUGH;
        return null;
    }

    private static boolean shouldUseVanillaRenderer(String selectedModel, AbstractClientPlayer player) {
        return selectedModel == null
                || selectedModel.isEmpty()
                || UIConstants.DEFAULT_MODEL_NAME.equals(selectedModel)
                || player.isSpectator();
    }
}
