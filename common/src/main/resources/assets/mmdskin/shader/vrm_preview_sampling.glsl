// Fixed sampler state lets materials share a pipeline even when their glTF samplers differ.
uniform ivec4 PreviewSampler[11]; // wrapS, wrapT, minFilter, magFilter

vec2 previewTexel(vec2 uv, vec2 size, ivec2 wrap, bool nearest) {
    vec2 mirrored = 1.0 - abs(mod(uv, 2.0) - 1.0);
    uv = mix(uv, mirrored, equal(wrap, ivec2(33648))); // MIRRORED_REPEAT
    vec2 halfTexel = 0.5 / size;
    uv = mix(uv, clamp(uv, halfTexel, 1.0 - halfTexel), notEqual(wrap, ivec2(10497)));
    return nearest ? (floor(uv * size) + 0.5) / size : uv;
}

vec4 previewSample(int slot, sampler2D image, vec2 uv) {
    ivec4 s = PreviewSampler[slot];
#ifdef PREVIEW_VERTEX
    return textureLod(image, previewTexel(uv, vec2(textureSize(image, 0)), s.xy, s.w == 9728), 0.0);
#else
    vec2 dx = dFdx(uv), dy = dFdy(uv), sampleUv = uv, nextUv = uv;
    float nextLevel = 0.0, weight = 0.0;
    // Repeating linear and linear-with-nearest-mip images need only one native filtered sample.
    bool repeatLinear = s.w == 9729 && all(equal(s.xy, ivec2(10497)));
    if (repeatLinear && s.z == 9729) {
        dx = dy = vec2(0.0);
    } else if (!repeatLinear || s.z != 9985) {
        vec2 size = vec2(textureSize(image, 0));
        vec2 tx = dx * size, ty = dy * size;
        float lod = 0.5 * log2(max(1e-8, max(dot(tx, tx), dot(ty, ty))));
        int mode = lod <= 0.0 ? s.w : s.z;
        bool nearest = mode == 9728 || mode == 9984 || mode == 9986;
        lod = mode < 9984 ? 0.0 : clamp(lod, 0.0, floor(log2(max(size.x, size.y))));
        float level = mode < 9986 ? floor(lod + 0.5) : floor(lod);
        float scale = exp2(level);
        vec2 levelSize = max(vec2(1.0), floor(size / scale));
        sampleUv = previewTexel(uv, levelSize, s.xy, nearest);
        dx = vec2(scale / size.x, 0.0);
        dy = vec2(0.0);
        if (mode >= 9986) {
            weight = fract(lod);
            nextLevel = level + 1.0;
            nextUv = previewTexel(uv, max(vec2(1.0), floor(levelSize * 0.5)), s.xy, nearest);
        }
    }
    vec4 color = textureGrad(image, sampleUv, dx, dy);
    if (weight > 0.0) color = mix(color, textureLod(image, nextUv, nextLevel), weight);
    return color;
#endif
}
#define MMD_PREVIEW_SAMPLING
#define VRM_SAMPLE(id, image, uv) previewSample(id, image, uv)
