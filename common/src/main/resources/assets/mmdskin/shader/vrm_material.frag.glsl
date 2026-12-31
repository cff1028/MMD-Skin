#version 330 core
#ifndef MMD_PREVIEW_SAMPLING
#define VRM_SAMPLE(id, image, uv) texture(image, uv)
#endif
#ifdef MMD_PREVIEW_SAMPLING
// The menu renders into its own color and depth target with its own light.
#define irisSceneCoverage(z)
#define irisMeasuring() false
#define irisVisibleSurface false
#define irisGain vec3(1.0)
#define irisLightReference(base) vec4(0.0)
#define irisLightDirection(light) (light)
#define irisSceneColor(authored, displayColor) (displayColor)
#else
#include "iris_scene_color.glsl"
#endif

in vec2 texCoord0;
in vec2 texCoord1;
in vec4 vertexColor;
in vec3 viewNormal;
in vec3 viewPos;
in vec3 viewLightDir;

uniform sampler2D Texture0;
uniform sampler2D Texture1;
uniform sampler2D Texture2;
uniform sampler2D Texture3;
uniform sampler2D Texture4;
uniform sampler2D Texture5;
uniform sampler2D Texture6;
uniform sampler2D Texture8;
uniform sampler2D Texture9;
uniform sampler2D Texture10;
uniform vec4 UvTransform[11];
uniform float UvAngle[11];
uniform int UvSet[11];
uniform int TextureMask;
uniform int ColorTextureSrgbMask;
uniform int Kind;
uniform int MaterialFeatures;
uniform int AlphaMode;
uniform int OutlinePass;
uniform int FramebufferSrgb;
uniform vec4 BaseColor;
uniform vec3 Emissive;
uniform float EmissiveStrength;
uniform float Opacity;
uniform float AlphaCutoff;
uniform float LightIntensity;
uniform vec3 ShadeColor;
uniform float ShadingShift;
uniform float ShadeShiftTextureScale;
uniform float Toony;
uniform float GiEqualization;
uniform vec3 RimColor;
uniform float RimLightingMix;
uniform float RimFresnelPower;
uniform float RimLift;
uniform vec3 MatcapFactor;
uniform vec3 OutlineColor;
uniform float OutlineLightingMix;
uniform vec2 UvScroll;
uniform float UvRotation;
uniform float TimeSeconds;
uniform float NormalScale;
uniform float Metallic;
uniform float Roughness;
uniform float OcclusionStrength;
uniform int UvAnimationMaskChannel;
uniform int ShadingShiftMode;
uniform float ShadingGradeRate;
uniform float FogStart;
uniform float FogEnd;
uniform vec4 FogColor;
uniform int FogShape;

layout(location = 0) out vec4 fragColor;

const float PI = 3.14159265359;
float sat(float x) { return clamp(x, 0.0, 1.0); }
vec3 safeNormalize(vec3 value, vec3 fallback) { return dot(value, value) > 1e-12 ? normalize(value) : fallback; }
bool hasTexture(int slot) { return (TextureMask & (1 << slot)) != 0; }
vec3 toLinear(vec3 c) {
    return mix(c / 12.92, pow(max((c + .055) / 1.055, vec3(0.0)), vec3(2.4)), step(vec3(.04045), c));
}
vec3 toSrgb(vec3 c) {
    return mix(c * 12.92, 1.055 * pow(max(c, vec3(0.0)), vec3(1.0 / 2.4)) - .055, step(vec3(.0031308), c));
}
vec3 colorTexture(int slot, vec3 sampled) {
    // Hardware decodes sRGB textures before filtering. Decode raw fallback images only once.
    return (ColorTextureSrgbMask & (1 << slot)) != 0 ? sampled : toLinear(sampled);
}
vec2 rotateUv(vec2 uv, float angle) {
    float s = sin(angle), c = cos(angle);
    return vec2(c * uv.x - s * uv.y, s * uv.x + c * uv.y);
}
vec2 transformUv(int slot, vec2 uv) {
    return UvTransform[slot].xy + rotateUv(uv * UvTransform[slot].zw, UvAngle[slot]);
}
vec2 sourceUv(int slot) {
    vec2 uv = UvSet[slot] == 1 ? texCoord1 : texCoord0;
    return vec2(uv.x, 1.0 - uv.y);
}
vec2 sampleUv(vec2 uv) { return vec2(uv.x, 1.0 - uv.y); }
vec2 materialUv(int slot, float animationMask) {
    vec2 uv = sourceUv(slot);
    // MToon rotates clockwise with glTF's downward V axis. KHR_texture_transform rotates
    // counterclockwise.
    if (MaterialFeatures != 0 && Kind == 1) uv = rotateUv(uv - .5, -UvRotation * TimeSeconds * animationMask) + .5 + UvScroll * TimeSeconds * animationMask;
    return transformUv(slot, uv);
}

