package com.shiroha.mmdskin.multiplayer.model;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.shiroha.mmdskin.config.PathConstants;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import java.util.function.Consumer;

/**
 * Starts a session when joining remote multiplayer or publishing the current integrated server to LAN.
 */
public final class ModelSharingClient {
    private static ModelSharingPreferences prefs;
    private static Consumer<ModelRelayPayload> transport;
    private static boolean host, hello, policy, policyNotice, uploadNotice;
    private static int ticks;
    private ModelSharingClient() {}

    public static ModelSharingPreferences preferences() {
        if (prefs == null) prefs = new ModelSharingPreferences(PathConstants.getConfigRootDir().toPath().resolve("model-sharing.properties"));
        return prefs;
    }

    public static MutableComponent label(String key, Object... args) {
        return Component.translatable("mmdskin.model_sharing." + key, args);
    }

    public static void tick(boolean channel, Consumer<ModelRelayPayload> send) {
        var mc = Minecraft.getInstance();
        preferences();
        if (mc.player == null || mc.getConnection() == null) return;
        var local = mc.getSingleplayerServer();
        if (local != null && !local.isPublished()) return;
        host = local != null;
        transport = send;
        ticks++;
        if (channel && !hello) {
            hello = true;
            send.accept(new ModelRelayPayload.Hello());
        }
        if (!policy && ticks >= (hello ? 200 : 40)) disabledPolicy();
        if (!uploadNotice && !prefs.canUpload() && !prefs.needsConsent()) {
            uploadNotice = true;
            if (!prefs.hidesUploadNotice()) notice(false);
        }
        if (prefs.needsConsent() && mc.screen == null) mc.setScreen(consentScreen());
        ClientModelTransfers.tick();
    }

    public static void receive(ModelRelayPayload packet) {
        if (transport == null || !hello) return;
        if (packet instanceof ModelRelayPayload.Policy p) {
            if (policy) return;
            policy = true;
            if (p.enabled() && p.maxBytes() > 8) ClientModelTransfers.enable(p.maxBytes(), transport);
            else disabledPolicy();
        } else if (policy && packet instanceof ModelRelayPayload.Left left) {
            ClientModelTransfers.left(left.peer());
        } else if (policy) ClientModelTransfers.receive(packet);
    }

    private static void disabledPolicy() {
        if (policyNotice) return;
        policyNotice = true;
        if (host) { if (!prefs.hidesHostNotice()) notice(true); }
        else message("unsupported");
    }

    public static Screen consentScreen() {
        var mc = Minecraft.getInstance();
        Screen parent = mc.screen;
        return new ConfirmScreen(allow -> {
            preferences().decide(allow);
            if (!allow) ClientModelTransfers.stopUpload();
            mc.setScreen(parent);
        }, label("consent_title"), label("consent_body"), label("allow"), Component.translatable("gui.cancel"));
    }

    public static void disableUpload() {
        preferences().decide(false);
        ClientModelTransfers.stopUpload();
    }

    public static void message(String key, Object... args) {
        Minecraft.getInstance().gui.getChat().addMessage(label(key, args));
    }

    private static void notice(boolean forHost) {
        String kind = forHost ? "host" : "upload";
        var link = label("hide").withStyle(s -> s.withColor(ChatFormatting.AQUA).withUnderlined(true)
                .withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, "/mmdmodelnotice " + kind)));
        var text = forHost ? label("host_off", ModelRelayConfig.FILE) : label("upload_off");
        Minecraft.getInstance().gui.getChat().addMessage(text.append(" ").append(link));
    }

    public static <S> void registerCommands(CommandDispatcher<S> dispatcher) {
        var command = LiteralArgumentBuilder.<S>literal("mmdmodelnotice");
        for (String kind : new String[]{"host", "upload"}) {
            command.then(LiteralArgumentBuilder.<S>literal(kind).executes(ctx -> {
                preferences().hideNotice(kind.equals("host"));
                message("notice_hidden");
                return 1;
            }));
        }
        dispatcher.register(command);
    }

    public static void disconnect() {
        ClientModelTransfers.disconnect();
        transport = null;
        host = hello = policy = policyNotice = uploadNotice = false;
        ticks = 0;
    }

    public static void onSelection(java.util.UUID owner, String name) { ClientModelTransfers.selectionChanged(owner, name); }
}
