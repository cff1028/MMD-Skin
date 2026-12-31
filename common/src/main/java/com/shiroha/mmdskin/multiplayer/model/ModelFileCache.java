package com.shiroha.mmdskin.multiplayer.model;

import com.shiroha.mmdskin.asset.catalog.ModelInfo;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static com.shiroha.mmdskin.multiplayer.model.ModelRelayPayload.Offer;

final class ModelFileCache {
    private final Path root;
    ModelFileCache(Path root) { this.root = root.toAbsolutePath().normalize(); }

    static ModelPackage source(ModelInfo info, int max) throws IOException {
        return ModelPackage.inspect(Path.of(info.getFolderPath()), Path.of(info.getModelFilePath()), max);
    }

    Path newDownload(int size) throws IOException {
        Path staging = root.resolve(".incoming");
        verifyAncestry(staging);
        Files.createDirectories(staging);
        if (Files.getFileStore(staging).getUsableSpace() < size * 2L) throw new IOException("Insufficient space for the model");
        return Files.createTempFile(staging, "download-", ".part");
    }

    ModelInfo find(Offer offer, List<ModelInfo> installed) throws IOException {
        ModelInfo existing = findInstalled(offer, installed);
        if (existing != null) return existing;
        Path path = directory(offer);
        if (!Files.isDirectory(path.getParent(), NOFOLLOW_LINKS)) return null;
        ModelInfo cached = cachedMatch(path, offer);
        if (cached != null) return cached;
        // The display name belongs to the player. Another player may name the same package differently.
        try (var siblings = Files.newDirectoryStream(path.getParent())) {
            for (Path other : siblings) {
                if (other.equals(path) || !ModelPackage.validName(other.getFileName().toString())) continue;
                cached = cachedMatch(other, offer);
                if (cached != null) return cached;
            }
        }
        return null;
    }

    private ModelInfo cachedMatch(Path path, Offer offer) throws IOException {
        verifyAncestry(path);
        if (!Files.isDirectory(path, NOFOLLOW_LINKS)) return null;
        ModelInfo cached = ModelInfo.scanModelFolder(path.toFile());
        return matches(cached, offer) ? cached : null;
    }

    ModelInfo findInstalled(Offer offer, List<ModelInfo> installed) {
        // Check the matching name first. Identical installed packages also work under a different folder name.
        var candidates = new ArrayList<>(installed);
        candidates.sort(Comparator.comparing(info -> !info.getFolderName().equals(offer.name())));
        for (ModelInfo info : candidates) if (matches(info, offer)) return info;
        return null;
    }

    private boolean matches(ModelInfo info, Offer offer) {
        if (info == null || info.getFileSize() > offer.size()) return false;
        try {
            var bundle = source(info, offer.size());
            return bundle.size() == offer.size() && bundle.write(OutputStream.nullOutputStream()).hash().equals(offer.hash());
        } catch (IOException e) { return false; }
    }

    private Path directory(Offer offer) throws IOException {
        if (!ModelPackage.validOffer(offer, ModelRelayPayload.HARD_LIMIT)) throw new IOException("Invalid model descriptor");
        return root.resolve(offer.hash()).resolve(offer.name());
    }

    private void verifyAncestry(Path path) throws IOException {
        if (Files.notExists(root.getParent())) return;
        Path expectedRoot = root.getParent().toRealPath().resolve(root.getFileName());
        for (Path p = path; p != null && p.startsWith(root); p = p.getParent()) {
            if (Files.exists(p, NOFOLLOW_LINKS) && (!Files.isDirectory(p, NOFOLLOW_LINKS)
                    || !p.toRealPath().equals(expectedRoot.resolve(root.relativize(p))))) throw new IOException("Invalid model cache directory");
        }
    }

    ModelInfo install(Path archive, Offer offer) throws IOException {
        Path destination = directory(offer);
        verifyAncestry(destination);
        Files.createDirectories(destination.getParent());
        Path staging = Files.createTempDirectory(destination.getParent(), ".unpack-");
        try {
            ModelPackage.unpack(archive, staging, offer);
            if (Files.exists(destination, NOFOLLOW_LINKS)) ModelPackage.deleteTree(destination);
            try { Files.move(staging, destination, StandardCopyOption.ATOMIC_MOVE); }
            catch (AtomicMoveNotSupportedException e) { Files.move(staging, destination); }
            return Objects.requireNonNull(ModelInfo.scanModelFolder(destination.toFile()));
        } finally { ModelPackage.deleteTree(staging); }
    }

    void clear() throws IOException {
        verifyAncestry(root);
        ModelPackage.deleteTree(root);
    }
}
