package com.shiroha.mmdskin.ui.spatial.backend;

import com.shiroha.mmdskin.renderer.runtime.model.shared.VrmMaterial;

/** Static worker thumbnail approximation; uses the same imported factors and texture transforms. */
final class VrmPortraitMaterial {
    final VrmMaterial material;
    final AvatarPortraitRenderer.Texture[] textures;
    final boolean materialFeatures;

    VrmPortraitMaterial(VrmMaterial material, AvatarPortraitRenderer.Texture[] textures) {
        this(material,textures,true);
    }

    VrmPortraitMaterial(VrmMaterial material, AvatarPortraitRenderer.Texture[] textures, boolean materialFeatures) {
        this.material = material;
        this.textures = textures;
        this.materialFeatures = materialFeatures;
    }

    void sample(float u, float v, float u1, float v1, float r, float g, float b, float a,
                float light, float[] result) {
        VrmMaterial m = material;
        // MToon0 and VRMC_materials_mtoon ignore vertex colors, including alpha.
        boolean mtoon = m.kind.equals("mtoon");
        int base = texel(0, u, v, u1, v1);
        float alpha = m.alphaMode == 0 ? 1 : (base >>> 24) / 255f * m.baseColor[3] * (mtoon ? 1 : a);
        if (m.alphaMode == 1) alpha = alpha < m.alphaCutoff ? 0 : 1;
        int emission = texel(1, u, v, u1, v1), shade = texel(3, u, v, u1, v1);
        for (int channel = 0; channel < 3; channel++) {
            int shift = 16 - channel * 8;
            float vertex = mtoon ? 1 : channel == 0 ? r : channel == 1 ? g : b;
            float color = linear((base >>> shift & 255) / 255f) * m.baseColor[channel] * vertex;
            if (!materialFeatures) color *= light;
            else if (!m.kind.equals("unlit")) {
                if (m.kind.equals("mtoon")) {
                    float edge = 1 - m.toony;
                    float direction = (light - .7f) / .3f;
                    float ramp = edge <= .00001f ? (direction + m.shadingShift >= 0 ? 1 : 0)
                            : Math.clamp((direction + m.shadingShift + edge) / (2 * edge), 0, 1);
                    float shaded = linear((shade >>> shift & 255) / 255f) * m.shadeColor[channel] * vertex;
                    float lit = color;
                    color = (.8f * (shaded + (lit - shaded) * ramp) + .2f * lit) * light;
                    // MToon0 limits lit/shade lighting before adding HDR emission.
                    if (m.shadingShiftMode == 1) color = Math.min(color, lit);
                } else color *= light;
                color += linear((emission >>> shift & 255) / 255f) * m.emissive[channel] * m.emissiveStrength;
            }
            result[channel] = srgb(color);
        }
        result[3] = alpha;
    }

    private int texel(int slot, float u, float v, float u1, float v1) {
        var image = textures[slot];
        if (image == null) return 0xffffffff;
        var info = material.textures[slot];
        float x = (info.texCoord == 1 ? u1 : u) * info.scale[0];
        float y = (info.texCoord == 1 ? v1 : v) * info.scale[1];
        float cos = (float) Math.cos(info.rotation), sin = (float) Math.sin(info.rotation);
        float tu = wrap(info.offset[0] + cos * x - sin * y, info.wrapS);
        float tv = wrap(info.offset[1] + sin * x + cos * y, info.wrapT);
        int ix = Math.clamp((int) (tu * image.width()), 0, image.width() - 1);
        int iy = Math.clamp((int) (tv * image.height()), 0, image.height() - 1);
        return image.argb()[iy * image.width() + ix];
    }

    private static float wrap(float x, int mode) {
        if (mode == 33071) return Math.clamp(x, 0, 1);
        if (mode == 33648) {
            float p = (float) (x - Math.floor(x / 2) * 2);
            return p <= 1 ? p : 2 - p;
        }
        return (float) (x - Math.floor(x));
    }

    static float linear(float value) { return value <= .04045f ? value / 12.92f : (float) Math.pow((value + .055f) / 1.055f, 2.4); }
    static float srgb(float value) { return value <= .0031308f ? value * 12.92f : 1.055f * (float) Math.pow(Math.max(0, value), 1 / 2.4) - .055f; }
}
