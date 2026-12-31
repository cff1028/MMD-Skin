package com.shiroha.mmdskin.player.animation;

import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import com.shiroha.mmdskin.expression.ExpressionSelectionCodec;
import com.shiroha.mmdskin.player.model.PlayerModelResolver;
import com.shiroha.mmdskin.player.runtime.MmdSkinRendererPlayerHelper;
import com.shiroha.mmdskin.player.sync.MorphSyncHelper;
import com.shiroha.mmdskin.renderer.runtime.model.MMDModelManager;
import com.shiroha.mmdskin.stage.client.sync.StageAnimSyncHelper;
import com.shiroha.mmdskin.ui.network.NetworkOpCode;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.player.Player;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.List;
import java.util.UUID;

/** Ordered, short-lived client-thread delivery while the sender's entity/model loads. */
public final class PendingAnimSignalCache {
    private static final Duration TTL = Duration.ofSeconds(30);
    private static final int MAX_SIGNALS_PER_PLAYER = 64;
    private static final Cache<UUID, ArrayDeque<Signal>> pending = CacheBuilder.newBuilder()
            .maximumSize(256).expireAfterAccess(TTL).build();

    record Signal(int opCode, String data, long receivedAt) {
        boolean expired(long now) {
            return now - receivedAt >= TTL.toNanos();
        }
    }

    private PendingAnimSignalCache() {}

    public static void receive(UUID playerId, int opCode, String data) {
        if (!isValid(opCode, data)) return;
        if (opCode != NetworkOpCode.MORPH_SYNC) StageAnimSyncHelper.endStageAnim(playerId);
        enqueue(playerId, opCode, data, System.nanoTime());
        Minecraft mc = Minecraft.getInstance();
        Player player = mc.level == null ? null : mc.level.getPlayerByUUID(playerId);
        PlayerModelResolver.Result resolved = PlayerModelResolver.resolve(player);
        if (resolved != null) applyPending(player, resolved.model());
    }

    static void enqueue(UUID playerId, int opCode, String data, long now) {
        ArrayDeque<Signal> signals = pending.asMap().computeIfAbsent(playerId, id -> new ArrayDeque<>());
        while (!signals.isEmpty() && (signals.getFirst().expired(now) || signals.size() >= MAX_SIGNALS_PER_PLAYER)) {
            signals.removeFirst();
        }
        // A VPD can update only some morphs. Preserve their arrival order until the model is ready.
        signals.addLast(new Signal(opCode, data, now));
    }

    static boolean isValid(int opCode, String data) {
        if (opCode == NetworkOpCode.RESET_PHYSICS) return true;
        if (data == null || data.isEmpty() || data.length() > 1024) return false;
        String name = switch (opCode) {
            case NetworkOpCode.CUSTOM_ANIM -> data;
            case NetworkOpCode.MORPH_SYNC -> ExpressionSelectionCodec.decode(data).value();
            default -> null;
        };
        if (opCode == NetworkOpCode.MORPH_SYNC && ExpressionSelectionCodec.RESET_TOKEN.equals(data)) return true;
        return name != null && !name.isEmpty() && !name.equals(".") && !name.equals("..")
                && name.indexOf('/') < 0 && name.indexOf('\\') < 0 && name.indexOf(':') < 0
                && name.chars().noneMatch(Character::isISOControl);
    }

    static List<Signal> consume(UUID playerId, long now) {
        ArrayDeque<Signal> signals = pending.asMap().remove(playerId);
        if (signals == null) return List.of();
        signals.removeIf(signal -> signal.expired(now));
        return List.copyOf(signals);
    }

    public static void applyPending(Player player, MMDModelManager.Model model) {
        for (Signal signal : consume(player.getUUID(), System.nanoTime())) {
            switch (signal.opCode()) {
                case NetworkOpCode.CUSTOM_ANIM -> {
                    if (!MmdSkinRendererPlayerHelper.playCustomAnimation(model, signal.data())
                            && model.entityData.playCustomAnim) {
                        MmdSkinRendererPlayerHelper.resetModelAnimationState(player, model);
                    }
                }
                case NetworkOpCode.RESET_PHYSICS -> MmdSkinRendererPlayerHelper.resetModelAnimationState(player, model);
                case NetworkOpCode.MORPH_SYNC -> MorphSyncHelper.applyRemoteMorph(model, player.getName().getString(), signal.data());
            }
        }
    }

    public static void remove(UUID playerId) {
        pending.invalidate(playerId);
    }

    public static void onDisconnect() {
        pending.invalidateAll();
    }
}
