package com.shiroha.mmdskin.neoforge.register;

import com.shiroha.mmdskin.multiplayer.model.ModelRelayPayload;
import com.shiroha.mmdskin.multiplayer.model.ModelSharingClient;
import com.shiroha.mmdskin.bonesync.BoneSyncManager;
import com.shiroha.mmdskin.config.UIConstants;
import com.shiroha.mmdskin.debug.client.PerformanceHud;
import com.shiroha.mmdskin.neoforge.YsmCompat;
import com.shiroha.mmdskin.neoforge.network.MmdSkinNetworkPack;
import com.shiroha.mmdskin.player.animation.PendingAnimSignalCache;
import com.shiroha.mmdskin.player.animation.AnimationStateManager;
import com.shiroha.mmdskin.player.runtime.MmdSkinRendererPlayerHelper;
import com.shiroha.mmdskin.renderer.runtime.model.MMDModelManager;
import com.shiroha.mmdskin.stage.application.StageSessionService;
import com.shiroha.mmdskin.stage.client.camera.MMDCameraController;
import com.shiroha.mmdskin.stage.client.sync.StageAnimSyncHelper;
import com.shiroha.mmdskin.ui.QuickModelSwitcher;
import com.shiroha.mmdskin.ui.config.ModelSelectorConfig;
import com.shiroha.mmdskin.ui.network.NetworkOpCode;
import com.shiroha.mmdskin.ui.network.PlayerModelSyncManager;
import com.shiroha.mmdskin.ui.wheel.ConfigWheelScreen;
import java.util.UUID;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.RemotePlayer;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RenderGuiEvent;
import net.neoforged.neoforge.event.entity.EntityLeaveLevelEvent;
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.network.PacketDistributor;

final class NeoForgeClientRuntimeHooks {
    private final KeyMapping keyConfigWheel;
    private final KeyMapping[] keyQuickModels;
    private final KeyMapping keyDesktopMenu;
    private final KeyMapping keyMirrorInteract;

    private boolean configWheelKeyWasDown;

    NeoForgeClientRuntimeHooks(KeyMapping keyConfigWheel, KeyMapping[] keyQuickModels, KeyMapping keyDesktopMenu, KeyMapping keyMirrorInteract) {
        this.keyConfigWheel = keyConfigWheel;
        this.keyQuickModels = keyQuickModels;
        this.keyDesktopMenu = keyDesktopMenu;
        this.keyMirrorInteract = keyMirrorInteract;
    }

    @SubscribeEvent
    public void onClientTick(ClientTickEvent.Post event) {
        Minecraft minecraft = Minecraft.getInstance();
        com.shiroha.mmdskin.compat.vr.VrLinkedActions.tick();
        com.shiroha.mmdskin.ui.spatial.SpatialMenuHost.tickDesktopKey(keyDesktopMenu);
        com.shiroha.mmdskin.compat.vr.mirror.DesktopMirrorInput.tick(keyMirrorInteract,
                com.shiroha.mmdskin.config.ConfigManager.isDesktopMirrorDirectInteraction());
        var connection = minecraft.getConnection();
        ModelSharingClient.tick(connection != null && connection.hasChannel(ModelRelayPayload.TYPE), PacketDistributor::sendToServer);
        if (minecraft.player == null) return;

        MMDModelManager.tick();
        StageAnimSyncHelper.tickPending();
        AnimationStateManager.tickHiddenLocalAction(minecraft.player);
        BoneSyncManager.tickLocal(connection != null && connection.hasChannel(MmdSkinNetworkPack.TYPE), YsmCompat::isYsmActive);

        if (minecraft.screen == null || minecraft.screen instanceof ConfigWheelScreen) {
            boolean keyDown = keyConfigWheel.isDown();
            if (keyDown && !configWheelKeyWasDown) {
                minecraft.setScreen(new ConfigWheelScreen(keyConfigWheel));
            }
            configWheelKeyWasDown = keyDown;
        } else {
            configWheelKeyWasDown = false;
        }

        if (minecraft.screen == null) {
            for (int i = 0; i < keyQuickModels.length; i++) {
                while (keyQuickModels[i].consumeClick()) {
                    QuickModelSwitcher.switchToSlot(i);
                }
            }
        }
    }

    @SubscribeEvent
    public void onPlayerLoggedIn(ClientPlayerNetworkEvent.LoggingIn event) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.player == null) {
            return;
        }

        String selectedModel = ModelSelectorConfig.getInstance().getPlayerModel(minecraft.player.getName().getString());
        if (selectedModel != null
            && !selectedModel.isEmpty()
            && !selectedModel.equals(UIConstants.DEFAULT_MODEL_NAME)) {
            PlayerModelSyncManager.broadcastLocalModelSelection(minecraft.player.getUUID(), selectedModel);
        }
        NeoForgeClientNetworkBindings.send(MmdSkinNetworkPack.withAnimId(NetworkOpCode.REQUEST_ALL_MODELS, minecraft.player.getUUID(), ""));
    }

    @SubscribeEvent
    public void onEntityLeave(EntityLeaveLevelEvent event) {
        if (event.getEntity() instanceof RemotePlayer remote) {
            BoneSyncManager.removeRemote(remote.getUUID());
            PendingAnimSignalCache.remove(remote.getUUID());
        }
    }

    @SubscribeEvent
    public void onClientCommands(net.neoforged.neoforge.client.event.RegisterClientCommandsEvent event) {
        ModelSharingClient.registerCommands(event.getDispatcher());
    }

    @SubscribeEvent
    public void onPlayerLoggedOut(ClientPlayerNetworkEvent.LoggingOut event) {
        ModelSharingClient.disconnect();
        MMDCameraController.getInstance().exitStageMode();
        PlayerModelSyncManager.onDisconnect();
        MmdSkinRendererPlayerHelper.onDisconnect();
        BoneSyncManager.onDisconnect();
        StageSessionService.getInstance().onDisconnect();
    }

    @SubscribeEvent
    public void onPlayerDeath(LivingDeathEvent event) {
        exitStageModeIfLocalPlayer(event.getEntity().getUUID());
    }

    @SubscribeEvent
    public void onPlayerRespawn(PlayerEvent.PlayerRespawnEvent event) {
        exitStageModeIfLocalPlayer(event.getEntity().getUUID());
    }

    @SubscribeEvent
    public void onRenderGui(RenderGuiEvent.Post event) {
        PerformanceHud.render(event.getGuiGraphics());
    }

    private void exitStageModeIfLocalPlayer(UUID playerId) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.player == null || !playerId.equals(minecraft.player.getUUID())) {
            return;
        }
        MMDCameraController controller = MMDCameraController.getInstance();
        if (controller.isInStageMode()) {
            controller.exitStageMode();
        }
    }
}