vec3 mappedNormal(vec3 n, vec2 uv) {
    vec3 map = VRM_SAMPLE(2, Texture2, sampleUv(uv)).xyz * 2.0 - 1.0;
    map.xy *= NormalScale;
    // Derive the tangent frame from glTF-oriented UVs. This also supports animated,
    // rotated textures and UV1 without requiring a second skinned tangent stream.
    vec3 dx = dFdx(viewPos), dy = dFdy(viewPos);
    vec2 ux = dFdx(uv), uy = dFdy(uv);
    vec3 px = cross(dy, n), py = cross(n, dx);
    vec3 t = px * ux.x + py * uy.x;
    vec3 b = px * ux.y + py * uy.y;
    float length2 = max(dot(t, t), dot(b, b));
    if (length2 < 1e-12) return n;
    float scale = inversesqrt(length2);
    return safeNormalize(mat3(t * scale, b * scale, n) * map, n);
}

vec3 pbrLighting(vec3 albedo, vec3 n, vec3 l, vec3 v, float metallic, float roughness, float ao) {
    float nl = max(dot(n, l), 0.0), nv = max(dot(n, v), .001);
    vec3 h = safeNormalize(l + v, n);
    float nh = max(dot(n, h), 0.0), vh = max(dot(v, h), 0.0);
    float a = max(roughness * roughness, .0025), a2 = a * a;
    float denominator = nh * nh * (a2 - 1.0) + 1.0;
    float distribution = a2 / max(PI * denominator * denominator, 1e-6);
    float k = (roughness + 1.0) * (roughness + 1.0) / 8.0;
    float geometry = nl / max(nl * (1.0 - k) + k, 1e-5) * nv / max(nv * (1.0 - k) + k, 1e-5);
    vec3 f0 = mix(vec3(.04), albedo, metallic);
    vec3 fresnel = f0 + (1.0 - f0) * pow(1.0 - vh, 5.0);
    vec3 specular = distribution * geometry * fresnel / max(4.0 * nl * nv, 1e-5);
    vec3 diffuse = (1.0 - fresnel) * (1.0 - metallic) * albedo / PI;
    return (diffuse + specular) * nl * PI + albedo * (1.0 - metallic) * .2 * ao;
}

