#version 330 core
#ifndef MMD_PREVIEW_SAMPLING
#define VRM_SAMPLE(id, image, uv) textureLod(image, uv, 0.0)
#endif

layout(location = 0) in vec3 Position;
layout(location = 1) in vec3 Normal;
layout(location = 2) in vec2 UV0;
layout(location = 3) in vec2 UV1;
layout(location = 4) in vec4 Color;

uniform mat4 ProjMat;
uniform mat4 ModelViewMat;
uniform vec3 LightDir;
uniform int OutlinePass;
uniform int OutlineMode;
uniform float OutlineWidth;
uniform int TextureMask;
uniform sampler2D Texture7;
uniform sampler2D Texture8;
uniform vec4 UvTransform[11];
uniform float UvAngle[11];
uniform int UvSet[11];
uniform vec2 UvScroll;
uniform float UvRotation;
uniform float TimeSeconds;
uniform int UvAnimationMaskChannel;
uniform int OutlineWidthTextureChannel;

out vec2 texCoord0;
out vec2 texCoord1;
out vec4 vertexColor;
out vec3 viewNormal;
out vec3 viewPos;
out vec3 viewLightDir;

vec2 rotateUv(vec2 uv, float angle) {
    float s = sin(angle), c = cos(angle);
    return vec2(c * uv.x - s * uv.y, s * uv.x + c * uv.y);
}

vec2 transformUv(int slot, vec2 uv) {
    return UvTransform[slot].xy + rotateUv(uv * UvTransform[slot].zw, UvAngle[slot]);
}

vec2 sourceUv(int slot) {
    vec2 uv = UvSet[slot] == 1 ? UV1 : UV0;
    return vec2(uv.x, 1.0 - uv.y);
}

vec2 sampleUv(vec2 uv) { return vec2(uv.x, 1.0 - uv.y); }

void main() {
    texCoord0 = UV0;
    texCoord1 = UV1;
    vertexColor = Color;
    mat3 normalMatrix = transpose(inverse(mat3(ModelViewMat)));
    vec3 n = normalMatrix * Normal;
    n = dot(n, n) > 1e-12 ? normalize(n) : vec3(0.0, 0.0, 1.0);
    vec4 position = ModelViewMat * vec4(Position, 1.0);
    viewPos = position.xyz;
    viewNormal = n;
    viewLightDir = mat3(ModelViewMat) * LightDir;

    if (OutlinePass != 0 && OutlineMode != 0 && OutlineWidth > 0.0) {
        float mask = 1.0;
        if ((TextureMask & 256) != 0) {
            mask = VRM_SAMPLE(8, Texture8, sampleUv(transformUv(8, sourceUv(8))))[UvAnimationMaskChannel];
        }
        float width = OutlineWidth;
        if ((TextureMask & 128) != 0) {
            vec2 uv = rotateUv(sourceUv(7) - 0.5, -UvRotation * TimeSeconds * mask) + 0.5 + UvScroll * TimeSeconds * mask;
            width *= VRM_SAMPLE(7, Texture7, sampleUv(transformUv(7, uv)))[OutlineWidthTextureChannel];
        }
        if (OutlineMode == 1) {
            // Imported VRM vertices are in PMX units (12.5 units per metre).
            vec3 objectNormal = dot(Normal, Normal) > 1e-12 ? normalize(Normal) : vec3(0.0, 0.0, 1.0);
            position = ModelViewMat * vec4(Position + objectNormal * width * 12.5, 1.0);
            gl_Position = ProjMat * position;
        } else {
            gl_Position = ProjMat * position;
            // Width is a fraction of viewport height, independent of perspective depth.
            vec2 direction = n.xy;
            if (dot(direction, direction) > 1e-12) {
                direction = normalize(direction);
                direction.x *= abs(ProjMat[0][0] / max(abs(ProjMat[1][1]), 1e-6));
                gl_Position.xy += direction * width * 2.0 * gl_Position.w;
            }
        }
    } else {
        gl_Position = ProjMat * position;
    }
}
