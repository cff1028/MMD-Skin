#version 150

uniform sampler2D Sampler0;
uniform vec3 MirrorOrigin;
uniform vec3 MirrorRight;
uniform vec3 MirrorUp;
in vec2 texCoord0;
out vec4 fragColor;

void main() {
    vec3 uvq = MirrorOrigin + texCoord0.x * MirrorRight + texCoord0.y * MirrorUp;
    fragColor = vec4(textureProj(Sampler0, uvq).rgb, 1.0);
}
