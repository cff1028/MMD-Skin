package com.shiroha.mmdskin.renderer.runtime.model.shared;

import com.shiroha.mmdskin.NativeFunc;
import com.shiroha.mmdskin.renderer.compat.IrisMaterialPass;
import org.apache.logging.log4j.LogManager;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;
import java.util.HashMap;
import java.util.Map;

import static org.lwjgl.opengl.GL33C.*;

/** VRM images and independent glTF samplers. Never mutates a shared PMX texture. */
final class VrmMaterialTextures implements AutoCloseable {
    static final int SRGB_SLOTS = (1 << 0) | (1 << 1) | (1 << 3) | (1 << 5) | (1 << 6);
    private final Map<Image, Integer> images = new HashMap<>();
    private final Map<Sampler, Integer> samplers = new HashMap<>();
    private long vramBytes;
    private int whiteTexture;
    VrmModelRenderer.PreviewImages previewImages;
    VrmPreviewPipeline previewPipeline;
    private record Image(String path, boolean srgb) {}
    private record Sampler(int wrapS, int wrapT, int min, int mag) {}

    int bind(NativeFunc nf, VrmMaterial material) {
        return bind(nf, material, true);
    }

    int bind(NativeFunc nf, VrmMaterial material, boolean materialFeatures) {
        int available = 0;
        for (int slot = 0; slot < material.textures.length; slot++) {
            // Only the base image and the UV animation mask are sampled for the light reference.
            if (previewImages == null && IrisMaterialPass.isBaseReference() && slot != 0 && slot != 8) continue;
            var info = material.textures[slot];
            glActiveTexture(GL_TEXTURE0 + slot);
            int image = (!materialFeatures && slot != 0) || info == null || info.path.isEmpty() ? 0
                    : image(nf, info.path, (SRGB_SLOTS & (1 << slot)) != 0);
            if (previewPipeline != null) {
                glBindTexture(GL_TEXTURE_2D, image != 0 ? image : previewPipeline.placeholder(slot));
                glBindSampler(slot, 0);
                if (image != 0) available |= 1 << slot;
                continue;
            }
            glBindTexture(GL_TEXTURE_2D, image);
            if (image == 0) {
                glBindSampler(slot, 0);
                continue;
            }
            var key = new Sampler(info.wrapS, info.wrapT, info.minFilter, info.magFilter);
            glBindSampler(slot, samplers.computeIfAbsent(key, VrmMaterialTextures::createSampler));
            available |= 1 << slot;
        }
        return available;
    }

    int image(NativeFunc nf, String path, boolean srgb) {
        if (previewImages != null) return previewImages.texture(path, srgb);
        return images.computeIfAbsent(new Image(path, srgb), key -> upload(nf, key.path, key.srgb));
    }

    /** Only alpha is used by the Iris shadow bridge; share the existing base image. */
    int shadowBase(NativeFunc nf, VrmMaterial material) {
        var info = material.textures[0];
        int texture = material.alphaMode == 0 || info.path.isBlank() ? 0 : image(nf, info.path, true);
        if (texture == 0) return whiteTexture();
        return texture;
    }

    int shadowSampler(VrmMaterial material) {
        var info = material.textures[0];
        return samplers.computeIfAbsent(new Sampler(info.wrapS, info.wrapT, info.minFilter, info.magFilter),
                VrmMaterialTextures::createSampler);
    }

    /** Iris entity programs expect ordinary Minecraft image samples and own their conversion. */
    int irisBaseColor(NativeFunc nf, VrmMaterial material) {
        String path = material.textures[0].path;
        int texture = path.isBlank() ? 0 : image(nf, path, false);
        return texture == 0 ? whiteTexture() : texture;
    }

