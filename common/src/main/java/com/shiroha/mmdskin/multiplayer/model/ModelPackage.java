package com.shiroha.mmdskin.multiplayer.model;

import com.google.gson.JsonParser;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import java.util.regex.Pattern;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.*;

/** Canonical, uncompressed model bundle. All lengths include headers and are checked before writing. */
public final class ModelPackage {
    private static final int MAGIC = 0x4d4d4401, MAX_FILES = 4096, MAX_PATH = 512;
    private static final Pattern HASH = Pattern.compile("[0-9a-f]{64}");
    private static final Pattern DEVICE = Pattern.compile("(?i)(con|prn|aux|nul|com[1-9¹²³]|lpt[1-9¹²³])([.].*)?");
    private static final Set<String> MODELS = Set.of("pmx", "pmd", "vrm");
    private static final Set<String> ASSETS = Set.of("png", "jpg", "jpeg", "bmp", "tga", "dds", "spa", "sph",
            "gif", "webp", "tif", "tiff", "vmd", "vpd");
    public record Fingerprint(String hash, int size) {}
    private record Entry(Path source, String name, byte[] encoded, int size) {}
    private final List<Entry> entries;
    private final int size;

    private ModelPackage(List<Entry> entries, int size) {
        this.entries = entries;
        this.size = size;
    }

    static boolean validOffer(ModelRelayPayload.Offer offer, int limit) {
        return offer.size() > 8 && offer.size() <= Math.min(limit, ModelRelayPayload.HARD_LIMIT)
                && validName(offer.name()) && HASH.matcher(offer.hash()).matches();
    }

    public static boolean validName(String name) {
        return !name.isBlank() && name.length() <= 128 && !name.startsWith(".") && !name.endsWith(".")
                && !name.endsWith(" ") && !DEVICE.matcher(name).matches()
                && name.chars().noneMatch(c -> Character.isISOControl(c) || "<>:\"/\\|?*".indexOf(c) >= 0);
    }

    private static boolean safePath(String path) {
        if (path.length() > MAX_PATH) return false;
        String[] parts = path.split("/", -1);
        return parts.length <= 16 && Arrays.stream(parts).allMatch(ModelPackage::validName);
    }

    private static String extension(String path) {
        int dot = path.lastIndexOf('.');
        return dot < 0 ? "" : path.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    private static boolean asset(String path) {
        return ASSETS.contains(extension(path)) || path.equals("animations.json") || path.equals("model.properties");
    }

    public static ModelPackage inspect(Path directory, Path model, int limit) throws IOException {
        Path root = directory.toRealPath();
        if (!Files.isRegularFile(model, NOFOLLOW_LINKS) || !model.toRealPath().getParent().equals(root)
                || !MODELS.contains(extension(model.toString()))) throw new IOException("Invalid primary model");
        String primary = model.getFileName().toString();
        Set<String> resources = extension(primary).equals("vrm") ? vrmResources(model) : Set.of();
        List<Entry> entries = new ArrayList<>();
        Set<String> names = new HashSet<>();
        long[] size = {8};
        Files.walkFileTree(root, new SimpleFileVisitor<>() {
            @Override public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException {
                if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
                if (dir.equals(root)) return FileVisitResult.CONTINUE;
                String path = relative(dir);
                return safePath(path) && dir.toRealPath().startsWith(root)
                        ? FileVisitResult.CONTINUE : FileVisitResult.SKIP_SUBTREE;
            }
            private String relative(Path path) { return root.relativize(path).toString().replace(File.separatorChar, '/'); }
            @Override public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                String path = relative(file);
                if (!attrs.isRegularFile() || !(primary.equals(path) || asset(path) || resources.contains(path))
                        || Arrays.stream(path.split("/")).anyMatch(s -> s.startsWith("."))) return FileVisitResult.CONTINUE;
                if (!safePath(path) || !file.toRealPath().startsWith(root) || !names.add(path.toLowerCase(Locale.ROOT)))
                    throw new IOException("Unsupported or duplicate model asset path");
                byte[] encoded = path.getBytes(StandardCharsets.UTF_8);
                size[0] += 6L + encoded.length + attrs.size();
                if (entries.size() >= MAX_FILES || size[0] > limit) throw new IOException("Model exceeds package limit");
                entries.add(new Entry(file, path, encoded, (int)attrs.size()));
                return FileVisitResult.CONTINUE;
            }
        });
        if (!names.contains(primary.toLowerCase(Locale.ROOT))) throw new IOException("Missing primary model");
        for (String resource : resources) {
            if (!names.contains(resource.toLowerCase(Locale.ROOT))) throw new IOException("Missing VRM resource");
        }
        entries.sort(Comparator.comparing(Entry::name));
        return new ModelPackage(entries, (int)size[0]);
    }

    public int size() { return size; }

    public Fingerprint write(OutputStream target) throws IOException {
        var digest = sha256();
        var out = new DataOutputStream(new BufferedOutputStream(new DigestOutputStream(target, digest)));
        out.writeInt(MAGIC);
        out.writeInt(entries.size());
        byte[] buffer = new byte[64 * 1024];
        for (Entry entry : entries) {
            out.writeShort(entry.encoded.length);
            out.write(entry.encoded);
            out.writeInt(entry.size);
            try (var in = Files.newInputStream(entry.source, NOFOLLOW_LINKS)) {
                copy(in, out, entry.size, buffer);
                if (in.read() != -1) throw new IOException("Model changed during packaging");
            }
        }
        out.flush();
        return new Fingerprint(HexFormat.of().formatHex(digest.digest()), size);
    }

