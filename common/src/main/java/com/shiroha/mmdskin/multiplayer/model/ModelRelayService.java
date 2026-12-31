package com.shiroha.mmdskin.multiplayer.model;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import org.apache.logging.log4j.LogManager;
import java.util.function.BiConsumer;

public final class ModelRelayService {
    private static ModelRelayServer active;
    private ModelRelayService() {}

    public static void start(MinecraftServer server, BiConsumer<ServerPlayer, ModelRelayPayload> transport) {
        var file = server.getServerDirectory().resolve(ModelRelayConfig.FILE).toAbsolutePath().normalize();
        var config = ModelRelayConfig.read(file);
        active = new ModelRelayServer(config, (id, payload) -> {
            var player = server.getPlayerList().getPlayer(id);
            if (player != null) transport.accept(player, payload);
        });
        if (server.isDedicatedServer() && !config.enabled()) {
            LogManager.getLogger().info("Model forwarding is disabled. To enable it, set forwardModels=true in {} and restart the server.", file);
        }
    }

    public static void receive(ServerPlayer sender, ModelRelayPayload p) {
        if (active != null) active.receive(sender.getUUID(), p);
    }
    public static void leave(ServerPlayer player) { if (active != null) active.leave(player.getUUID()); }
    public static void tick() { if (active != null) active.tick(); }
    public static void stop() { active = null; }
}
