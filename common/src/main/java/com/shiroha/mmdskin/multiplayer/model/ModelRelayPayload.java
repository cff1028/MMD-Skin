package com.shiroha.mmdskin.multiplayer.model;

import io.netty.handler.codec.DecoderException;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

import java.util.UUID;

/** The peer in a request or block is the other endpoint. The relay supplies the authenticated source. */
public sealed interface ModelRelayPayload extends CustomPacketPayload {
    Type<ModelRelayPayload> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath("mmdskin", "model_sync_v1"));
    StreamCodec<FriendlyByteBuf, ModelRelayPayload> CODEC = StreamCodec.of(ModelRelayPayload::write, ModelRelayPayload::read);
    int CHUNK = 24 * 1024;
    int HARD_LIMIT = 512 * 1024 * 1024;
    UUID SELF = new UUID(0, 0);

    record Hello() implements ModelRelayPayload {}
    record Policy(boolean enabled, int maxBytes) implements ModelRelayPayload {}
    record Offer(UUID peer, String name, String hash, int size) implements ModelRelayPayload {
        Offer from(UUID owner) { return new Offer(owner, name, hash, size); }
        static Offer preparing(String name) { return new Offer(SELF, name, "", 0); }
        boolean preparing() { return size == 0 && hash.isEmpty() && ModelPackage.validName(name); }
    }
    record Withdraw(UUID peer) implements ModelRelayPayload {}
    record Request(UUID peer, String hash, int offset) implements ModelRelayPayload {}
    record Pull(UUID peer, String hash, int offset, int count) implements ModelRelayPayload {}
    record Block(UUID peer, String hash, int offset, byte[] bytes) implements ModelRelayPayload {}
    record Queued(UUID peer, String hash, int offset) implements ModelRelayPayload {}
    record Left(UUID peer) implements ModelRelayPayload {}

    @Override default Type<ModelRelayPayload> type() { return TYPE; }

    private static void write(FriendlyByteBuf buf, ModelRelayPayload packet) {
        switch (packet) {
            case Hello ignored -> buf.writeByte(0);
            case Policy p -> { buf.writeByte(1); buf.writeBoolean(p.enabled); buf.writeVarInt(p.maxBytes); }
            case Offer p -> {
                buf.writeByte(2); buf.writeUUID(p.peer); buf.writeUtf(p.name, 128);
                buf.writeUtf(p.hash, 64); buf.writeVarInt(p.size);
            }
            case Withdraw p -> { buf.writeByte(3); buf.writeUUID(p.peer); }
            case Request p -> { buf.writeByte(4); writeRange(buf, p.peer, p.hash, p.offset); }
            case Pull p -> { buf.writeByte(5); writeRange(buf, p.peer, p.hash, p.offset); buf.writeVarInt(p.count); }
            case Block p -> { buf.writeByte(6); writeRange(buf, p.peer, p.hash, p.offset); buf.writeByteArray(p.bytes); }
            case Queued p -> { buf.writeByte(7); writeRange(buf, p.peer, p.hash, p.offset); }
            case Left p -> { buf.writeByte(8); buf.writeUUID(p.peer); }
        }
    }

    private static void writeRange(FriendlyByteBuf buf, UUID peer, String hash, int offset) {
        buf.writeUUID(peer); buf.writeUtf(hash, 64); buf.writeVarInt(offset);
    }

    private static ModelRelayPayload read(FriendlyByteBuf buf) {
        return switch (buf.readUnsignedByte()) {
            case 0 -> new Hello();
            case 1 -> new Policy(buf.readBoolean(), buf.readVarInt());
            case 2 -> new Offer(buf.readUUID(), buf.readUtf(128), buf.readUtf(64), buf.readVarInt());
            case 3 -> new Withdraw(buf.readUUID());
            case 4 -> new Request(buf.readUUID(), buf.readUtf(64), buf.readVarInt());
            case 5 -> new Pull(buf.readUUID(), buf.readUtf(64), buf.readVarInt(), buf.readVarInt());
            case 6 -> new Block(buf.readUUID(), buf.readUtf(64), buf.readVarInt(), buf.readByteArray(CHUNK));
            case 7 -> new Queued(buf.readUUID(), buf.readUtf(64), buf.readVarInt());
            case 8 -> new Left(buf.readUUID());
            default -> throw new DecoderException("Unknown MMD model relay message");
        };
    }
}
