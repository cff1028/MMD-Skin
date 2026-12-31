package com.shiroha.mmdskin.fabric.network;

import com.shiroha.mmdskin.bonesync.BoneSyncManager;
import com.shiroha.mmdskin.player.animation.PendingAnimSignalCache;
import com.shiroha.mmdskin.ui.network.NetworkOpCode;
import com.shiroha.mmdskin.ui.network.PlayerModelSyncManager;
import java.util.UUID;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.Minecraft;

public class MmdSkinNetworkPack {
    public static void sendToServer(int opCode, UUID playerUUID, int arg0) {
        if (!ClientPlayNetworking.canSend(MmdSkinPayload.TYPE)) return;
        ClientPlayNetworking.send(MmdSkinPayload.createInt(opCode, playerUUID, arg0));
    }

    public static void sendBinaryToServer(int opCode, UUID playerUUID, byte[] data) {
        if (!ClientPlayNetworking.canSend(MmdSkinPayload.TYPE)) return;
        ClientPlayNetworking.send(MmdSkinPayload.createBinary(opCode, playerUUID, data));
    }

    public static void sendToServer(int opCode, UUID playerUUID, String animId) {
        if (!ClientPlayNetworking.canSend(MmdSkinPayload.TYPE)) return;
        ClientPlayNetworking.send(MmdSkinPayload.createString(opCode, playerUUID, animId));
    }

    public static void handlePayload(MmdSkinPayload payload) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) {
            return;
        }

        int opCode = payload.opCode();
        UUID playerUUID = payload.playerUUID();
        if (opCode == NetworkOpCode.STAGE_MULTI) {
            com.shiroha.mmdskin.stage.client.StageClientPacketHandler.getInstance().handle(playerUUID, payload.stringArg());
            return;
        }
        if (playerUUID.equals(mc.player.getUUID()) || mc.level == null) {
            return;
        }

        switch (opCode) {
            case NetworkOpCode.BONE_SYNC -> BoneSyncManager.receive(playerUUID, payload.binaryData());
            case NetworkOpCode.MODEL_SELECT -> PlayerModelSyncManager.onRemotePlayerModelReceived(playerUUID, payload.stringArg());
            case NetworkOpCode.CUSTOM_ANIM, NetworkOpCode.MORPH_SYNC ->
                PendingAnimSignalCache.receive(playerUUID, opCode, payload.stringArg());
            case NetworkOpCode.RESET_PHYSICS -> PendingAnimSignalCache.receive(playerUUID, opCode, "");
            default -> {
            }
        }
    }
}
