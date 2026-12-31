package com.shiroha.mmdskin.renderer.runtime.model.shared;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

/** Normalized, linear-color VRM material contract shared with the native importer. */
public final class VrmMaterial {
    public static final String[] TEXTURE_SLOTS = {
            "baseColor", "emissive", "normal", "shade", "shadingShift", "rim", "matcap",
            "outlineWidth", "uvAnimationMask", "metallicRoughness", "occlusion"
    };
    public final String kind;
    public final int alphaMode;
    public final float[] baseColor, emissive, shadeColor, rimColor, matcapFactor, outlineColor, uvScroll;
    public final float emissiveStrength, alphaCutoff, shadingShift, shadeShiftTextureScale, toony;
    public final float giEqualization, rimLightingMix, rimFresnelPower, rimLift;
    public final float outlineWidth, outlineLightingMix, uvRotation, normalScale, metallic, roughness, occlusionStrength, shadingGradeRate;
    public final boolean doubleSided, transparentWithZWrite, hasExpressions;
    /** VRM 0 uses 0 for no culling, 1 for front and 2 for back. */
    public final int cullMode, renderQueue, outlineMode, uvAnimationMaskChannel, outlineWidthTextureChannel, shadingShiftMode;
    public final TextureInfo[] textures = new TextureInfo[TEXTURE_SLOTS.length];

    private VrmMaterial(JsonObject object) {
        kind = string(object, "kind", "pbr");
        String alphaName = string(object, "alphaMode", "OPAQUE");
        alphaMode = alphaName.equals("MASK") ? 1 : alphaName.equals("BLEND") ? 2 : 0;
        baseColor = vector(object, "baseColor", 1, 1, 1, 1);
        emissive = vector(object, "emissive", 0, 0, 0);
        emissiveStrength = Math.max(0, number(object, "emissiveStrength", 1));
        alphaCutoff = unit(number(object, "alphaCutoff", .5f));
        doubleSided = bool(object, "doubleSided", false);
        cullMode = Math.max(0, Math.min(2, integer(object, "cullMode", doubleSided ? 0 : 2)));
        transparentWithZWrite = bool(object, "transparentWithZWrite", false);
        hasExpressions = bool(object, "hasExpressions", false);
        renderQueue = integer(object, "renderQueue", alphaMode == 2 ? 3000 : alphaMode == 1 ? 2450 : 2000);
        shadeColor = vector(object, "shadeColor", 0, 0, 0);
        shadingShift = number(object, "shadingShift", 0);
        shadeShiftTextureScale = number(object, "shadeShiftTextureScale", 1);
        toony = unit(number(object, "toony", .9f));
        giEqualization = unit(number(object, "giEqualization", .9f));
        rimColor = vector(object, "rimColor", 0, 0, 0);
        rimLightingMix = unit(number(object, "rimLightingMix", 1));
        rimFresnelPower = Math.max(0, number(object, "rimFresnelPower", 5));
        rimLift = number(object, "rimLift", 0);
        matcapFactor = vector(object, "matcapFactor", 1, 1, 1);
        outlineMode = Math.max(0, Math.min(2, integer(object, "outlineMode", 0)));
        outlineWidth = Math.max(0, number(object, "outlineWidth", 0));
        outlineColor = vector(object, "outlineColor", 0, 0, 0);
        outlineLightingMix = unit(number(object, "outlineLightingMix", 1));
        uvScroll = vector(object, "uvScroll", 0, 0);
        uvRotation = number(object, "uvRotation", 0);
        normalScale = number(object, "normalScale", 1);
        metallic = unit(number(object, "metallic", 1));
        roughness = unit(number(object, "roughness", 1));
        occlusionStrength = unit(number(object, "occlusionStrength", 1));
        uvAnimationMaskChannel = Math.max(0, Math.min(3, integer(object, "uvAnimationMaskChannel", 2)));
        outlineWidthTextureChannel = Math.max(0, Math.min(3, integer(object, "outlineWidthTextureChannel", 1)));
        shadingShiftMode = integer(object, "shadingShiftMode", 0);
        shadingGradeRate = unit(number(object, "shadingGradeRate", 1));
        JsonObject slots = object.get("textures") instanceof JsonObject value ? value : new JsonObject();
        for (int i = 0; i < textures.length; i++) {
            textures[i] = new TextureInfo(slots.get(TEXTURE_SLOTS[i]) instanceof JsonObject value ? value : new JsonObject());
        }
    }

    /** Empty native metadata identifies PMX/PMD and leaves their existing renderer untouched. */
    public static VrmMaterial fromJson(String json) {
        if (json == null || json.isBlank()) return null;
        try {
            JsonElement parsed = JsonParser.parseString(json);
            if (!(parsed instanceof JsonObject object)) return null;
            if (integer(object, "version", 1) != 1) return null;
            return new VrmMaterial(object);
        } catch (RuntimeException malformed) {
            return null;
        }
    }

    public static VrmMaterial parse(String json) { return fromJson(json); }

    public int textureMask() {
        int mask = 0;
        for (int i = 0; i < textures.length; i++) if (!textures[i].path.isBlank()) mask |= 1 << i;
        return mask;
    }

    public boolean blended() { return alphaMode == 2; }
    public boolean depthWrite() { return !blended() || transparentWithZWrite; }

    public static final class TextureInfo {
        public final String path;
        public final int image, texCoord, wrapS, wrapT, minFilter, magFilter;
        public final float[] offset, scale;
        public final float rotation;

        private TextureInfo(JsonObject object) {
            path = string(object, "path", "");
            image = integer(object, "image", -1);
            texCoord = Math.max(0, integer(object, "texCoord", 0));
            offset = vector(object, "offset", 0, 0);
            scale = vector(object, "scale", 1, 1);
            rotation = number(object, "rotation", 0);
            wrapS = wrap(integer(object, "wrapS", 10497));
            wrapT = wrap(integer(object, "wrapT", 10497));
            int min = integer(object, "minFilter", 9987);
            minFilter = min == 9728 || min == 9729 || min >= 9984 && min <= 9987 ? min : 9987;
            int mag = integer(object, "magFilter", 9729);
            magFilter = mag == 9728 ? 9728 : 9729;
        }

        private static int wrap(int value) { return value == 33071 || value == 33648 ? value : 10497; }
    }

    private static String string(JsonObject o, String key, String fallback) {
        JsonElement value = o.get(key);
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString() ? value.getAsString() : fallback;
    }

    private static boolean bool(JsonObject o, String key, boolean fallback) {
        JsonElement value = o.get(key);
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isBoolean() ? value.getAsBoolean() : fallback;
    }

    private static float number(JsonObject o, String key, float fallback) {
        JsonElement value = o.get(key);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()) return fallback;
        float result = value.getAsFloat();
        return Float.isFinite(result) ? result : fallback;
    }

    private static int integer(JsonObject o, String key, int fallback) { return (int) number(o, key, fallback); }
    private static float unit(float value) { return Math.max(0, Math.min(1, value)); }

    private static float[] vector(JsonObject o, String key, float... fallback) {
        float[] result = fallback.clone();
        if (!(o.get(key) instanceof JsonArray values)) return result;
        for (int i = 0; i < Math.min(result.length, values.size()); i++) {
            JsonElement value = values.get(i);
            if (value.isJsonPrimitive() && value.getAsJsonPrimitive().isNumber()) {
                float n = value.getAsFloat();
                if (Float.isFinite(n)) result[i] = n;
            }
        }
        return result;
    }
}
