// Pass IDs match IrisMaterialPass.Pass. Component y selects the sampled image's transfer function.
uniform ivec2 IrisMaterialPass;
uniform sampler2D IrisNativeColor;
uniform sampler2D IrisFrontDepth;
uniform sampler2D IrisOpaqueDepth;
uniform sampler2D IrisBaseReference;
uniform vec3 IrisViewLight;

vec3 irisLightDirection(vec3 modelLight) {
    return dot(IrisViewLight, IrisViewLight) > 0.0 ? IrisViewLight : modelLight;
}

vec3 irisLinear(vec3 c) {
    return mix(pow(max((c + 0.055) / 1.055, vec3(0.0)), vec3(2.4)), c / 12.92, lessThanEqual(c, vec3(0.04045)));
}

vec3 irisSrgb(vec3 linear) {
    return mix(1.055 * pow(max(linear, vec3(0.0)), vec3(1.0 / 2.4)) - 0.055, 12.92 * linear,
               lessThanEqual(linear, vec3(0.0031308)));
}

vec3 irisPrimaries(vec3 c) {
    if (IrisMaterialPass.y != 2) return c;
    return mat3(0.627404, 0.069097, 0.016391,
                0.329283, 0.919540, 0.088013,
                0.043313, 0.011362, 0.895595) * c;
}

float irisPeak(vec3 c) { return max(c.r, max(c.g, c.b)); }

bool irisMeasuring() { return IrisMaterialPass.x == 1 || IrisMaterialPass.x == 4; }
bool irisVisible() { return IrisMaterialPass.x == 5; }
bool irisVisibleSurface = false;
vec3 irisGain = vec3(1.0);
float irisViewDepth;

vec3 irisObserved(ivec2 pixel) {
    vec3 c = max(texelFetch(IrisNativeColor, pixel, 0).rgb, vec3(0.0));
    if (IrisMaterialPass.y == 0) return irisLinear(c);
    if (IrisMaterialPass.y == 3) { c *= c; return c * c; }
    return c;
}

// Encode fourth roots of the observed lighting response to keep dark values representable in FP16.
vec4 irisLightReference(vec3 base) {
    base = irisPrimaries(base);
    float peak = irisPeak(base);
    vec3 observed = irisObserved(ivec2(gl_FragCoord.xy));
    if (peak < 1.0 / 255.0 || (!irisVisibleSurface && irisPeak(observed) <= 0.0)) return vec4(0.0);
    float neutral = irisPeak(observed) / peak;
    vec3 gain = mix(vec3(neutral), observed / max(base, vec3(1e-5)), smoothstep(vec3(0.0), vec3(0.05 * peak), base));
    // The sign distinguishes a directly visible base from one seen through glass/water.
    return vec4(sqrt(sqrt(gain)), irisVisibleSurface ? -irisViewDepth : 1.0);
}

bool irisMatchingReference(vec4 ref) {
    if (!irisVisible()) return ref.a > 0.0;
    // Borrow light only from a nearby surface so overlapping avatars remain independently lit.
    float tolerance = min(0.35, 0.1 * irisViewDepth) + irisViewDepth / 1024.0; // FP16 rounding
    return ref.a < 0.0 && abs(irisViewDepth + ref.a) <= tolerance;
}

vec4 irisReferenceAt(ivec2 pixel) {
    vec4 ref = texelFetch(IrisBaseReference, pixel, 0);
    if (irisMatchingReference(ref)) return ref;
    // A coat or expanded outline can extend a few pixels beyond the depth-writing base.
    ivec2 hi = textureSize(IrisBaseReference, 0) - 1;
    ref = texelFetch(IrisBaseReference, min(pixel + ivec2(3, 0), hi), 0);
    if (irisMatchingReference(ref)) return ref;
    ref = texelFetch(IrisBaseReference, max(pixel - ivec2(3, 0), ivec2(0)), 0);
    if (irisMatchingReference(ref)) return ref;
    ref = texelFetch(IrisBaseReference, min(pixel + ivec2(0, 3), hi), 0);
    if (irisMatchingReference(ref)) return ref;
    ref = texelFetch(IrisBaseReference, max(pixel - ivec2(0, 3), ivec2(0)), 0);
    return irisMatchingReference(ref) ? ref : vec4(0.0);
}

uniform vec4 MmdskinMirrorPlane;
void irisSceneCoverage(float viewZ) {
    if (dot(vec4(gl_FragCoord.xyw, 1.0), MmdskinMirrorPlane) < 0.0) discard;
    if (IrisMaterialPass.x == 0) return;
    irisViewDepth = max(abs(viewZ), 0.0001);
    ivec2 pixel = ivec2(gl_FragCoord.xy);
    if (irisVisible()) {
        // The active depth attachment is used only by the fixed-function depth test.
        vec4 ref = irisReferenceAt(pixel);
        irisVisibleSurface = ref.a < 0.0;
        if (irisVisibleSurface) {
            irisGain = ref.rgb * ref.rgb;
            irisGain *= irisGain;
        }
        return;
    }
    float z = gl_FragCoord.z;
    float tolerance = max(abs(dFdx(z)), abs(dFdy(z))) + 1.0 / 16777216.0;
    float opaque = texelFetch(IrisOpaqueDepth, pixel, 0).r;
    if (z > opaque + tolerance) discard;
    if (IrisMaterialPass.x == 1) return;
    float front = texelFetch(IrisFrontDepth, pixel, 0).r;
    bool visible = front >= opaque || z <= front + tolerance;
    if (IrisMaterialPass.x == 4) {
        irisVisibleSurface = visible;
        // A missing/jittered base can expose bright sky behind a dark silhouette.
        if (visible && abs(opaque - z) > 2.0 * tolerance + 2.0 / 16777216.0) discard;
        return;
    }
    if (visible) discard;
    vec4 ref = irisReferenceAt(pixel);
    if (ref.a > 0.0) {
        if (IrisMaterialPass.x == 3) discard;
        irisGain = ref.rgb * ref.rgb;
        irisGain *= irisGain;
    } else {
        // Without measurable albedo, keep native HDR and preserve emission against a black background.
        if (IrisMaterialPass.y != 0 && IrisMaterialPass.y != 4) discard;
        vec3 background = irisObserved(pixel);
        float peak = irisPeak(background);
        irisGain = peak > 0.0 ? background / peak : vec3(1.0);
    }
}

vec3 irisSceneColor(vec3 authored, vec3 displayColor) {
    if (IrisMaterialPass.x == 0 || irisVisible()) return displayColor;
    vec3 corrected = max(irisPrimaries(authored) * irisGain, vec3(0.0));
    if (IrisMaterialPass.y == 0) {
        return irisSrgb(corrected);
    }
    if (IrisMaterialPass.y == 3) return sqrt(sqrt(corrected));
    return corrected;
}

vec3 irisSceneFromDisplay(vec3 color) {
    if (irisVisible() && IrisMaterialPass.y == 4) return irisLinear(color);
    if (IrisMaterialPass.x == 0 || irisVisible()) return color;
    return irisSceneColor(irisLinear(color), color);
}
