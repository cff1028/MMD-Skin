package com.shiroha.mmdskin.multiplayer.model;

import io.netty.buffer.Unpooled;
import net.minecraft.network.FriendlyByteBuf;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.util.*;
import static com.shiroha.mmdskin.multiplayer.model.ModelRelayPayload.*;
import static org.junit.jupiter.api.Assertions.*;

class ModelRelayTest {
    @TempDir Path temp;
    final UUID owner = UUID.randomUUID(), viewer = UUID.randomUUID(), stranger = UUID.randomUUID();
    final String hash = "a".repeat(64);
    long clock;
    final List<Delivery> log = new ArrayList<>();
    record Delivery(UUID to, ModelRelayPayload packet) {}

    ModelRelayServer relay(boolean enabled, int max, int rate) {
        return new ModelRelayServer(new ModelRelayConfig(enabled, max, rate), (id, p) -> log.add(new Delivery(id, p)), () -> clock);
    }

    void tick(ModelRelayServer relay) { clock += 50_000_000; relay.tick(); }

    @Test void defaultFilesAndExplicitConsentAreIndependentOfReceiving() throws Exception {
        Path config = temp.resolve(ModelRelayConfig.FILE);
        var cfg = ModelRelayConfig.read(config);
        assertFalse(cfg.enabled());
        assertEquals(64 * 1024 * 1024, cfg.maxBytes());
        assertTrue(Files.readString(config).contains("permission to redistribute"));
        Files.writeString(config, "forwardModels=true\nmaxModelMiB=3\nsyncKiBPerSecond=9\n");
        assertEquals(new ModelRelayConfig(true, 3*1024*1024, 9*1024), ModelRelayConfig.read(config));
        Files.writeString(config, "forwardModels=true\nmaxModelMiB=9999\n");
        assertFalse(ModelRelayConfig.read(config).enabled());
        Path client = temp.resolve("model-sharing.properties");
        var prefs = new ModelSharingPreferences(client);
        assertFalse(prefs.canUpload());
        Files.writeString(client, "uploadMyModel=true\n");
        prefs = new ModelSharingPreferences(client);
        assertTrue(prefs.needsConsent());
        assertFalse(prefs.canUpload());
        prefs.hideNotice(true);
        prefs.decide(true);
        prefs = new ModelSharingPreferences(client);
        assertTrue(prefs.canUpload());
        assertTrue(prefs.hidesHostNotice());
        assertFalse(prefs.hidesUploadNotice());
        prefs.hideNotice(false);
        prefs.decide(false);
        assertFalse(new ModelSharingPreferences(client).canUpload());
        assertFalse(Files.readString(client).contains("acceptedDisclaimerVersion="));
    }

    @Test void disabledRelayRejectsFilesAndRequests() {
        var relay = relay(false, 4096, 1024);
        relay.receive(owner, new Hello()); relay.receive(viewer, new Hello());
        relay.receive(owner, new Offer(stranger, "模型", hash, 3000));
        relay.receive(viewer, new Request(owner, hash, 0));
        relay.tick();
        assertEquals(List.of(new Delivery(owner, new Policy(false, 4096)), new Delivery(viewer, new Policy(false, 4096))), log);
    }

    @Test void lateJoinNegotiationChecksIdentityAndChargesAggregateBudget() {
        var r = relay(true, 4096, 1024);
        var offer = new Offer(stranger, "模型", hash, 2500);
        r.receive(owner, new Hello()); r.receive(owner, offer);
        r.receive(viewer, new Hello()); r.receive(stranger, new Hello());
        assertTrue(log.contains(new Delivery(viewer, offer.from(owner))));
        assertTrue(log.contains(new Delivery(stranger, offer.from(owner))));
        log.clear();
        r.receive(viewer, new Request(owner, hash, 0)); r.receive(stranger, new Request(owner, hash, 0));
        for (int i=0; i<19; i++) tick(r);
        assertTrue(log.isEmpty());
        tick(r);
        assertEquals(List.of(new Delivery(owner, new Pull(viewer, hash, 0, 1024))), log);
        r.receive(stranger, new Block(viewer, hash, 0, new byte[1024]));
        r.receive(owner, new Block(viewer, hash, 0, new byte[1023]));
        assertEquals(1, log.size());
        byte[] bytes = new byte[1024];
        r.receive(owner, new Block(viewer, hash, 0, bytes));
        assertEquals(new Delivery(viewer, new Block(owner, hash, 0, bytes)), log.getLast());
        for (int i=0; i<20; i++) tick(r);
        assertEquals(new Delivery(owner, new Pull(stranger, hash, 0, 1024)), log.getLast());
        r.leave(owner);
        log.clear(); r.receive(owner, new Block(stranger, hash, 0, bytes)); r.tick();
        assertTrue(log.isEmpty());
    }

