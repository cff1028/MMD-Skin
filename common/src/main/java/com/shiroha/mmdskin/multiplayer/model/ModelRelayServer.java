package com.shiroha.mmdskin.multiplayer.model;

import static com.shiroha.mmdskin.multiplayer.model.ModelRelayPayload.*;

import java.util.*;
import java.util.function.BiConsumer;
import java.util.function.LongSupplier;

/**
 * Server-thread state. Peers pull one bounded block at a time. The relay never stores a model on disk.
 */
public final class ModelRelayServer {
    private final ModelRelayConfig config;
    private final BiConsumer<UUID, ModelRelayPayload> send;
    private final Set<UUID> peers = new HashSet<>();
    private final Map<UUID, Offer> offers = new HashMap<>();
    private final Map<UUID, Request> waiting = new LinkedHashMap<>();
    private final Map<UUID, Grant> granted = new HashMap<>();
    private static final long SECOND = 1_000_000_000L;
    private final LongSupplier clock;
    private long previousTime, credit;
    private record Grant(UUID owner, Pull pull, long expires) {}

    public ModelRelayServer(ModelRelayConfig config, BiConsumer<UUID, ModelRelayPayload> send) {
        this(config, send, System::nanoTime);
    }

    ModelRelayServer(ModelRelayConfig config, BiConsumer<UUID, ModelRelayPayload> send, LongSupplier clock) {
        this.clock = clock;
        previousTime = clock.getAsLong();
        this.config = config;
        this.send = send;
    }

    public void receive(UUID sender, ModelRelayPayload packet) {
        if (packet instanceof Hello) {
            if (!peers.add(sender)) return;
            send.accept(sender, new Policy(config.enabled(), config.maxBytes()));
            if (config.enabled()) offers.values().forEach(p -> send.accept(sender, p));
            return;
        }
        if (!config.enabled() || !peers.contains(sender)) return;
        switch (packet) {
            case Offer p -> {
                if (!p.preparing() && !ModelPackage.validOffer(p, config.maxBytes())) return;
                Offer offer = p.from(sender);
                if (offer.equals(offers.get(sender))) return;
                cancelOwner(sender);
                offers.put(sender, offer);
                broadcast(sender, offer);
            }
            case Withdraw ignored -> withdraw(sender);
            case Request p -> {
                Offer offer = offers.get(p.peer());
                if (sender.equals(p.peer()) || offer == null || !offer.hash().equals(p.hash())
                        || p.offset() < 0 || p.offset() >= offer.size()) return;
                // A slow aggregate limit can keep a healthy request queued for several client timeouts.
                if (p.equals(waiting.put(sender, p))) send.accept(sender, new Queued(p.peer(), p.hash(), p.offset()));
            }
            case Block p -> {
                Grant grant = granted.get(p.peer());
                if (grant == null || !sender.equals(grant.owner())) return;
                Pull pull = grant.pull();
                if (!pull.hash().equals(p.hash()) || pull.offset() != p.offset() || pull.count() != p.bytes().length) return;
                granted.remove(p.peer());
                send.accept(p.peer(), new Block(sender, p.hash(), p.offset(), p.bytes()));
            }
            default -> { }
        }
    }

    public void tick() {
        long now = clock.getAsLong();
        granted.values().removeIf(g -> now - g.expires() >= 0);
        // Reserve bytes at grant time. Idle credit is capped at one second, independent of game tick speed.
        long elapsed = Math.clamp(now - previousTime, 0L, SECOND);
        previousTime = now;
        credit = Math.min(credit + elapsed * config.bytesPerSecond(), SECOND * config.bytesPerSecond());
        for (var it = waiting.entrySet().iterator(); it.hasNext();) {
            var entry = it.next();
            UUID viewer = entry.getKey();
            if (granted.containsKey(viewer)) continue;
            Request request = entry.getValue();
            int count = Math.min(Math.min(CHUNK, config.bytesPerSecond()), offers.get(request.peer()).size() - request.offset());
            long cost = count * SECOND;
            if (credit < cost) break;
            credit -= cost;
            it.remove();
            Pull pull = new Pull(viewer, request.hash(), request.offset(), count);
            granted.put(viewer, new Grant(request.peer(), pull, now + 10 * SECOND));
            send.accept(request.peer(), pull);
        }
    }

    public void leave(UUID player) {
        if (!peers.remove(player)) return;
        waiting.remove(player);
        granted.remove(player);
        cancelOwner(player);
        offers.remove(player);
        broadcast(player, new Left(player));
    }

    private void withdraw(UUID owner) {
        cancelOwner(owner);
        if (offers.remove(owner) != null) broadcast(owner, new Withdraw(owner));
    }

    private void cancelOwner(UUID owner) {
        waiting.values().removeIf(p -> p.peer().equals(owner));
        granted.values().removeIf(g -> g.owner().equals(owner));
    }

    private void broadcast(UUID owner, ModelRelayPayload packet) {
        for (UUID peer : peers) if (!owner.equals(peer)) send.accept(peer, packet);
    }
}
