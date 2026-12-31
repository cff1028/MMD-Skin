package com.shiroha.mmdskin.neoforge.register;

import com.shiroha.mmdskin.multiplayer.model.ModelRelayPayload;
import com.shiroha.mmdskin.multiplayer.model.ModelRelayService;
import com.shiroha.mmdskin.multiplayer.model.ModelSharingClient;
import com.shiroha.mmdskin.MmdSkin;
import com.shiroha.mmdskin.neoforge.network.MmdSkinNetworkPack;
import com.shiroha.mmdskin.neoforge.stage.NeoForgeStageSessionRegistry;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;

public class MmdSkinRegisterCommon {
    public static final ResourceLocation CHANNEL_ID = ResourceLocation.fromNamespaceAndPath(MmdSkin.MOD_ID, "network_pack");
    
    public static void Register() {
        NeoForge.EVENT_BUS.addListener(MmdSkinRegisterCommon::onPlayerLoggedOut);
        NeoForge.EVENT_BUS.addListener((net.neoforged.neoforge.event.server.ServerStartedEvent event) ->
                ModelRelayService.start(event.getServer(), net.neoforged.neoforge.network.PacketDistributor::sendToPlayer));
        NeoForge.EVENT_BUS.addListener((net.neoforged.neoforge.event.tick.ServerTickEvent.Post event) -> ModelRelayService.tick());
        NeoForge.EVENT_BUS.addListener((net.neoforged.neoforge.event.server.ServerStoppedEvent event) -> ModelRelayService.stop());
    }
    
    public static void onRegisterPayloadHandlers(RegisterPayloadHandlersEvent event) {
        PayloadRegistrar registrar = event.registrar(MmdSkin.MOD_ID);
        registrar = registrar.optional();
        registrar.playBidirectional(ModelRelayPayload.TYPE, ModelRelayPayload.CODEC, (packet, ctx) -> {
            if (ctx.player() instanceof ServerPlayer player) ModelRelayService.receive(player, packet);
            else ModelSharingClient.receive(packet);
        });
        registrar.playBidirectional(
            MmdSkinNetworkPack.TYPE,
            MmdSkinNetworkPack.STREAM_CODEC,
            MmdSkinNetworkPack::handle
        );
    }

    private static void onPlayerLoggedOut(PlayerEvent.PlayerLoggedOutEvent event) {
        if (event.getEntity() instanceof ServerPlayer player && player.getServer() != null) {
            ModelRelayService.leave(player);
            NeoForgeStageSessionRegistry.getInstance().onPlayerDisconnect(player.getServer(), player);
        }
    }
}
