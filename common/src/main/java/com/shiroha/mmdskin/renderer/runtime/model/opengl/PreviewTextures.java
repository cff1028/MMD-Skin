package com.shiroha.mmdskin.renderer.runtime.model.opengl;

import com.shiroha.mmdskin.NativeFunc;
import com.shiroha.mmdskin.renderer.runtime.model.shared.VrmModelRenderer;
import org.lwjgl.stb.STBImageResize;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.BooleanSupplier;
import static org.lwjgl.opengl.GL33C.*;

/** Private preview textures. Decoding, resizing and mip filtering all precede the GL handoff. */
final class PreviewTextures implements VrmModelRenderer.PreviewImages {
    private record Key(String path, boolean srgb) {}
    private final Map<Key, Image> images = new LinkedHashMap<>();
    private static final int[] UNPACK = {GL_UNPACK_ALIGNMENT, GL_UNPACK_ROW_LENGTH, GL_UNPACK_SKIP_PIXELS, GL_UNPACK_SKIP_ROWS};

    void request(String path, boolean srgb, boolean mipmaps) {
        if (!path.isEmpty()) images.computeIfAbsent(new Key(path, srgb), unused -> new Image()).mipmaps |= mipmaps;
    }

    @Override public int texture(String path, boolean srgb) {
        Image image = images.get(new Key(path, srgb));
        return image == null ? 0 : image.id;
    }

    boolean hasAlpha(String path) {
        Image image = images.get(new Key(path, false));
        return image != null && image.channels == 4;
    }

    void prepare(NativeFunc nf, ModelUploadPlan uploads, BooleanSupplier cancelled) {
        // The preview targets are smaller than 1024 px. Bound staging memory for multi-atlas avatars.
        int maxEdge = 1024;
        while ((long) images.size() * maxEdge * maxEdge * 6 > 96L * 1024 * 1024 && maxEdge > 128) maxEdge /= 2;
        for (var entry : images.entrySet()) {
            if (cancelled.getAsBoolean()) throw new java.util.concurrent.CancellationException();
            Key key = entry.getKey();
            long handle = nf.LoadTexture(key.path);
            if (handle == 0) continue;
            try {
                int w = nf.GetTextureX(handle), h = nf.GetTextureY(handle);
                int channels = nf.TextureHasAlpha(handle) ? 4 : 3;
                long pixels = nf.GetTextureData(handle);
                if (w < 1 || h < 1 || pixels == 0) continue;
                var original = MemoryUtil.memByteBuffer(pixels, Math.multiplyExact(Math.multiplyExact(w, h), channels));
                entry.getValue().prepare(original, w, h, channels, maxEdge, key.srgb, uploads);
            } finally { nf.DeleteTexture(handle); }
        }
    }

    void releaseGraphics() {
        for (Image image : images.values()) if (image.id != 0) glDeleteTextures(image.id);
    }

    void releasePixels() {
        for (Image image : images.values()) {
            for (ByteBuffer level : image.levels) MemoryUtil.memFree(level);
            image.levels.clear();
        }
    }

    private static final class Image {
        final ArrayList<ByteBuffer> levels = new ArrayList<>();
        int id, channels;
        boolean mipmaps;

        void prepare(ByteBuffer pixels, int width, int height, int channels, int maxEdge, boolean srgb, ModelUploadPlan uploads) {
            this.channels = channels;
            double scale = Math.min(1, (double) maxEdge / Math.max(width, height));
            int w = Math.max(1, (int)Math.round(width * scale)), h = Math.max(1, (int)Math.round(height * scale));
            int level = 0;
            while (true) {
                ByteBuffer resized = MemoryUtil.memAlloc(w * h * channels);
                levels.add(resized);
                if (width == w && height == h) MemoryUtil.memCopy(pixels, resized);
                else {
                    boolean ok = srgb ? STBImageResize.stbir_resize_uint8_srgb(pixels, width, height, 0, resized, w, h, 0,
                            channels, channels == 4 ? 3 : STBImageResize.STBIR_ALPHA_CHANNEL_NONE, 0)
                            : STBImageResize.stbir_resize_uint8(pixels, width, height, 0, resized, w, h, 0, channels);
                    if (!ok) throw new IllegalStateException("Could not resize preview texture");
                }
                uploads.add(new Level(this, level++, w, h, srgb));
                if (!mipmaps || w == 1 && h == 1) break;
                width = w; height = h; pixels = resized;
                w = Math.max(1, w / 2); h = Math.max(1, h / 2);
            }
        }
    }

    private static final class Level implements ModelUploadPlan.Step {
        private final Image image;
        private final int level, width, height, internal, format;
        private int row;

        Level(Image image, int level, int width, int height, boolean srgb) {
            this.image = image;
            this.level = level;
            this.width = width;
            this.height = height;
            boolean alpha = image.channels == 4;
            this.internal = srgb ? GL_SRGB8_ALPHA8 : GL_RGBA8;
            this.format = alpha ? GL_RGBA : GL_RGB;
        }

        public boolean advance(int maxBytes) {
            int previousTexture = glGetInteger(GL_TEXTURE_BINDING_2D), pbo = glGetInteger(GL_PIXEL_UNPACK_BUFFER_BINDING);
            int[] previous = new int[UNPACK.length];
            for (int i = 0; i < UNPACK.length; i++) previous[i] = glGetInteger(UNPACK[i]);
            try {
                if (image.id == 0) image.id = glGenTextures();
                glBindTexture(GL_TEXTURE_2D, image.id);
                glBindBuffer(GL_PIXEL_UNPACK_BUFFER, 0);
                for (int param : UNPACK) glPixelStorei(param, param == GL_UNPACK_ALIGNMENT ? 1 : 0);
                if (row == 0) {
                    glTexImage2D(GL_TEXTURE_2D, level, internal, width, height, 0, format, GL_UNSIGNED_BYTE, 0L);
                    if (level == 0) {
                        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAX_LEVEL, image.levels.size() - 1);
                        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, image.mipmaps ? GL_LINEAR_MIPMAP_NEAREST : GL_LINEAR);
                        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
                    }
                }
                int stride = width * image.channels;
                int rows = Math.min(height - row, Math.max(1, maxBytes / stride));
                ByteBuffer data = image.levels.get(level);
                glTexSubImage2D(GL_TEXTURE_2D, level, 0, row, width, rows, format, GL_UNSIGNED_BYTE,
                        data.slice(row * stride, rows * stride));
                row += rows;
                if (row == height) {
                    MemoryUtil.memFree(data);
                    image.levels.set(level, null);
                }
                return row == height;
            } finally {
                for (int i = 0; i < UNPACK.length; i++) glPixelStorei(UNPACK[i], previous[i]);
                glBindBuffer(GL_PIXEL_UNPACK_BUFFER, pbo);
                glBindTexture(GL_TEXTURE_2D, previousTexture);
            }
        }
    }
}
