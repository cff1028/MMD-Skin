package com.shiroha.mmdskin.multiplayer.model;

import com.shiroha.mmdskin.asset.catalog.ModelInfo;
import com.shiroha.mmdskin.config.PathConstants;
import com.shiroha.mmdskin.config.UIConstants;
import com.shiroha.mmdskin.renderer.runtime.model.MMDModelManager;
import com.shiroha.mmdskin.ui.config.ModelSelectorConfig;
import com.shiroha.mmdskin.ui.network.PlayerModelSyncManager;
import net.minecraft.client.Minecraft;
import org.apache.logging.log4j.LogManager;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;

import static com.shiroha.mmdskin.multiplayer.model.ModelRelayPayload.*;

/** Mutable session state belongs to the client thread. One ordered worker owns package and cache I/O. */
public final class ClientModelTransfers {
    private static final ExecutorService IO = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "MMD-ModelSharing"); t.setDaemon(true); return t;
    });
    private static final Map<String, Remote> remotes = new LinkedHashMap<>();
    private static final class Remote {
        final Offer offer;
        ModelInfo model;
        boolean checked, failed, busy, installedOnly;
        Path partial;
        int offset, retries, idleTicks;
        Remote(Offer offer) { this.offer = offer; checked = offer.preparing(); }
    }
    private record Upload(Offer offer, Path path, Set<UUID> readers) {}
    private static Remote active;
    private static Upload upload;
    private static String selection;
    private static long uploadVersion;
    private static Future<?> preparation;
    private static int maxBytes;
    private static Consumer<ModelRelayPayload> send;
    private ClientModelTransfers() {}

    private static ModelFileCache cache() {
        return new ModelFileCache(PathConstants.getSkinRootDir().toPath().resolve("MultiplayerCache"));
    }

    public static void enable(int limit, Consumer<ModelRelayPayload> sender) {
        maxBytes = Math.min(limit, HARD_LIMIT);
        send = sender;
    }

    public static void tick() {
        if (send == null) return;
        String name = ModelSharingClient.preferences().canUpload() ? ModelSelectorConfig.getInstance().getSelectedModel() : null;
        if (name != null && (!ModelPackage.validName(name) || UIConstants.DEFAULT_MODEL_NAME.equals(name))) name = null;
        if (!Objects.equals(selection, name)) {
            stopUpload();
            selection = name;
            if (name != null) {
                send.accept(Offer.preparing(name));
                prepareUpload(name, uploadVersion);
            }
        }
        if (active == null) {
            for (Remote r : remotes.values()) {
                if (!r.checked) { start(r); break; }
            }
        } else if (!active.busy && ++active.idleTicks >= 400) {
            if (++active.retries > 3) fail(active, new IOException("Timed out waiting for a model block"));
            else request(active);
        }
    }

    private static void prepareUpload(String name, long version) {
        int limit = maxBytes;
        preparation = submit(() -> {
            ModelInfo info = ModelInfo.findByFolderName(name);
            if (info == null) throw new IOException("Selected model is missing");
            Path source = Path.of(info.getFolderPath());
            if (!source.toRealPath().getParent().equals(PathConstants.getEntityPlayerDir().toPath().toRealPath()))
                throw new IOException("Selected model is outside EntityPlayer");
            var bundle = ModelFileCache.source(info, limit);
            Path path = Files.createTempFile("mmd-upload-", ".part");
            path.toFile().deleteOnExit();
            try (var out = Files.newOutputStream(path)) {
                var fingerprint = bundle.write(out);
                return new Upload(new Offer(SELF, name, fingerprint.hash(), fingerprint.size()), path, new HashSet<>());
            } catch (Exception e) { delete(path); throw e; }
        }, result -> {
            if (version != uploadVersion || !stillSharing(name)) { discard(result.path); return; }
            upload = result;
            send.accept(result.offer);
        }, e -> {
            if (version == uploadVersion) {
                send.accept(new Withdraw(SELF));
                report("upload_failed", name, e);
            }
        });
    }

    private static boolean stillSharing(String name) {
        return send != null && ModelSharingClient.preferences().canUpload()
                && name.equals(ModelSelectorConfig.getInstance().getSelectedModel());
    }

    static void stopUpload() {
        uploadVersion++;
        if (preparation != null) {
            preparation.cancel(true);
            preparation = null;
        }
        if (selection != null && send != null) send.accept(new Withdraw(SELF));
        selection = null;
        if (upload != null) {
            discard(upload.path);
            upload = null;
        }
    }

    static void receive(ModelRelayPayload packet) {
        if (send == null || Minecraft.getInstance().player == null) return;
        switch (packet) {
            case Offer p -> {
                if ((!p.preparing() && !ModelPackage.validOffer(p, maxBytes)) || p.peer().equals(Minecraft.getInstance().player.getUUID())) return;
                String key = p.peer().toString();
                Remote old = remotes.get(key);
                if (old != null && old.offer.equals(p)) return;
                if (old == null && remotes.size() >= 1024) return;
                if (old != null) remove(key);
                else MMDModelManager.forceReloadPlayerModels(key);
                Remote next = new Remote(p);
                next.installedOnly = old != null && old.installedOnly && old.offer.preparing() && old.offer.name().equals(p.name());
                remotes.put(key, next);
                PlayerModelSyncManager.onRemotePlayerModelReceived(p.peer(), p.name());
            }
            case Withdraw p -> remove(p.peer().toString());
            case Pull p -> provide(p);
            case Block p -> acceptBlock(p);
            case Queued p -> {
                if (active != null && !active.busy && active.offer.peer().equals(p.peer())
                        && active.offer.hash().equals(p.hash()) && active.offset == p.offset()) active.retries = 0;
            }
            default -> { }
        }
    }

    private static void provide(Pull p) {
        Upload source = upload;
        if (source == null || !stillSharing(source.offer.name()) || !source.offer.hash().equals(p.hash())
                || p.offset() < 0 || p.count() <= 0 || p.count() > CHUNK || p.offset() > source.offer.size() - p.count()) return;
        if (source.readers.size() >= 1024 || !source.readers.add(p.peer())) return;
        submit(() -> ModelPackage.readBlock(source.path, p.offset(), p.count()), bytes -> {
            source.readers.remove(p.peer());
            if (source == upload && stillSharing(source.offer.name())) send.accept(new Block(p.peer(), p.hash(), p.offset(), bytes));
        }, e -> {
            source.readers.remove(p.peer());
            if (source == upload) { stopUpload(); report("upload_failed", source.offer.name(), e); }
        });
    }

    private record Lookup(ModelInfo model, Path partial) {}

    private static void start(Remote r) {
        active = r;
        r.checked = r.busy = true;
        ModelFileCache store = cache();
        boolean installedOnly = r.installedOnly;
        submit(() -> {
            if (installedOnly) return new Lookup(store.findInstalled(r.offer, ModelInfo.scanModels()), null);
            ModelInfo model = store.find(r.offer, ModelInfo.scanModels());
            return model == null ? new Lookup(null, store.newDownload(r.offer.size())) : new Lookup(model, null);
        }, result -> {
            if (active != r) { discard(result.partial); return; }
            if (result.model != null) { ready(r, result.model); return; }
            if (installedOnly) { r.failed = true; active = null; return; }
            r.partial = result.partial;
            request(r);
        }, e -> fail(r, e));
    }

    private static void request(Remote r) {
        r.busy = false;
        r.idleTicks = 0;
        send.accept(new Request(r.offer.peer(), r.offer.hash(), r.offset));
    }

    private static void acceptBlock(Block p) {
        Remote r = active;
        if (r == null || r.busy || !r.offer.peer().equals(p.peer()) || !r.offer.hash().equals(p.hash())
                || r.offset != p.offset() || p.bytes().length == 0 || p.bytes().length > CHUNK
                || p.bytes().length > r.offer.size() - r.offset) return;
        r.busy = true;
        int next = r.offset + p.bytes().length;
        Path partial = r.partial;
        ModelFileCache store = cache();
        submit(() -> {
            Files.write(partial, p.bytes(), StandardOpenOption.APPEND);
            return next == r.offer.size() ? store.install(partial, r.offer) : null;
        }, model -> {
            if (active != r) return;
            r.offset = next;
            r.retries = 0;
            if (model == null) request(r);
            else ready(r, model);
        }, e -> fail(r, e));
    }

    private static void ready(Remote r, ModelInfo info) {
        r.model = info;
        r.offset = r.offer.size();
        discard(r.partial);
        r.partial = null;
        active = null;
    }

    private static void fail(Remote r, Exception e) {
        if (active != r) return;
        discard(r.partial);
        r.partial = null;
        r.failed = true;
        active = null;
        report("download_failed", r.offer.name(), e);
    }

    private static Remote forModel(String name, String key) {
        Remote r = remotes.get(key.startsWith("inventory_preview_") ? key.substring("inventory_preview_".length()) : key);
        return r != null && r.offer.name().equals(name) ? r : null;
    }

    public static ModelInfo resolve(String name, String key) {
        Remote r = forModel(name, key);
        return r == null ? ModelInfo.findByFolderName(name) : r.failed ? null : r.model;
    }

    public static void nativeLoadFailed(String name, String key) {
        Remote r = forModel(name, key);
        if (r != null && !r.failed && r.model != null) {
            r.failed = true;
            ModelSharingClient.message("download_failed", name);
        }
    }

    public static boolean hasOffer(String name, String key) { return forModel(name, key) != null; }

    public static int progress(UUID player) {
        Remote r = remotes.get(player.toString());
        if (r == null || r.failed || (r.installedOnly && r.model == null)) return -1;
        if (r.offer.preparing()) return 0;
        if (r.model != null && MMDModelManager.getLoadedModel(r.offer.name(), player.toString()) != null) return -1;
        return Math.min(99, (int)(r.offset * 100L / r.offer.size()));
    }

    static void selectionChanged(UUID owner, String name) {
        Remote r = remotes.get(owner.toString());
        if (r != null && !r.offer.name().equals(name)) remove(owner.toString());
    }

    static void left(UUID owner) {
        remove(owner.toString());
        PlayerModelSyncManager.onPlayerLeave(owner);
    }

    private static void remove(String key) {
        Remote r = remotes.remove(key);
        if (r == null) return;
        if (active == r) active = null;
        discard(r.partial);
        MMDModelManager.forceReloadPlayerModels(key);
    }

    public static void clearCache() {
        for (var entry : remotes.entrySet()) {
            Remote r = entry.getValue();
            if (r.model != null && !isCached(Path.of(r.model.getFolderPath()))) continue;
            if (active == r) active = null;
            discard(r.partial);
            Remote local = new Remote(r.offer);
            local.installedOnly = true;
            entry.setValue(local);
            MMDModelManager.forceReloadPlayerModels(r.offer.peer().toString());
        }
        var store = cache();
        submit(() -> { store.clear(); return true; }, ignored -> ModelSharingClient.message("cache_cleared"),
                e -> report("cache_failed", "", e));
    }

    public static boolean isCached(Path directory) {
        return directory.toAbsolutePath().normalize().startsWith(PathConstants.getSkinRootDir().toPath()
                .toAbsolutePath().normalize().resolve("MultiplayerCache"));
    }

    public static void disconnect() {
        send = null;
        stopUpload();
        for (String key : List.copyOf(remotes.keySet())) remove(key);
    }

    private static <T> Future<?> submit(Callable<T> work, Consumer<T> done, Consumer<Exception> failure) {
        Minecraft mc = Minecraft.getInstance();
        return IO.submit(() -> {
            try { T result = work.call(); mc.execute(() -> done.accept(result)); }
            catch (Exception e) { mc.execute(() -> failure.accept(e)); }
        });
    }

    private static void discard(Path path) { if (path != null) IO.execute(() -> delete(path)); }
    private static void delete(Path path) {
        try { Files.deleteIfExists(path); }
        catch (IOException e) { LogManager.getLogger().warn("Cannot delete model transfer temporary file {}", path, e); }
    }

    private static void report(String key, String name, Exception e) {
        LogManager.getLogger().warn("Model sharing: {} ({})", key, name, e);
        ModelSharingClient.message(key, name);
    }
}
