package com.shiroha.mmdskin.ui.spatial.backend;

import com.google.common.io.ByteStreams;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import com.shiroha.mmdskin.asset.catalog.ModelInfo;
import java.io.*;
import java.nio.charset.*;
import java.nio.file.*;
import java.util.LinkedHashSet;
import java.util.regex.Pattern;

/** Reads just the model header on the portrait worker, including when the thumbnail is already cached. */
final class AvatarCredits {
    private static final Pattern CREDIT = Pattern.compile(
            "(?im)^\\s*(?:model\\s+authors?|authors?|模型作者|作者|製作者|制作者|モデリング)\\s*[:：]\\s*([^\\r\\n]+)");
    private AvatarCredits() {}

    static String read(ModelInfo model) {
        Path path = Path.of(model.getModelFilePath());
        try (var in = new DataInputStream(new BufferedInputStream(Files.newInputStream(path)))) {
            if (model.isVRM()) return vrm(in, Files.size(path));
            String comment;
            if (model.isPMD()) {
                if (!ascii(in, 3).equals("Pmd")) return "";
                in.skipNBytes(4 + 20);
                comment = new String(in.readNBytes(256), Charset.forName("windows-31j")).split("\u0000", 2)[0];
            } else {
                if (!ascii(in, 4).equals("PMX ")) return "";
                in.skipNBytes(4);
                int length = in.readUnsignedByte(), encoding = in.readUnsignedByte();
                if (length < 1 || encoding > 1) return "";
                in.skipNBytes(length - 1);
                Charset charset = encoding == 0 ? StandardCharsets.UTF_16LE : StandardCharsets.UTF_8;
                for (int i = 0; i < 2; i++) in.skipNBytes(textLength(in));
                comment = new String(in.readNBytes(textLength(in)), charset) + "\n"
                        + new String(in.readNBytes(textLength(in)), charset);
            }
            var match = CREDIT.matcher(comment);
            return match.find() ? match.group(1).strip() : "";
        } catch (IOException | RuntimeException ignored) {
            return "";
        }
    }

    private static int textLength(DataInputStream in) throws IOException {
        int length = Integer.reverseBytes(in.readInt());
        if (length < 0 || length > 512 * 1024) throw new IOException("Invalid PMX header string");
        return length;
    }

    private static String ascii(DataInputStream in, int length) throws IOException {
        return new String(in.readNBytes(length), StandardCharsets.US_ASCII);
    }

    private static String vrm(DataInputStream in, long size) throws IOException {
        if (!ascii(in, 4).equals("glTF") || Integer.reverseBytes(in.readInt()) != 2) return "";
        long declared = Integer.toUnsignedLong(Integer.reverseBytes(in.readInt()));
        long chunk = Integer.toUnsignedLong(Integer.reverseBytes(in.readInt()));
        if (declared > size || chunk + 20 > declared || !ascii(in, 4).equals("JSON")) return "";
        try (var json = new JsonReader(new InputStreamReader(ByteStreams.limit(in, chunk), StandardCharsets.UTF_8))) {
            json.beginObject();
            while (json.hasNext()) {
                if (json.nextName().equals("extensions")) {
                    json.beginObject();
                    while (json.hasNext()) {
                        String name = json.nextName();
                        if (name.equals("VRMC_vrm") || name.equals("VRM")) {
                            String authors = extensionAuthors(json);
                            if (!authors.isBlank()) return authors;
                        } else json.skipValue();
                    }
                    json.endObject();
                } else json.skipValue();
            }
            return "";
        }
    }

    private static String extensionAuthors(JsonReader json) throws IOException {
        var authors = new LinkedHashSet<String>();
        json.beginObject();
        while (json.hasNext()) {
            if (!json.nextName().equals("meta")) { json.skipValue(); continue; }
            json.beginObject();
            while (json.hasNext()) {
                String key = json.nextName();
                if (key.equals("author") && json.peek() == JsonToken.STRING) authors.add(json.nextString().strip());
                else if (key.equals("authors") && json.peek() == JsonToken.BEGIN_ARRAY) {
                    json.beginArray();
                    while (json.hasNext()) {
                        if (json.peek() == JsonToken.STRING) authors.add(json.nextString().strip());
                        else json.skipValue();
                    }
                    json.endArray();
                } else json.skipValue();
            }
            json.endObject();
        }
        json.endObject();
        // Some VRM 0.x exporters store the literal string "null" in an unfilled author field.
        authors.removeIf(value -> value.isBlank() || value.equalsIgnoreCase("null"));
        return String.join("、", authors);
    }
}
