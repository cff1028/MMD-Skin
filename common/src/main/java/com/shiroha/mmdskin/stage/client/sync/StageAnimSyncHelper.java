package com.shiroha.mmdskin.stage.client.sync;

import com.shiroha.mmdskin.NativeFunc;
import com.shiroha.mmdskin.config.PathConstants;
import com.shiroha.mmdskin.stage.client.camera.MMDCameraController;
import com.shiroha.mmdskin.renderer.runtime.model.MMDModelManager;
import com.shiroha.mmdskin.player.runtime.MmdSkinRendererPlayerHelper;
import com.shiroha.mmdskin.player.model.PlayerModelResolver;
import com.shiroha.mmdskin.player.animation.PendingAnimSignalCache;
import com.shiroha.mmdskin.stage.application.StageSessionService;
import com.shiroha.mmdskin.stage.domain.model.StageDescriptor;
import net.minecraft.world.entity.player.Player;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

public final class StageAnimSyncHelper {

    private static final Logger logger = LogManager.getLogger();

    private record ActiveStage(UUID sessionId, MMDModelManager.Model model, long animation) {}
    private static final Map<UUID, ActiveStage> activeStages = new ConcurrentHashMap<>();
    private static final Map<UUID, PendingStageAnim> pendingAnims = new ConcurrentHashMap<>();
    private static final int MAX_RETRY_TICKS = 100;

    private record PendingStageAnim(UUID sessionId, StageDescriptor descriptor, int ticksWaited) {
        private PendingStageAnim nextTick() {
            return new PendingStageAnim(sessionId, descriptor, ticksWaited + 1);
        }
    }

    private StageAnimSyncHelper() {
    }

    public static void startStageAnim(UUID playerId, UUID sessionId, Player player, StageDescriptor descriptor) {
        if (playerId == null || sessionId == null || descriptor == null || !descriptor.isValid()) {
            return;
        }

        PlayerModelResolver.Result resolved = PlayerModelResolver.resolve(player);
        if (resolved == null) {
            pendingAnims.put(playerId, new PendingStageAnim(sessionId, descriptor.copy(), 0));
            return;
        }

        pendingAnims.remove(playerId);
        applyStageAnim(sessionId, player, resolved, descriptor);
    }

    public static void endStageAnim(Player player) {
        if (player == null) {
            return;
        }
        // The camera controller owns this local model separately from received stage animations.
        endStageAnim(player.getUUID());
        PlayerModelResolver.Result resolved = PlayerModelResolver.resolve(player);
        if (resolved != null) {
            MmdSkinRendererPlayerHelper.resetModelAnimationState(player, resolved.model());
        }
    }

    public static void endStageAnim(UUID playerUUID) {
        if (playerUUID == null) {
            return;
        }
        pendingAnims.remove(playerUUID);
        cleanupRemoteStageAnim(playerUUID);
    }

    public static void tickPending() {
        if (pendingAnims.isEmpty() && activeStages.isEmpty()) {
            return;
        }

        net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
        if (mc.level == null) {
            return;
        }

        StageSessionService session = StageSessionService.getInstance();
        UUID sessionId = session.getSessionId();
        for (var entry : activeStages.entrySet()) {
            if (!entry.getValue().sessionId().equals(sessionId) || entry.getValue().model().model.getModelHandle() == 0
                    || session.getMemberState(entry.getKey()) == null) {
                cleanupRemoteStageAnim(entry.getKey());
            }
        }
        pendingAnims.keySet().removeIf(id -> session.getMemberState(id) == null);
        retryPending(sessionId, mc.level::getPlayerByUUID);
    }

    static void retryPending(UUID sessionId, Function<UUID, Player> findPlayer) {
        var it = pendingAnims.entrySet().iterator();
        while (it.hasNext()) {
            var entry = it.next();
            UUID playerId = entry.getKey();
            PendingStageAnim pending = entry.getValue();
            if (!pending.sessionId().equals(sessionId)) {
                it.remove();
                continue;
            }
            PendingStageAnim next = pending.nextTick();
            if (next.ticksWaited() > MAX_RETRY_TICKS) {
                logger.warn("[舞台同步] 玩家 {} 模型加载超时，放弃重试", playerId);
                it.remove();
                continue;
            }

            Player player = findPlayer.apply(playerId);
            PlayerModelResolver.Result resolved = PlayerModelResolver.resolve(player);
            if (resolved != null) {
                it.remove();
                applyStageAnim(sessionId, player, resolved, pending.descriptor());
                logger.info("[舞台同步] 玩家 {} 模型加载完成，已应用舞台动画", player.getName().getString());
            } else {
                entry.setValue(next);
            }
        }
    }

