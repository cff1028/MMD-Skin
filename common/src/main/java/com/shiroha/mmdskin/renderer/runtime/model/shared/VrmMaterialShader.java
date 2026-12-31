package com.shiroha.mmdskin.renderer.runtime.model.shared;

import com.shiroha.mmdskin.renderer.pipeline.shader.ShaderCompiler;
import com.shiroha.mmdskin.config.ConfigManager;
import com.shiroha.mmdskin.renderer.compat.IrisMaterialPass;
import com.shiroha.mmdskin.util.AssetsUtil;

import java.nio.FloatBuffer;
import java.util.HashMap;
import java.util.Map;

import static org.lwjgl.opengl.GL33C.*;

public final class VrmMaterialShader implements AutoCloseable {
    private final boolean menuPreview;
    private int program;
    private IrisMaterialPass.ShaderUniforms sceneUniforms;
    private final Map<String, Integer> locations = new HashMap<>();

    public VrmMaterialShader() { this(false); }
    VrmMaterialShader(boolean menuPreview) { this.menuPreview = menuPreview; }

    public boolean init() {
        if (program != 0) return true;
        String vertex = AssetsUtil.getAssetsAsString("shader/vrm_material.vert.glsl");
        String fragment = AssetsUtil.getMaterialFragment("shader/vrm_material.frag.glsl");
        if (menuPreview) {
            String sampling = AssetsUtil.getAssetsAsString("shader/vrm_preview_sampling.glsl");
            vertex = afterVersion(vertex, "#define PREVIEW_VERTEX\n" + sampling);
            fragment = afterVersion(fragment, sampling);
        }
        program = ShaderCompiler.compileRenderProgram(vertex, fragment, menuPreview ? "VRM menu preview" : "VRM material");
        if (program == 0) return false;
        if (!menuPreview) sceneUniforms = new IrisMaterialPass.ShaderUniforms(program);
        return true;
    }

    private static String afterVersion(String shader, String definitions) {
        int line = shader.indexOf('\n') + 1;
        return shader.substring(0, line) + definitions + "\n" + shader.substring(line);
    }

    /** Light direction is in model coordinates, consistent with the existing model renderers. */
    public void use(FloatBuffer projection, FloatBuffer modelView, float lightIntensity,
                    float lightX, float lightY, float lightZ, float timeSeconds) {
        glUseProgram(program);
        glUniformMatrix4fv(location("ProjMat"), false, projection.duplicate().rewind());
        glUniformMatrix4fv(location("ModelViewMat"), false, modelView.duplicate().rewind());
        glUniform3f(location("LightDir"), lightX, lightY, lightZ);
        scalar("LightIntensity", Math.max(0, lightIntensity));
        scalar("TimeSeconds", Float.isFinite(timeSeconds) ? timeSeconds : 0);
        integer("FramebufferSrgb", framebufferEncodesSrgb() ? 1 : 0);
        if (sceneUniforms != null) sceneUniforms.apply();
        setFog(0, Float.MAX_VALUE, 0, 0, 0, 0, 0);
        for (int i = 0; i < VrmMaterial.TEXTURE_SLOTS.length; i++) integer("Texture" + i, i);
    }

    /** Minecraft fog remains effective for emissive and unlit surfaces. shape: 0 sphere, 1 cylinder. */
    public void setFog(float start, float end, float red, float green, float blue, float alpha, int shape) {
        scalar("FogStart", start);
        scalar("FogEnd", end);
        glUniform4f(location("FogColor"), red, green, blue, alpha);
        integer("FogShape", shape);
    }

    public void apply(VrmMaterial material, float opacity, boolean outline) {
        apply(material, opacity, outline, material.textureMask());
    }

    /** opacity is an extra visibility/fade multiplier; baseColor alpha is applied by the shader. */
    public void apply(VrmMaterial m, float opacity, boolean outline, int availableTextureMask) {
        apply(m, opacity, outline, availableTextureMask, 0);
    }

    /** hardwareSrgbMask marks color images decoded before filtering by their sRGB internal format. */
    public void apply(VrmMaterial m, float opacity, boolean outline, int availableTextureMask, int hardwareSrgbMask) {
        apply(m, opacity, outline, availableTextureMask, hardwareSrgbMask, ConfigManager.isVrmMaterialsEnabled());
    }