    private int whiteTexture() {
        if (whiteTexture != 0) return whiteTexture;
        // Use an unambiguous no-alpha fallback; pixel-unpack state belongs to the host.
        int texture = glGetInteger(GL_TEXTURE_BINDING_2D), pbo = glGetInteger(GL_PIXEL_UNPACK_BUFFER_BINDING);
        int alignment = glGetInteger(GL_UNPACK_ALIGNMENT), rowLength = glGetInteger(GL_UNPACK_ROW_LENGTH);
        int skipRows = glGetInteger(GL_UNPACK_SKIP_ROWS), skipPixels = glGetInteger(GL_UNPACK_SKIP_PIXELS);
        try {
            glBindBuffer(GL_PIXEL_UNPACK_BUFFER, 0);
            glPixelStorei(GL_UNPACK_ALIGNMENT, 1); glPixelStorei(GL_UNPACK_ROW_LENGTH, 0);
            glPixelStorei(GL_UNPACK_SKIP_ROWS, 0); glPixelStorei(GL_UNPACK_SKIP_PIXELS, 0);
            whiteTexture = glGenTextures();
            glBindTexture(GL_TEXTURE_2D, whiteTexture);
            glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, 1, 1, 0, GL_RGBA, GL_UNSIGNED_BYTE,
                    new int[]{-1});
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAX_LEVEL, 0);
            vramBytes += 4;
            return whiteTexture;
        } finally {
            glBindTexture(GL_TEXTURE_2D, texture);
            glBindBuffer(GL_PIXEL_UNPACK_BUFFER, pbo);
            glPixelStorei(GL_UNPACK_ALIGNMENT, alignment); glPixelStorei(GL_UNPACK_ROW_LENGTH, rowLength);
            glPixelStorei(GL_UNPACK_SKIP_ROWS, skipRows); glPixelStorei(GL_UNPACK_SKIP_PIXELS, skipPixels);
        }
    }

    private static int createSampler(Sampler key) {
        int id = glGenSamplers();
        glSamplerParameteri(id, GL_TEXTURE_WRAP_S, key.wrapS);
        glSamplerParameteri(id, GL_TEXTURE_WRAP_T, key.wrapT);
        glSamplerParameteri(id, GL_TEXTURE_MIN_FILTER, key.min);
        glSamplerParameteri(id, GL_TEXTURE_MAG_FILTER, key.mag);
        return id;
    }

    private int upload(NativeFunc nf, String path, boolean srgb) {
        long handle = nf.LoadTexture(path);
        if (handle == 0) {
            LogManager.getLogger().warn("VRM texture could not be decoded: {}", path);
            return 0;
        }
        int id = 0;
        ByteBuffer pixels = null;
        int binding = glGetInteger(GL_TEXTURE_BINDING_2D);
        int pbo = glGetInteger(GL_PIXEL_UNPACK_BUFFER_BINDING);
        int[] params = {GL_UNPACK_ALIGNMENT, GL_UNPACK_ROW_LENGTH, GL_UNPACK_SKIP_ROWS,
                GL_UNPACK_SKIP_PIXELS, GL_UNPACK_IMAGE_HEIGHT, GL_UNPACK_SKIP_IMAGES};
        int[] previous = new int[params.length];
        for (int i = 0; i < params.length; i++) previous[i] = glGetInteger(params[i]);
        try {
            int width = nf.GetTextureX(handle), height = nf.GetTextureY(handle);
            boolean alpha = nf.TextureHasAlpha(handle);
            long bytes = (long) width * height * (alpha ? 4 : 3);
            if (width <= 0 || height <= 0 || bytes > Integer.MAX_VALUE
                    || width > glGetInteger(GL_MAX_TEXTURE_SIZE) || height > glGetInteger(GL_MAX_TEXTURE_SIZE)) return 0;
            pixels = MemoryUtil.memAlloc((int) bytes);
            nf.CopyDataToByteBuffer(pixels, nf.GetTextureData(handle), (int) bytes);
            pixels.clear();
            glBindBuffer(GL_PIXEL_UNPACK_BUFFER, 0);
            for (int param : params) glPixelStorei(param, param == GL_UNPACK_ALIGNMENT ? 1 : 0);
            id = glGenTextures();
            glBindTexture(GL_TEXTURE_2D, id);
            int format = srgb ? (alpha ? GL_SRGB8_ALPHA8 : GL_SRGB8) : (alpha ? GL_RGBA8 : GL_RGB8);
            glTexImage2D(GL_TEXTURE_2D, 0, format, width, height, 0,
                    alpha ? GL_RGBA : GL_RGB, GL_UNSIGNED_BYTE, pixels);
            glGenerateMipmap(GL_TEXTURE_2D);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR_MIPMAP_LINEAR);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
            int w = width, h = height;
            while (true) {
                // RGB8 is commonly stored in four-byte texels by desktop/mobile drivers.
                vramBytes += (long) w * h * 4;
                if (w == 1 && h == 1) break;
                w = Math.max(1, w / 2); h = Math.max(1, h / 2);
            }
            return id;
        } catch (RuntimeException exception) {
            if (id != 0) glDeleteTextures(id);
            LogManager.getLogger().warn("VRM texture upload failed: {}", path, exception);
            return 0;
        } finally {
            glBindTexture(GL_TEXTURE_2D, binding);
            glBindBuffer(GL_PIXEL_UNPACK_BUFFER, pbo);
            for (int i = 0; i < params.length; i++) glPixelStorei(params[i], previous[i]);
            if (pixels != null) MemoryUtil.memFree(pixels);
            nf.DeleteTexture(handle);
        }
    }

    long getVramUsage() { return vramBytes; }

    @Override public void close() {
        images.values().stream().filter(id -> id != 0).forEach(id -> glDeleteTextures(id));
        samplers.values().forEach(id -> glDeleteSamplers(id));
        if (whiteTexture != 0) glDeleteTextures(whiteTexture);
        whiteTexture = 0;
        images.clear();
        samplers.clear();
        vramBytes = 0;
    }
}