    public static void syncAllRemoteStageFrame(float frame) {
        if (activeStages.isEmpty()) {
            return;
        }
        NativeFunc nf = NativeFunc.GetInst();
        for (ActiveStage stage : activeStages.values()) {
            long modelHandle = stage.model().model.getModelHandle();
            if (modelHandle != 0 && stage.model().entityData.playStageAnim) {
                nf.SeekLayer(modelHandle, 0, frame);
            }
        }
    }

    public static void syncLocalStageFrame(float frame) {
        net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
        if (mc.player == null) {
            return;
        }
        PlayerModelResolver.Result resolved = PlayerModelResolver.resolve(mc.player);
        if (resolved == null || !resolved.model().entityData.playStageAnim) {
            return;
        }
        long modelHandle = resolved.model().model.getModelHandle();
        if (modelHandle != 0) {
            NativeFunc.GetInst().SeekLayer(modelHandle, 0, frame);
        }
    }

    public static void onDisconnect() {
        pendingAnims.clear();
        activeStages.keySet().forEach(StageAnimSyncHelper::cleanupRemoteStageAnim);
    }

    private static void applyStageAnim(UUID sessionId, Player player, PlayerModelResolver.Result resolved, StageDescriptor descriptor) {
        UUID playerUUID = player.getUUID();
        cleanupRemoteStageAnim(playerUUID);
        PendingAnimSignalCache.applyPending(player, resolved.model());

        File stageDir = new File(PathConstants.getStageAnimDir(), descriptor.getPackName());
        if (!stageDir.exists() || !stageDir.isDirectory()) {
            logger.warn("[舞台同步] 本地没有舞台包: {}", descriptor.getPackName());
            return;
        }

        long mergedAnim = loadAndMergeAnimations(stageDir, descriptor.getMotionFiles());
        if (mergedAnim == 0) {
            return;
        }

        MMDModelManager.Model modelData = resolved.model();
        NativeFunc nf = NativeFunc.GetInst();
        long modelHandle = modelData.model.getModelHandle();
        MmdSkinRendererPlayerHelper.startStageAnimation(modelData, mergedAnim);

        activeStages.put(playerUUID, new ActiveStage(sessionId, modelData, mergedAnim));

        MMDCameraController controller = MMDCameraController.getInstance();
        if (controller.isActive()) {
            nf.SeekLayer(modelHandle, 0, controller.getCurrentFrame());
        }
    }

    private static long loadAndMergeAnimations(File stageDir, List<String> motionFiles) {
        if (motionFiles == null || motionFiles.isEmpty()) {
            return 0;
        }

        NativeFunc nf = NativeFunc.GetInst();
        List<Long> loadedAnims = new ArrayList<>();

        String firstFile = new File(stageDir, motionFiles.get(0)).getAbsolutePath();
        long mergedAnim = nf.LoadAnimation(0, firstFile);
        if (mergedAnim == 0) {
            logger.warn("[舞台同步] VMD 加载失败: {}", firstFile);
            return 0;
        }
        loadedAnims.add(mergedAnim);

        for (int i = 1; i < motionFiles.size(); i++) {
            String filePath = new File(stageDir, motionFiles.get(i)).getAbsolutePath();
            long tempAnim = nf.LoadAnimation(0, filePath);
            if (tempAnim != 0) {
                nf.MergeAnimation(mergedAnim, tempAnim);
                loadedAnims.add(tempAnim);
            }
        }

        for (int i = 1; i < loadedAnims.size(); i++) {
            nf.DeleteAnimation(loadedAnims.get(i));
        }

        return mergedAnim;
    }

    private static void cleanupRemoteStageAnim(UUID playerUUID) {
        ActiveStage stage = activeStages.remove(playerUUID);
        if (stage == null) return;
        if (stage.model().model.getModelHandle() != 0 && stage.model().entityData.playStageAnim) {
            MmdSkinRendererPlayerHelper.resetModelAnimationState(stage.model());
        }
        NativeFunc.GetInst().DeleteAnimation(stage.animation());
    }
}