    @Test void invalidOffersAndWithdrawalsCannotTargetAnotherOwner() {
        var r = relay(true, 4096, 65536);
        r.receive(owner, new Hello()); r.receive(viewer, new Hello());
        log.clear();
        r.receive(owner, new Offer(SELF, "../Escape", hash, 20));
        r.receive(owner, new Offer(SELF, "name", hash, 4097));
        r.receive(owner, new Offer(SELF, "name", "unknown", 48));
        r.receive(stranger, new Offer(SELF, "name", hash, 48));
        assertTrue(log.isEmpty());
        r.receive(owner, new Offer(SELF, "name", hash, 48));
        r.receive(viewer, new Withdraw(owner));
        r.receive(viewer, new Request(owner, hash, 0)); tick(r);
        assertEquals(new Delivery(owner, new Pull(viewer, hash, 0, 48)), log.getLast());
        r.receive(owner, new Withdraw(SELF));
        assertEquals(new Delivery(viewer, new Withdraw(owner)), log.getLast());
        int before=log.size(); r.receive(owner, new Block(viewer, hash, 0, new byte[48]));
        assertEquals(before, log.size());
    }

    @Test void codecRoundTripsBoundedPayloads() {
        for (var packet : List.of(new Hello(), new Policy(true, HARD_LIMIT), new Offer(owner, "铃", hash, 8192),
                new Withdraw(owner), new Request(owner, hash, 12), new Pull(viewer, hash, 12, 21),
                new Queued(owner, hash, 12), new Left(owner), Offer.preparing("铃"))) {
            var buf = new FriendlyByteBuf(Unpooled.buffer());
            try { CODEC.encode(buf, packet); assertEquals(packet, CODEC.decode(buf)); assertFalse(buf.isReadable()); }
            finally { buf.release(); }
        }
        var buf = new FriendlyByteBuf(Unpooled.buffer());
        try {
            CODEC.encode(buf, new Block(viewer, hash, 9, new byte[CHUNK]));
            assertTrue(buf.readableBytes() < 32767);
            assertEquals(CHUNK, ((Block)CODEC.decode(buf)).bytes().length);
            CODEC.encode(buf, new Block(viewer, hash, 9, new byte[CHUNK+1]));
            assertThrows(RuntimeException.class, () -> CODEC.decode(buf));
        } finally { buf.release(); }
    }

    @Test void replacementRetiresOutstandingBlocksAndQueuedPeersSurviveLowRates() {
        var r = relay(true, 8192, 1024);
        r.receive(owner, new Hello());
        r.receive(owner, Offer.preparing("Avatar"));
        r.receive(viewer, new Hello());
        assertEquals(new Delivery(viewer, Offer.preparing("Avatar").from(owner)), log.getLast());
        r.receive(owner, new Offer(SELF, "Avatar", hash, 8192));
        var first = new Request(owner, hash, 0);
        r.receive(viewer, first);
        r.receive(viewer, first);
        assertEquals(new Delivery(viewer, new Queued(owner, hash, 0)), log.getLast());
        clock += 90_000_000_000L;
        r.tick();
        assertEquals(new Delivery(owner, new Pull(viewer, hash, 0, 1024)), log.getLast());
        r.receive(owner, Offer.preparing("Other"));
        int before = log.size();
        r.receive(owner, new Block(viewer, hash, 0, new byte[1024]));
        assertEquals(before, log.size());
        r.leave(owner);
        assertEquals(new Delivery(viewer, new Left(owner)), log.getLast());
    }
}