void main() {
    irisSceneCoverage(viewPos.z);
    float animationMask = hasTexture(8)
        ? VRM_SAMPLE(8, Texture8, sampleUv(transformUv(8, sourceUv(8))))[UvAnimationMaskChannel] : 1.0;
    vec4 baseTexel = hasTexture(0) ? VRM_SAMPLE(0, Texture0, sampleUv(materialUv(0, animationMask))) : vec4(1.0);
    // Ignore COLOR_0 for MToon. Some exporters put zero alpha there, which would hide the mesh.
    vec4 tint = Kind == 1 ? vec4(1.0) : vertexColor;
    vec4 base = vec4(colorTexture(0, baseTexel.rgb), baseTexel.a) * BaseColor * tint;
    float alpha = AlphaMode == 0 ? 1.0 : base.a;
    if (AlphaMode == 1 && alpha < AlphaCutoff) discard;
    if (AlphaMode == 1) alpha = 1.0;
    alpha *= Opacity;
    if (alpha <= 0.0) discard;
    if (irisMeasuring()) {
        fragColor = irisLightReference(irisVisibleSurface ? base.rgb : base.rgb * LightIntensity);
        return;
    }

    vec3 n = safeNormalize(viewNormal, vec3(0.0, 0.0, 1.0));
    if (!gl_FrontFacing && OutlinePass == 0) n = -n;
    vec3 geometricNormal = n;
    if (hasTexture(2) && Kind != 2) n = mappedNormal(n, materialUv(2, animationMask));
    vec3 l = safeNormalize(irisLightDirection(viewLightDir), vec3(0.0, 0.0, 1.0));
    vec3 v = safeNormalize(-viewPos, vec3(0.0, 0.0, 1.0));
    vec3 rgb;
    vec3 surfaceLight = irisVisibleSurface ? irisGain : vec3(LightIntensity);
    float distanceToCamera = FogShape == 1 ? max(length(viewPos.xz), abs(viewPos.y)) : length(viewPos);
    float fog = (FogEnd > FogStart ? smoothstep(FogStart, FogEnd, distanceToCamera) : step(FogStart, distanceToCamera)) * FogColor.a;
    vec3 fogColor = toLinear(FogColor.rgb);
    bool packFog = irisVisibleSurface && (MaterialFeatures == 0 || Kind != 2);
    // The pack has already fogged the base color. Apply distance fog only to new contributions.
    float accentVisibility = packFog ? 1.0 - fog : 1.0;
    float metallic = MaterialFeatures != 0 ? Metallic : 0.0;
    float roughness = MaterialFeatures != 0 ? Roughness : 1.0;

    if (MaterialFeatures == 0) {
        // The feature toggle retains authored visibility/UVs and uses basic scene lighting.
        rgb = base.rgb * surfaceLight;
    } else if (Kind == 2) {
        rgb = base.rgb;
    } else if (Kind == 1) {
        vec3 shade = ShadeColor;
        if (hasTexture(3)) shade *= colorTexture(3, VRM_SAMPLE(3, Texture3, sampleUv(materialUv(3, animationMask))).rgb);
        float lighting = dot(n, l);
        float shift = ShadingShift;
        if (hasTexture(4)) {
            float sampleValue = VRM_SAMPLE(4, Texture4, sampleUv(materialUv(4, animationMask))).r;
            if (ShadingShiftMode == 1) lighting = (lighting * .5 + .5) * mix(1.0, sampleValue, ShadingGradeRate) * 2.0 - 1.0;
            else shift += sampleValue * ShadeShiftTextureScale;
        }
        float edge = 1.0 - Toony;
        float ramp = edge <= 1e-5 ? step(0.0, lighting + shift) : sat((lighting + shift + edge) / (2.0 * edge));
        vec3 direct = mix(shade, base.rgb, ramp) * .8;
        float gi = mix(.5 + .5 * max(n.y, 0.0), 1.0, GiEqualization) * .2;
        rgb = (direct + base.rgb * gi) * (irisVisibleSurface ? 1.0 : LightIntensity);
        // MToon0 caps base-pass lighting at the lit color, including when its
        // shade texture is absent (white). Rim, MatCap and HDR emission follow.
        if (ShadingShiftMode == 1) rgb = min(rgb, base.rgb);
        if (irisVisibleSurface) rgb *= irisGain;
        vec3 rim = RimColor * pow(sat(1.0 - dot(n, v) + RimLift), max(RimFresnelPower, 1e-5));
        if (hasTexture(6)) {
            vec3 x = safeNormalize(vec3(v.z, 0.0, -v.x), vec3(1.0, 0.0, 0.0));
            vec3 y = safeNormalize(cross(v, x), vec3(0.0, 1.0, 0.0));
            vec2 matcapUv = vec2(dot(x, n), -dot(y, n)) * .495 + .5;
            rim += colorTexture(6, VRM_SAMPLE(6, Texture6, sampleUv(transformUv(6, matcapUv))).rgb) * MatcapFactor;
        }
        if (hasTexture(5)) rim *= colorTexture(5, VRM_SAMPLE(5, Texture5, sampleUv(materialUv(5, animationMask))).rgb);
        rgb += rim * mix(vec3(accentVisibility), surfaceLight, RimLightingMix);
    } else {
        if (hasTexture(9)) {
            vec4 mr = VRM_SAMPLE(9, Texture9, sampleUv(materialUv(9, animationMask)));
            metallic *= mr.b;
            roughness *= mr.g;
        }
        float ao = hasTexture(10) ? mix(1.0, VRM_SAMPLE(10, Texture10, sampleUv(materialUv(10, animationMask))).r, OcclusionStrength) : 1.0;
        rgb = pbrLighting(base.rgb, n, l, v, metallic, roughness, ao) * surfaceLight;
        // The native diffuse receiver already includes orientation. Apply the BRDF relative
        // to our unit diffuse response, retaining the authored normal map and specular lobe.
        if (irisVisibleSurface) rgb /= max(dot(geometricNormal, l), 0.0) + .2;
    }

    vec3 emission = vec3(0.0);
    if (MaterialFeatures != 0 && Kind != 2) {
        emission = Emissive * EmissiveStrength;
        if (hasTexture(1)) emission *= colorTexture(1, VRM_SAMPLE(1, Texture1, sampleUv(materialUv(1, animationMask))).rgb);
        rgb += emission * accentVisibility;
    }
    if (OutlinePass != 0) {
        vec3 ink = packFog ? mix(OutlineColor, fogColor, fog) : OutlineColor;
        rgb = mix(ink, OutlineColor * rgb, OutlineLightingMix);
    }
    if (!packFog) rgb = mix(rgb, fogColor, fog);
    fragColor = vec4(irisSceneColor(rgb, FramebufferSrgb != 0 ? rgb : toSrgb(rgb)), alpha);
}
