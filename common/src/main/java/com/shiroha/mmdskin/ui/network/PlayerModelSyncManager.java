package com.shiroha.mmdskin.ui.network;

import com.shiroha.mmdskin.multiplayer.model.ModelSharingClient;
import com.shiroha.mmdskin.ui.config.ModelSelectorConfig;
import com.shiroha.mmdskin.player.animation.PendingAnimSignalCache;
import com.shiroha.mmdskin.stage.client.sync.StageAnimSyncHelper;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;

public class PlayerModelSyncManager {
    private static final Logger logger = LogManager.getLogger();

    private static final Map<UUID, String> remotePlayerModels = new ConcurrentHashMap<>();

    private static volatile BiConsumer<UUID, String> networkBroadcaster;

    public static void setNetworkBroadcaster(BiConsumer<UUID, String> broadcaster) {
        networkBroadcaster = broadcaster;
    }

    public static void broadcastLocalModelSelection(UUID playerUUID, String modelName) {
        if (networkBroadcaster != null) {
            networkBroadcaster.accept(playerUUID, modelName);
        } else {
        }
    }

    public static void onRemotePlayerModelReceived(UUID playerUUID, String modelName) {
        ModelSharingClient.onSelection(playerUUID, modelName);
        String previous = modelName == null || modelName.isEmpty()
                ? remotePlayerModels.remove(playerUUID)
                : remotePlayerModels.put(playerUUID, modelName);
        // The first selection may follow the action packet. Only a known change retires its target.
        if (previous != null && !previous.equals(modelName)) {
            PendingAnimSignalCache.remove(playerUUID);
            StageAnimSyncHelper.endStageAnim(playerUUID);
        }
    }

    public static String getPlayerModel(UUID playerUUID, String playerName, boolean isLocalPlayer) {
        if (isLocalPlayer) {

            return ModelSelectorConfig.getInstance().getPlayerModel(playerName);
        } else {

            String cachedModel = remotePlayerModels.get(playerUUID);
            if (cachedModel != null) {
                return cachedModel;
            }

            return ModelSelectorConfig.getInstance().getPlayerModel(playerName);
        }
    }

    public static void onPlayerLeave(UUID playerUUID) {
        if (remotePlayerModels.remove(playerUUID) != null) {
            logger.debug("清理离线玩家模型缓存: {}", playerUUID);
        }
    }

    public static void onDisconnect() {
        int count = remotePlayerModels.size();
        remotePlayerModels.clear();
    }

    public static Map<UUID, String> getAllRemotePlayerModels() {
        return new ConcurrentHashMap<>(remotePlayerModels);
    }
}
