package com.shiroha.mmdskin.fabric.register;

import com.shiroha.mmdskin.multiplayer.model.ModelRelayPayload;
import com.shiroha.mmdskin.multiplayer.model.ModelSharingClient;
import com.shiroha.mmdskin.bonesync.BoneSyncManager;
import com.shiroha.mmdskin.config.UIConstants;
import com.shiroha.mmdskin.debug.client.PerformanceHud;
import com.shiroha.mmdskin.fabric.YsmCompat;
import com.shiroha.mmdskin.fabric.network.MmdSkinNetworkPack;
import com.shiroha.mmdskin.fabric.network.MmdSkinPayload;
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
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientEntityEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.player.RemotePlayer;

final class FabricClientRuntimeHooks {
    private final KeyMapping keyConfigWheel;
    private final KeyMapping[] keyQuickModels;
    private final KeyMapping keyDesktopMenu;
    private final KeyMapping keyMirrorInteract;

    private boolean configWheelKeyWasDown;

    FabricClientRuntimeHooks(KeyMapping keyConfigWheel, KeyMapping[] keyQuickModels, KeyMapping keyDesktopMenu, KeyMapping keyMirrorInteract) {
        this.keyConfigWheel = keyConfigWheel;
        this.keyQuickModels = keyQuickModels;
        this.keyDesktopMenu = keyDesktopMenu;
        this.keyMirrorInteract = keyMirrorInteract;
    }

    void register(Minecraft minecraft) {
        ClientTickEvents.END_CLIENT_TICK.register(client -> onClientTick(minecraft));
        ClientPlayConnectionEvents.JOIN.register((handler, sender, client) -> client.execute(() -> onJoin(client)));
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> onDisconnect());
        ClientEntityEvents.ENTITY_UNLOAD.register((entity, level) -> {
            if (entity instanceof RemotePlayer) {
                BoneSyncManager.removeRemote(entity.getUUID());
                PendingAnimSignalCache.remove(entity.getUUID());
            }
        });
        HudRenderCallback.EVENT.register((graphics, tickDelta) -> PerformanceHud.render(graphics));
    }

    private void onClientTick(Minecraft minecraft) {
        com.shiroha.mmdskin.compat.vr.VrLinkedActions.tick();
        com.shiroha.mmdskin.ui.spatial.SpatialMenuHost.tickDesktopKey(keyDesktopMenu);
        com.shiroha.mmdskin.compat.vr.mirror.DesktopMirrorInput.tick(keyMirrorInteract,
                com.shiroha.mmdskin.config.ConfigManager.isDesktopMirrorDirectInteraction());
        LocalPlayer player = minecraft.player;
        ModelSharingClient.tick(player != null && ClientPlayNetworking.canSend(ModelRelayPayload.TYPE), ClientPlayNetworking::send);
        if (player == null) return;

        MMDModelManager.tick();
        StageAnimSyncHelper.tickPending();
        AnimationStateManager.tickHiddenLocalAction(player);
        BoneSyncManager.tickLocal(ClientPlayNetworking.canSend(MmdSkinPayload.TYPE), YsmCompat::isYsmActive);

        if (!player.isAlive()) {
            MMDCameraController controller = MMDCameraController.getInstance();
            if (controller.isInStageMode()) {
                controller.exitStageMode();
            }
        }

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

    private void onJoin(Minecraft minecraft) {
        LocalPlayer player = minecraft.player;
        if (player == null) {
            return;
        }

        String selectedModel = ModelSelectorConfig.getInstance().getPlayerModel(player.getName().getString());
        if (selectedModel != null
            && !selectedModel.isEmpty()
            && !selectedModel.equals(UIConstants.DEFAULT_MODEL_NAME)) {
            PlayerModelSyncManager.broadcastLocalModelSelection(player.getUUID(), selectedModel);
        }
        MmdSkinNetworkPack.sendToServer(NetworkOpCode.REQUEST_ALL_MODELS, player.getUUID(), "");
    }

    private void onDisconnect() {
        ModelSharingClient.disconnect();
        MMDCameraController.getInstance().exitStageMode();
        PlayerModelSyncManager.onDisconnect();
        MmdSkinRendererPlayerHelper.onDisconnect();
        BoneSyncManager.onDisconnect();
        StageSessionService.getInstance().onDisconnect();
    }
}
