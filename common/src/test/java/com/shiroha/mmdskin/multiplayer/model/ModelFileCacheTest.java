package com.shiroha.mmdskin.multiplayer.model;

import com.shiroha.mmdskin.asset.catalog.ModelInfo;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static com.shiroha.mmdskin.multiplayer.model.ModelRelayPayload.*;

class ModelFileCacheTest {
    @TempDir Path temp;
    ModelInfo installed(String folder, String content) throws Exception {
        Path dir = Files.createDirectories(temp.resolve("EntityPlayer").resolve(folder));
        Files.writeString(dir.resolve("model.pmx"), content);
        return ModelInfo.scanModelFolder(dir.toFile());
    }
    Offer archive(ModelInfo info, Path file) throws Exception {
        try(var out = Files.newOutputStream(file)) {
            var fp = ModelFileCache.source(info, HARD_LIMIT).write(out);
            return new Offer(SELF, info.getFolderName(), fp.hash(), fp.size());
        }
    }

    @Test void installedFirstContentIdentityAndOnlyCacheIsCleared() throws Exception {
        ModelInfo matching = installed("本地别名", "mesh");
        ModelInfo sameName = installed("Shared", "MESH");
        Path file = temp.resolve("model.pack");
        Offer a = archive(matching, file);
        Offer offer = new Offer(SELF, "Shared", a.hash(), a.size());
        var cache = new ModelFileCache(temp.resolve("MultiplayerCache"));
        assertNull(cache.find(offer, List.of(sameName)));
        ModelInfo cached = cache.install(file, offer);
        assertEquals("Shared", cached.getFolderName());
        assertEquals(cached.getFolderPath(), cache.find(offer, List.of(sameName)).getFolderPath());
        Offer renamed = new Offer(SELF, "Renamed", offer.hash(), offer.size());
        assertEquals(cached.getFolderPath(), cache.find(renamed, List.of()).getFolderPath());
        assertSame(matching, cache.find(offer, List.of(sameName, matching)));
        Files.writeString(Path.of(cached.getModelFilePath()), "evil");
        assertNull(cache.find(offer, List.of(sameName)));
        cache.clear();
        assertFalse(Files.exists(Path.of(cached.getModelFilePath())));
        assertTrue(Files.isRegularFile(Path.of(matching.getModelFilePath())));
        assertTrue(Files.isRegularFile(Path.of(sameName.getModelFilePath())));
    }

    @Test void packageIncludesResourcesAndOmitsPrivateAndGeneratedFiles() throws Exception {
        var info = installed("Example", "model");
        Path root = Path.of(info.getFolderPath());
        Files.createDirectories(root.resolve("材质"));
        Files.writeString(root.resolve("材质/顔.png"), "rgb");
        Files.writeString(root.resolve("model.properties"), "size=1");
        for (String skip : List.of("notes.txt","other.pmx",".vrm_tex_0.png","personal.json")) Files.writeString(root.resolve(skip), "private");
        Path bytes = temp.resolve("model.pack");
        var offer = archive(info, bytes);
        var cache = new ModelFileCache(temp.resolve("cache"));
        var dir = Path.of(cache.install(bytes, offer).getFolderPath());
        assertEquals("rgb", Files.readString(dir.resolve("材质/顔.png")));
        assertTrue(Files.exists(dir.resolve("model.properties")));
        assertFalse(Files.exists(dir.resolve("other.pmx")));
        assertFalse(Files.exists(dir.resolve("notes.txt")));
        assertFalse(Files.exists(dir.resolve(".vrm_tex_0.png")));
        assertThrows(IOException.class, () -> ModelFileCache.source(info, offer.size()-1));
    }

    @Test void partialOrCorruptPackageNeverBecomesVisible() throws Exception {
        var info = installed("Example", "data");
        var file = temp.resolve("model.pack");
        var offer = archive(info,file);
        var cache = new ModelFileCache(temp.resolve("cache"));
        byte[] data = Files.readAllBytes(file);
        data[data.length-1] ^= 4;
        Files.write(file,data);
        assertThrows(IOException.class, () -> cache.install(file,offer));
        Files.write(file,Arrays.copyOf(data, data.length-1));
        assertThrows(IOException.class, () -> cache.install(file,offer));
        assertNull(cache.find(offer,List.of()));
    }

    @Test void vrmIncludesOnlyItsReferencedBuffersAndConfinesExternalUris() throws Exception {
        Path root = Files.createDirectory(temp.resolve("VRM"));
        Path file = root.resolve("avatar.vrm");
        Files.write(root.resolve("model data.bin"), new byte[]{1,2,3,4});
        Files.write(root.resolve("private.bin"), new byte[]{5,6,7,8});
        writeGlb(file, "./model%20data.bin");
        var info = ModelInfo.scanModelFolder(root.toFile());
        Path bytes = temp.resolve("model.pack");
        var offer = archive(info, bytes);
        var cache = new ModelFileCache(temp.resolve("cache"));
        Path copied = Path.of(cache.install(bytes, offer).getFolderPath());
        assertArrayEquals(new byte[]{1,2,3,4}, Files.readAllBytes(copied.resolve("model data.bin")));
        assertFalse(Files.exists(copied.resolve("private.bin")));
        writeGlb(file, "../outside.bin");
        assertThrows(IOException.class, () -> ModelFileCache.source(info, HARD_LIMIT));
    }

    private static void writeGlb(Path path, String uri) throws IOException {
        String json = "{\"asset\":{\"version\":\"2.0\"},\"buffers\":[{\"byteLength\":4,\"uri\":\"" + uri + "\"}]}";
        byte[] document = (json + " ".repeat((4 - json.length() % 4) % 4)).getBytes(StandardCharsets.UTF_8);
        try (var out = new DataOutputStream(Files.newOutputStream(path))) {
            out.writeInt(0x676c5446); out.writeInt(Integer.reverseBytes(2));
            out.writeInt(Integer.reverseBytes(document.length + 20));
            out.writeInt(Integer.reverseBytes(document.length)); out.writeInt(0x4a534f4e);
            out.write(document);
        }
    }

    @Test void rejectsUnsafeEntriesAndForeignFileTypes() throws Exception {
        for (String name : List.of("../escape.png", "a/../../escape.png", "C:/bad.png", "a\\b.png", "NUL.png", "file:stream.png", "extra.exe")) {
            var file=temp.resolve("incoming");
            try (var out = new DataOutputStream(Files.newOutputStream(file))) {
                out.writeInt(0x4d4d4401); out.writeInt(1);
                byte[] text=name.getBytes(StandardCharsets.UTF_8);
                out.writeShort(text.length); out.write(text); out.writeInt(0);
            }
            var digest=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file)));
            var offer=new Offer(SELF,"Example",digest,(int)Files.size(file));
            var cache=new ModelFileCache(temp.resolve("cache"));
            assertThrows(IOException.class, ()->cache.install(file,offer));
            assertNull(cache.find(offer,List.of()));
        }
    }
}
