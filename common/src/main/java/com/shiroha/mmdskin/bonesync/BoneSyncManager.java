package com.shiroha.mmdskin.bonesync;

import com.shiroha.mmdskin.compat.vr.LocalPoseSampler;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.UUID;
import java.util.function.Predicate;

/** Both loaders call these entry points on the client thread. */
public final class BoneSyncManager {
    private static final Logger LOGGER = LogManager.getLogger();
    private static final RemotePoseCache REMOTE = new RemotePoseCache();
    private static boolean enabled = true;
    private static int ticksUntilSample;
    private static boolean wasSending;

    private BoneSyncManager() {}

    public static void setEnabled(boolean enable) { enabled = enable; }
    public static boolean isEnabled() { return enabled; }

    public static void tickLocal(boolean channelAvailable, Predicate<LocalPlayer> otherRendererActive) {
        REMOTE.expire(System.nanoTime());
        Minecraft mc = Minecraft.getInstance();
        var integrated = mc.getSingleplayerServer();
        if (!channelAvailable || mc.player == null || integrated != null && !integrated.isPublished()) {
            wasSending = false;
            ticksUntilSample = 0;
            return;
        }
        if (ticksUntilSample > 0 && enabled) {
            ticksUntilSample--;
            return;
        }
        ticksUntilSample = 1; // One sample every two client ticks.
        byte[] data = null;
        if (enabled) {
            try {
                PoseFrame frame = otherRendererActive.test(mc.player) ? null : LocalPoseSampler.sample(mc.player);
                if (frame != null) data = PoseFrameCodec.encode(frame);
            } catch (RuntimeException e) {
                LOGGER.debug("Could not sample the local avatar pose", e);
            }
        }
        if (data != null) {
            BoneSyncNetworkHandler.send(data);
        } else if (wasSending) {
            BoneSyncNetworkHandler.send(PoseFrameCodec.stopPacket());
        }
        wasSending = data != null;
    }

    public static void receive(UUID id, byte[] payload) { REMOTE.receive(id, payload, System.nanoTime()); }
    public static PoseFrame remote(UUID id, String modelName) { return REMOTE.get(id, modelName, System.nanoTime()); }
    public static void removeRemote(UUID id) { REMOTE.remove(id); }

    public static void onDisconnect() {
        REMOTE.clear();
        ticksUntilSample = 0;
        wasSending = false;
    }
}