    public void apply(VrmMaterial m, float opacity, boolean outline, int availableTextureMask,
                      int hardwareSrgbMask, boolean materialFeatures) {
        integer("MaterialFeatures", materialFeatures ? 1 : 0);
        integer("Kind", m.kind.equals("mtoon") ? 1 : m.kind.equals("unlit") ? 2 : 0);
        integer("AlphaMode", m.alphaMode);
        integer("OutlinePass", outline && materialFeatures ? 1 : 0);
        integer("OutlineMode", materialFeatures ? m.outlineMode : 0);
        integer("TextureMask", materialFeatures ? availableTextureMask : availableTextureMask & 1);
        integer("ColorTextureSrgbMask", hardwareSrgbMask);
        vector4("BaseColor", m.baseColor);
        scalar("Opacity", Math.max(0, Math.min(1, opacity)));
        scalar("AlphaCutoff", m.alphaCutoff);
        glUniform2f(location("UvScroll"), m.uvScroll[0], m.uvScroll[1]);
        scalar("UvRotation", m.uvRotation);
        integer("UvAnimationMaskChannel", m.uvAnimationMaskChannel);
        if (!menuPreview && IrisMaterialPass.isBaseReference()) {
            textureTransform(0, m.textures[0]);
            textureTransform(8, m.textures[8]);
            return;
        }
        vector3("Emissive", m.emissive);
        scalar("EmissiveStrength", m.emissiveStrength);
        vector3("ShadeColor", m.shadeColor);
        scalar("ShadingShift", m.shadingShift);
        scalar("ShadeShiftTextureScale", m.shadeShiftTextureScale);
        scalar("Toony", m.toony);
        scalar("GiEqualization", m.giEqualization);
        vector3("RimColor", m.rimColor);
        scalar("RimLightingMix", m.rimLightingMix);
        scalar("RimFresnelPower", m.rimFresnelPower);
        scalar("RimLift", m.rimLift);
        vector3("MatcapFactor", m.matcapFactor);
        scalar("OutlineWidth", m.outlineWidth);
        vector3("OutlineColor", m.outlineColor);
        scalar("OutlineLightingMix", m.outlineLightingMix);
        scalar("NormalScale", m.normalScale);
        scalar("Metallic", m.metallic);
        scalar("Roughness", m.roughness);
        scalar("OcclusionStrength", m.occlusionStrength);
        integer("OutlineWidthTextureChannel", m.outlineWidthTextureChannel);
        integer("ShadingShiftMode", m.shadingShiftMode);
        scalar("ShadingGradeRate", m.shadingGradeRate);
        for (int i = 0; i < m.textures.length; i++) textureTransform(i, m.textures[i]);
    }

    private void textureTransform(int i, VrmMaterial.TextureInfo t) {
        if (menuPreview) glUniform4i(location("PreviewSampler[" + i + "]"), t.wrapS, t.wrapT, t.minFilter, t.magFilter);
        glUniform4f(location("UvTransform[" + i + "]"), t.offset[0], t.offset[1], t.scale[0], t.scale[1]);
        scalar("UvAngle[" + i + "]", t.rotation);
        integer("UvSet[" + i + "]", t.texCoord);
    }

    public int getProgram() { return program; }

    private static boolean framebufferEncodesSrgb() {
        if (!glIsEnabled(GL_FRAMEBUFFER_SRGB)) return false;
        int attachment = glGetInteger(GL_DRAW_BUFFER0);
        if (attachment == GL_NONE) return false;
        if (glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING) == 0) {
            // Default framebuffer queries require a specific left/right attachment,
            // whereas GL_DRAW_BUFFER0 commonly reports the aggregate FRONT/BACK enum.
            attachment = switch (attachment) {
                case GL_BACK -> GL_BACK_LEFT;
                case GL_RIGHT -> GL_FRONT_RIGHT;
                case GL_FRONT, GL_LEFT, GL_FRONT_AND_BACK -> GL_FRONT_LEFT;
                default -> attachment;
            };
        }
        return glGetFramebufferAttachmentParameteri(GL_DRAW_FRAMEBUFFER, attachment,
                GL_FRAMEBUFFER_ATTACHMENT_COLOR_ENCODING) == GL_SRGB;
    }
    private int location(String name) { return locations.computeIfAbsent(name, key -> glGetUniformLocation(program, key)); }
    private void integer(String name, int value) { glUniform1i(location(name), value); }
    private void scalar(String name, float value) { glUniform1f(location(name), value); }
    private void vector3(String name, float[] value) { glUniform3f(location(name), value[0], value[1], value[2]); }
    private void vector4(String name, float[] value) { glUniform4f(location(name), value[0], value[1], value[2], value[3]); }

    @Override public void close() {
        if (program != 0) glDeleteProgram(program);
        program = 0;
        locations.clear();
    }
}