    /**
     * The caller owns a new, empty staging directory and only publishes it after this method succeeds.
     */
    public static void unpack(Path archive, Path staging, ModelRelayPayload.Offer offer) throws IOException {
        if (!validOffer(offer, ModelRelayPayload.HARD_LIMIT) || Files.size(archive) != offer.size())
            throw new IOException("Unexpected model size");
        var digest = sha256();
        try (var in = new DataInputStream(new BufferedInputStream(new java.security.DigestInputStream(Files.newInputStream(archive), digest)))) {
            if (in.readInt() != MAGIC) throw new IOException("Invalid model package");
            int count = in.readInt();
            if (count < 1 || count > MAX_FILES) throw new IOException("Invalid file count");
            int remaining = offer.size() - 8;
            Set<String> names = new HashSet<>();
            Set<String> buffers = new HashSet<>();
            Path primary = null;
            byte[] buffer = new byte[64 * 1024];
            for (int i = 0; i < count; i++) {
                int length = in.readUnsignedShort();
                if (length == 0 || length > MAX_PATH * 4 || length + 6 > remaining) throw new IOException("Invalid asset name length");
                String name = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(in.readNBytes(length))).toString();
                if (!safePath(name) || !names.add(name.toLowerCase(Locale.ROOT))) throw new IOException("Invalid asset name");
                Path dst = staging.resolve(name);
                if (MODELS.contains(extension(name)) && !name.contains("/") && primary == null) primary = dst;
                else if (extension(name).equals("bin")) buffers.add(name);
                else if (!asset(name)) throw new IOException("Unexpected model asset");
                int bytes = in.readInt();
                remaining -= length + 6;
                if (bytes < 0 || bytes > remaining) throw new IOException("Invalid asset size");
                remaining -= bytes;
                Files.createDirectories(dst.getParent());
                try (var out = Files.newOutputStream(dst, CREATE_NEW)) { copy(in, out, bytes, buffer); }
            }
            if (primary == null || remaining != 0 || in.read() != -1
                    || !HexFormat.of().formatHex(digest.digest()).equals(offer.hash())) throw new IOException("Model integrity check failed");
            Set<String> resources = extension(primary.toString()).equals("vrm") ? vrmResources(primary) : Set.of();
            if (!resources.containsAll(buffers)) throw new IOException("Unexpected external buffer");
            for (String name : resources) {
                if (!Files.isRegularFile(staging.resolve(name), NOFOLLOW_LINKS)) throw new IOException("Missing VRM resource");
            }
        }
    }

    // Resolve URI escapes before checking the same package-relative names the native glTF importer will read.
    private static Set<String> vrmResources(Path file) throws IOException {
        try (var in = new DataInputStream(Files.newInputStream(file))) {
            if (in.readInt() != 0x676c5446 || Integer.reverseBytes(in.readInt()) != 2
                    || Integer.reverseBytes(in.readInt()) != Files.size(file)) throw new IOException("Invalid VRM header");
            int length = Integer.reverseBytes(in.readInt());
            if (length <= 0 || length > 16 * 1024 * 1024 || length > Files.size(file) - 20 || in.readInt() != 0x4a534f4e)
                throw new IOException("Invalid VRM JSON chunk");
            var doc = JsonParser.parseString(new String(in.readNBytes(length), StandardCharsets.UTF_8)).getAsJsonObject();
            Set<String> resources = new HashSet<>();
            for (String key : List.of("buffers", "images")) {
                if (!doc.has(key)) continue;
                for (var entry : doc.getAsJsonArray(key)) {
                    var object = entry.getAsJsonObject();
                    if (!object.has("uri")) continue;
                    String raw = object.get("uri").getAsString();
                    if (raw.startsWith("data:")) continue;
                    var uri = java.net.URI.create(raw.replace(" ", "%20"));
                    String path = uri.getPath();
                    if (uri.isAbsolute() || uri.getRawAuthority() != null || uri.getRawQuery() != null
                            || uri.getRawFragment() != null || path == null || path.contains("%"))
                        throw new IOException("Invalid external VRM URI");
                    while (path.startsWith("./")) path = path.substring(2);
                    if (!safePath(path) || !(key.equals("buffers") ? extension(path).equals("bin") : ASSETS.contains(extension(path))))
                        throw new IOException("Invalid external VRM resource");
                    resources.add(path);
                }
            }
            return resources;
        } catch (RuntimeException e) { throw new IOException("Invalid VRM document", e); }
    }

    private static MessageDigest sha256() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException e) { throw new AssertionError(e); }
    }

    private static void copy(InputStream in, OutputStream out, int bytes, byte[] buffer) throws IOException {
        while (bytes > 0) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
            int n = in.read(buffer, 0, Math.min(buffer.length, bytes));
            if (n < 0) throw new EOFException();
            out.write(buffer, 0, n);
            bytes -= n;
        }
    }

    static byte[] readBlock(Path path, int offset, int count) throws IOException {
        byte[] bytes = new byte[count];
        try (var file = FileChannel.open(path, READ)) {
            file.position(offset);
            var buffer = ByteBuffer.wrap(bytes);
            while (buffer.hasRemaining()) if (file.read(buffer) < 0) throw new EOFException();
        }
        return bytes;
    }

    static void deleteTree(Path root) throws IOException {
        if (!Files.exists(root, NOFOLLOW_LINKS)) return;
        Files.walkFileTree(root, new SimpleFileVisitor<>() {
            @Override public FileVisitResult visitFile(Path file, BasicFileAttributes a) throws IOException {
                Files.delete(file); return FileVisitResult.CONTINUE;
            }
            @Override public FileVisitResult postVisitDirectory(Path dir, IOException failure) throws IOException {
                if (failure != null) throw failure;
                Files.delete(dir); return FileVisitResult.CONTINUE;
            }
        });
    }
}
