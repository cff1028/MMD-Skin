package com.shiroha.mmdskin.renderer.runtime.model.shared;

import com.shiroha.mmdskin.renderer.compat.IrisMaterialPassTestAccess;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;

import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.glfw.GLFW.*;
import static org.lwjgl.opengl.GL33C.*;

@EnabledIfSystemProperty(named = "mmdskin.test.gl", matches = "true")
class VrmMaterialShaderGlTest {
    private static long window;
    private static VrmMaterialShader shader;
    private static int vao, positions, uvs, framebuffer, colorTarget;
    private static final int[] textures = new int[11];
    private static final FloatBuffer IDENTITY = BufferUtils.createFloatBuffer(16).put(new float[]{
            1,0,0,0, 0,1,0,0, 0,0,1,0, 0,0,0,1}).flip();

    @BeforeAll static void openContext() {
        assertTrue(glfwInit(), "GLFW initialization must succeed when GL tests are explicitly enabled");
        glfwWindowHint(GLFW_VISIBLE, GLFW_FALSE);
        glfwWindowHint(GLFW_CONTEXT_VERSION_MAJOR, 3);
        glfwWindowHint(GLFW_CONTEXT_VERSION_MINOR, 3);
        glfwWindowHint(GLFW_OPENGL_PROFILE, GLFW_OPENGL_CORE_PROFILE);
        window = glfwCreateWindow(32, 32, "VRM material regression", 0, 0);
        assertNotEquals(0, window);
        glfwMakeContextCurrent(window);
        GL.createCapabilities();
        shader = new VrmMaterialShader();
        assertTrue(shader.init(), "Production VRM GLSL must compile and link");
        vao = glGenVertexArrays();
        glBindVertexArray(vao);
        positions = glGenBuffers();
        glBindBuffer(GL_ARRAY_BUFFER, positions);
        glBufferData(GL_ARRAY_BUFFER, new float[]{-1,-1,-0.5f, 3,-1,-0.5f, -1,3,-0.5f}, GL_STATIC_DRAW);
        glVertexAttribPointer(0, 3, GL_FLOAT, false, 0, 0);
        glEnableVertexAttribArray(0);
        uvs = glGenBuffers();
        glBindBuffer(GL_ARRAY_BUFFER, uvs);
        glBufferData(GL_ARRAY_BUFFER, new float[]{0,0, 2,0, 0,2}, GL_STATIC_DRAW);
        glVertexAttribPointer(2, 2, GL_FLOAT, false, 0, 0);
        glEnableVertexAttribArray(2);
        glVertexAttrib4f(4, 1,1,1,1);
        glVertexAttrib3f(1, 0,0,1);
        glVertexAttrib2f(3, .75f,0.75f);
        for (int i = 0; i < textures.length; i++) textures[i] = glGenTextures();
        colorTarget = glGenTextures();
        glBindTexture(GL_TEXTURE_2D, colorTarget);
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA32F, 32,32,0,GL_RGBA,GL_FLOAT,(ByteBuffer)null);
        framebuffer = glGenFramebuffers();
        glBindFramebuffer(GL_FRAMEBUFFER, framebuffer);
        glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, colorTarget, 0);
        assertEquals(GL_FRAMEBUFFER_COMPLETE, glCheckFramebufferStatus(GL_FRAMEBUFFER));
        glViewport(0,0,32,32);
        glDisable(GL_DEPTH_TEST);
        glDisable(GL_CULL_FACE);
        glDisable(GL_BLEND);
        glDisable(GL_SCISSOR_TEST);
    }

    @BeforeEach void reset() {
        targetFormat(GL_RGBA32F);
        for (int i = 0; i < textures.length; i++) texture(i, 1,1, 255,255,255,255);
        glDisable(GL_FRAMEBUFFER_SRGB);
        glVertexAttrib4f(4, 1,1,1,1);
        glVertexAttrib3f(1, 0,0,1);
        glVertexAttrib2f(3, .75f,0.75f);
        glBindFramebuffer(GL_FRAMEBUFFER, framebuffer);
        glClearColor(0,0,0,0);
        glClear(GL_COLOR_BUFFER_BIT);
    }

    @AfterEach void checkErrors() { assertEquals(GL_NO_ERROR, glGetError(), "Unexpected GL error"); }

    @AfterAll static void closeContext() {
        if (window == 0) return;
        shader.close();
        glDeleteBuffers(positions);
        glDeleteBuffers(uvs);
        glDeleteVertexArrays(vao);
        glDeleteFramebuffers(framebuffer);
        glDeleteTextures(colorTarget);
        for (int texture : textures) glDeleteTextures(texture);
        glfwMakeContextCurrent(0);
        GL.setCapabilities(null);
        glfwDestroyWindow(window);
        glfwTerminate();
    }

    @Test void menuPreviewRetainsAuthoredAddressingAndFilteringWithFixedTextureBindings() {
        texture(0, 2, 2, 240,40,15,255, 15,255,10,255, 5,10,240,255, 210,220,160,255);
        glGenerateMipmap(GL_TEXTURE_2D);
        int[][] settings = {{GL_REPEAT, GL_NEAREST, GL_NEAREST}, {GL_MIRRORED_REPEAT, GL_LINEAR, GL_LINEAR},
                {GL_CLAMP_TO_EDGE, GL_NEAREST_MIPMAP_LINEAR, GL_NEAREST}, {GL_REPEAT, GL_LINEAR_MIPMAP_NEAREST, GL_LINEAR},
                {GL_REPEAT, GL_LINEAR, GL_LINEAR}, {GL_REPEAT, GL_LINEAR_MIPMAP_LINEAR, GL_LINEAR}};
        try (var preview = new VrmMaterialShader(true)) {
            assertTrue(preview.init());
            for (var sampler : settings) {
                for (int scale : new int[]{1, 24, 64}) {
                    var material = VrmMaterial.parse("""
                            {"kind":"unlit","textures":{"baseColor":{"wrapS":%d,"wrapT":%d,"minFilter":%d,
                             "magFilter":%d,"offset":[1.17,-0.9],"scale":[%d,%d]}}}
                            """.formatted(sampler[0], sampler[0], sampler[1], sampler[2], scale, scale));
                    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, sampler[0]);
                    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, sampler[0]);
                    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, sampler[1]);
                    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, sampler[2]);
                    shader.use(IDENTITY, IDENTITY, 1, 0, 0, 1, 0);
                    shader.apply(material, 1, false, 1, 0, true);
                    float[] expected = raster();
                    if (scale == 24 && sampler[1] >= GL_NEAREST_MIPMAP_LINEAR) {
                        // A 2px image spanning 32/24 screen pixels has LOD log2(1.5).
                        // Sample each authored mip independently: implicit LOD precision varies by driver.
                        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAX_LEVEL, 0);
                        float[] near = raster();
                        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAX_LEVEL, 1);
                        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_BASE_LEVEL, 1);
                        float[] far = raster();
                        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_BASE_LEVEL, 0);
                        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAX_LEVEL, 1000);
                        float mix = (float)(Math.log(1.5) / Math.log(2));
                        for (int c = 0; c < 4; c++) expected[c] = near[c] + mix * (far[c] - near[c]);
                    }
                    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_REPEAT);
                    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_REPEAT);
                    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR_MIPMAP_NEAREST);
                    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
                    preview.use(IDENTITY, IDENTITY, 1, 0, 0, 1, 0);
                    preview.apply(material, 1, false, 1, 0, true);
                    assertArrayEquals(expected, raster(), .012f, java.util.Arrays.toString(sampler) + " at scale " + scale);
                }
            }
        }
    }

    @Test void disabledFeaturesKeepMtoonBaseTextureAndVisibilityWithoutEffectsOrAnimation() {
        texture(0,2,1,128,64,32,255,0,255,0,0);
        glVertexAttrib2f(3,.25f,.5f);
        glVertexAttrib4f(4,0,0,0,0);
        var material=VrmMaterial.parse("""
                {"kind":"mtoon","shadingShiftMode":1,"alphaMode":"MASK","baseColor":[1,1,1,0.8],
                 "shadeColor":[1,1,1],"emissive":[4,3,2],"rimColor":[2,2,2],"rimLift":1,
                 "outlineMode":2,"outlineWidth":1,"uvScroll":[0.5,0],
                 "textures":{"baseColor":{"texCoord":1}}}
                """);
        shader.use(IDENTITY,IDENTITY,1,0,0,1,1);
        shader.apply(material,1,false,2047,0,false);
        assertArrayEquals(new float[]{128/255f,64/255f,32/255f,1},raster(),.003f,
                "Disabling features retains the static base texture and ignores MToon zero vertex alpha");
        shader.use(IDENTITY,IDENTITY,0,0,0,1,1);
        shader.apply(material,1,false,2047,0,false);
        assertArrayEquals(new float[]{0,0,0,1},raster(),.001f,
                "Basic rendering follows scene light without emission, rim or MatCap");
    }

    @Test void materialEffectsCanBeReenabledOnTheSameShaderAndMaterial() {
        var material=VrmMaterial.parse("""
                {"kind":"mtoon","shadingShiftMode":1,"baseColor":[0,0,0,1],"emissive":[2,0,0]}
                """);
        shader.use(IDENTITY,IDENTITY,0,0,0,1,0);
        shader.apply(material,1,false,0,0,false);
        assertArrayEquals(new float[]{0,0,0,1},raster(),.001f);
        shader.apply(material,1,false,0,0,true);
        assertTrue(raster()[0]>1.3f,"Reenabling restores the original HDR emission");
        shader.apply(material,1,false,0,0,false);
        assertArrayEquals(new float[]{0,0,0,1},raster(),.001f);
    }

    @Test void disabledFeaturesPreserveAuthoredMaskAndPbrVertexAlpha() {
        texture(0,1,1,255,255,255,128);
        glVertexAttrib4f(4,1,1,1,0);
        var mtoon=VrmMaterial.parse("{\"kind\":\"mtoon\",\"alphaMode\":\"MASK\",\"alphaCutoff\":0.6}");
        shader.use(IDENTITY,IDENTITY,1,0,0,1,0);
        shader.apply(mtoon,1,false,1,0,false);
        assertEquals(0,raster()[3],.001f,"Authored texture alpha must still cut out the surface");
        texture(0,1,1,255,255,255,255);
        var pbr=VrmMaterial.parse("{\"kind\":\"pbr\",\"alphaMode\":\"MASK\"}");
        shader.apply(pbr,1,false,1,0,false);
        assertEquals(0,raster()[3],.001f,"PBR keeps vertex alpha even in basic rendering");
    }

    @Test void emissiveTextureIsSrgbAndSurvivesZeroWorldLightWithoutChangingAlpha() {
        texture(1,1,1, 128,64,0,0);
        float[] pixel = draw("{\"baseColor\":[0,0,0,1],\"emissive\":[0.5,0.5,0.5],\"emissiveStrength\":2}", 0, 1, 2);
        assertEquals(128f/255, pixel[0], .003);
        assertEquals(64f/255, pixel[1], .003);
        assertEquals(0, pixel[2], .001);
        assertEquals(1, pixel[3], .001, "Emission map alpha must not control material opacity");
    }

    @Test void factorOnlyEmissionAndStrengthRemainHdr() {
        float[] pixel = draw("{\"baseColor\":[0,0,0,1],\"emissive\":[0.25,0,0],\"emissiveStrength\":8}", 0,1,0);
        assertTrue(pixel[0] > 1.3, "HDR strength must not be clamped to a unit color");
        assertEquals(0, pixel[1], .001);
    }

    @Test void packShadowAffectsMtoonAndPbrWhileEmissionUnlitAndUnlitOutlinesKeepTheirColor() {
        int reference = glGenTextures();
        glActiveTexture(GL_TEXTURE14);
        glBindTexture(GL_TEXTURE_2D, reference);
        var samples = BufferUtils.createFloatBuffer(32 * 32 * 4);
        for (int y = 0; y < 32; y++) {
            for (int x = 0; x < 32; x++) {
                float sunlight = x < 16 ? 0 : 1;
                samples.put(sunlight).put(sunlight).put(sunlight).put(-.5f);
            }
        }
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA16F, 32, 32, 0, GL_RGBA, GL_FLOAT, samples.flip());
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
        glActiveTexture(GL_TEXTURE0);
        try {
            IrisMaterialPassTestAccess.drawVisible(() -> {
                for (String kind : new String[]{"mtoon", "pbr"}) {
                    var material = VrmMaterial.parse("""
                            {"kind":"%s","baseColor":[0.4,0.4,0.4,1],"shadeColor":[0.4,0.4,0.4],
                             "metallic":0,"emissive":[0,0.25,0]}
                            """.formatted(kind));
                    shader.use(IDENTITY, IDENTITY, .12f, 0, 0, 1, 0);
                    shader.apply(material, 1, false, 0, 0, true);
                    raster();
                    assertArrayEquals(new float[]{0, .5371f, 0, 1}, pixelAt(8, 16), .004f, kind);
                    assertTrue(pixelAt(24, 16)[0] > .6f, kind + " must use the pack's sunlight");
                }
                var unlit = VrmMaterial.parse("{\"kind\":\"unlit\",\"baseColor\":[0.25,0,0,1]}");
                shader.apply(unlit, 1, false, 0, 0, true);
                raster();
                assertArrayEquals(new float[]{.5371f, 0, 0, 1}, pixelAt(8, 16), .004f);
                assertArrayEquals(pixelAt(8, 16), pixelAt(24, 16), .001f);
                var outline = VrmMaterial.parse("""
                        {"kind":"mtoon","outlineColor":[0,0,0.25],"outlineLightingMix":0}
                        """);
                shader.apply(outline, 1, true, 0, 0, true);
                raster();
                assertArrayEquals(new float[]{0, 0, .5371f, 1}, pixelAt(8, 16), .004f);
                assertArrayEquals(pixelAt(8, 16), pixelAt(24, 16), .001f);
                shader.setFog(0, .01f, 1, 0, 0, 1, 0);
                shader.apply(unlit, 1, false, 0, 0, false);
                raster();
                assertArrayEquals(new float[]{0, 0, 0, 1}, pixelAt(8, 16), .004f,
                        "The pack's resolved diffuse color already includes distance fog");
                shader.apply(unlit, 1, false, 0, 0, true);
                raster();
                assertArrayEquals(new float[]{1, 0, 0, 1}, pixelAt(8, 16), .004f,
                        "Authored unlit material still participates in distance fog");
            });
        } finally {
            glDeleteTextures(reference);
        }
    }

    @Test void unlitIgnoresWorldLightAndPbrEmission() {
        float[] dark = draw("{\"kind\":\"unlit\",\"baseColor\":[0.25,0,0,1],\"emissive\":[0,1,0]}",0,1,0);
        assertEquals(.5371, dark[0], .003);
        assertEquals(0, dark[1], .001);
        float[] lit = draw("{\"kind\":\"unlit\",\"baseColor\":[0.25,0,0,1]}",1,1,0);
        assertArrayEquals(dark, lit, .001f);
    }

    @Test void opaqueIgnoresAllAuthoredAlphaButKeepsExternalVisibility() {
        texture(0,1,1,255,255,255,0);
        glVertexAttrib4f(4,1,1,1,0);
        float[] pixel = draw("{\"kind\":\"unlit\",\"baseColor\":[1,0,0,0]}",0,0.4f,1);
        assertEquals(1, pixel[0], .001);
        assertEquals(.4, pixel[3], .001);
    }

    @Test void alphaMaskUsesTextureFactorAndVertexAlphaAndOutputsOpaqueFragments() {
        texture(0,1,1,255,255,255,204);
        glVertexAttrib4f(4,1,1,1,0.5f);
        String json = "{\"kind\":\"unlit\",\"alphaMode\":\"MASK\",\"baseColor\":[1,0,0,0.5],\"alphaCutoff\":0.19}";
        assertEquals(1, draw(json,0,1,1)[3], .001);
        assertEquals(0, draw(json.replace(".19", ".21"),0,1,1)[3], .001);
    }

    @Test void blendPreservesTextureFactorVertexAndExternalOpacity() {
        texture(0,1,1,255,255,255,204);
        glVertexAttrib4f(4,1,1,1,0.5f);
        float[] pixel = draw("{\"kind\":\"unlit\",\"alphaMode\":\"BLEND\",\"baseColor\":[1,0,0,0.5]}",0,0.5f,1);
        assertEquals(.1, pixel[3], .001);
    }

    @Test void bothMtoonVersionsIgnoreVertexRgbaOnLitAndShadedSurfaces() {
        texture(0,1,1,128,192,64,255);
        for (int legacy : new int[]{0,1}) {
            String json = "{\"kind\":\"mtoon\",\"alphaMode\":\"MASK\",\"shadingShiftMode\":" + legacy
                    + ",\"shadeColor\":[0.3,0.5,0.7],\"toony\":1}";
            for (float direction : new float[]{-1,1}) {
                shader.use(IDENTITY,IDENTITY,1,0,0,direction,0);
                shader.apply(VrmMaterial.parse(json),1,false,1);
                glVertexAttrib4f(4,1,1,1,1);
                float[] expected = raster();
                glVertexAttrib4f(4,.2f,.08f,0,0); // zhao's COLOR_0 has zero alpha and nonwhite RGB.
                float[] actual = raster();
                assertEquals(1,actual[3],.001,"MToon MASK must not discard a surface due to COLOR_0 alpha");
                assertArrayEquals(expected,actual,.001f,"MToon lit and shade colors must ignore COLOR_0 RGB");
            }
        }
    }

    @Test void bothMtoonVersionsStillCutOutUsingBaseTextureAndFactorAlpha() {
        texture(0,1,1,255,255,255,128);
        glVertexAttrib4f(4,0,0,0,0);
        for (int legacy : new int[]{0,1}) {
            String json = "{\"kind\":\"mtoon\",\"alphaMode\":\"MASK\",\"shadingShiftMode\":" + legacy
                    + ",\"baseColor\":[1,1,1,0.8],\"alphaCutoff\":0.4}";
            assertEquals(1,draw(json,1,1,1)[3],.001);
            assertEquals(0,draw(json.replace(":0.4",":0.5"),1,1,1)[3],.001,
                    "Ignoring COLOR_0 must not disable authored cutout");
        }
    }

    @Test void bothMtoonVersionsKeepTextureFactorAndExternalBlendOpacity() {
        texture(0,1,1,255,255,255,128);
        glVertexAttrib4f(4,0,0,0,0);
        for (int legacy : new int[]{0,1}) {
            String json = "{\"kind\":\"mtoon\",\"alphaMode\":\"BLEND\",\"shadingShiftMode\":" + legacy
                    + ",\"baseColor\":[1,1,1,0.8]}";
            assertEquals(128/255f*.8f*.5f,draw(json,1,.5f,1)[3],.001);
        }
    }

    @Test void pbrAndUnlitStillUseVertexRgbAndAlpha() {
        for (String kind : new String[]{"pbr","unlit"}) {
            String json = "{\"kind\":\"" + kind + "\",\"alphaMode\":\"BLEND\",\"baseColor\":[1,1,1,1]}";
            glVertexAttrib4f(4,1,1,1,1);
            float[] expected = draw(json.replace("[1,1,1,1]","[0,1,0,0.5]"),1,1,0);
            glVertexAttrib4f(4,0,1,0,.5f);
            assertArrayEquals(expected,draw(json,1,1,0),.001f);
            glVertexAttrib4f(4,1,1,1,0);
            assertEquals(0,draw(json.replace("BLEND","MASK"),1,1,0)[3],.001);
        }
    }

    @Test void shadeTextureIsIndependentOfBaseTextureAndToonyOneIsFinite() {
        texture(0,1,1,255,0,0,255);
        texture(3,1,1,0,0,255,255);
        shader.use(IDENTITY,IDENTITY,1,0,0,-1,0);
        shader.apply(VrmMaterial.parse("{\"kind\":\"mtoon\",\"shadeColor\":[1,1,1],\"toony\":1}"),1,false,9);
        float[] pixel = raster();
        assertTrue(pixel[2] > .9, "Shadow must retain the independent blue shade texture");
        assertTrue(pixel[0] < .5, "Shade must not multiply the red base texture");
        for (float value : pixel) assertTrue(Float.isFinite(value));
    }

    @Test void legacyMtoonMissingShadeCannotBrightenBlackOrDarkBaseTexels() {
        String json = """
                {"kind":"mtoon","shadingShiftMode":1,"shadeColor":[0.933,0.621,0.710],"toony":1}
                """;
        for (int value : new int[]{0, 32}) {
            texture(0,1,1,value,value,value,255);
            shader.use(IDENTITY,IDENTITY,1,0,0,-1,0);
            shader.apply(VrmMaterial.parse(json),1,false,1);
            assertArrayEquals(new float[]{value / 255f,value / 255f,value / 255f,1}, raster(), .003f,
                    "VRM0's white default shade texture must not make dark non-emissive regions glow");
        }
    }

    @Test void legacyMtoonAlsoCapsAnExplicitBrightShadeTextureToTheBaseColor() {
        texture(0,1,1,32,48,64,255);
        texture(3,1,1,160,192,224,255);
        shader.use(IDENTITY,IDENTITY,1,0,0,-1,0);
        shader.apply(VrmMaterial.parse("""
                {"kind":"mtoon","shadingShiftMode":1,"shadeColor":[1,1,1],"toony":1}
                """),1,false,9);
        assertArrayEquals(new float[]{32 / 255f,48 / 255f,64 / 255f,1}, raster(), .003f,
                "Legacy lighting cap must apply even when a bright shade map is explicitly authored");
    }

    @Test void legacyMtoonLightingCapPreservesEmissiveRegionsAndHdrStrength() {
        texture(1,2,1,0,0,0,255,255,128,0,0);
        String json = """
                {"kind":"mtoon","shadingShiftMode":1,"baseColor":[0,0,0,1],
                 "shadeColor":[1,1,1],"toony":1,"emissive":[2,2,2],
                 "textures":{"emissive":{"texCoord":1}}}
                """;
        shader.use(IDENTITY,IDENTITY,1,0,0,-1,0);
        shader.apply(VrmMaterial.parse(json),1,false,2);
        glVertexAttrib2f(3,.25f,.5f);
        assertArrayEquals(new float[]{0,0,0,1}, raster(), .001f,
                "Black emission-map regions must stay black under a bright legacy shade color");
        glVertexAttrib2f(3,.75f,.5f);
        float[] lit = raster();
        assertTrue(lit[0] > 1.3, "The old lighting cap must run before HDR emission is added");
        assertEquals(.6885,lit[1],.004, "The emissive texture must retain its color and linear factor");
        assertEquals(0,lit[2],.001);
        assertEquals(1,lit[3],.001);
        assertArrayEquals(lit,draw(json,0,1,2),.001f,
                "Authored emission must also survive zero scene light unchanged");
    }

    @Test void mtoonOneCanStillUseAShadeColorBrighterThanTheBase() {
        shader.use(IDENTITY,IDENTITY,1,0,0,-1,0);
        shader.apply(VrmMaterial.parse("""
                {"kind":"mtoon","shadingShiftMode":0,"baseColor":[0,0,0,1],
                 "shadeColor":[1,0.5,0.25],"toony":1}
                """),1,false,0);
        assertArrayEquals(new float[]{.9063f,.6652f,.4845f,1},raster(),.003f,
                "VRM1 must retain its independent shade colors without the legacy lighting cap");
    }

    @Test void uvSetAndPerTextureTransformSelectIndependentPixels() {
        texture(1,2,1, 255,0,0,255, 0,255,0,255);
        String json = "{\"baseColor\":[0,0,0,1],\"emissive\":[1,1,1],\"textures\":{\"emissive\":{\"texCoord\":1}}}";
        float[] green = draw(json,0,1,2);
        assertTrue(green[1] > .99 && green[0] < .01);
        json = json.replace("\"texCoord\":1", "\"texCoord\":1,\"offset\":[-0.5,0]");
        float[] red = draw(json,0,1,2);
        assertTrue(red[0] > .99 && red[1] < .01);
    }

    @Test void mtoonScrollUsesMaskBlueAndLegacyMaskRed() {
        texture(1,2,1,255,0,0,255,0,255,0,255);
        texture(8,1,1,255,0,0,255);
        glVertexAttrib2f(3,0.25f,0.5f);
        String json = "{\"kind\":\"mtoon\",\"baseColor\":[0,0,0,1],\"emissive\":[1,1,1],\"uvScroll\":[0.5,0],\"textures\":{\"emissive\":{\"texCoord\":1}}}";
        shader.use(IDENTITY,IDENTITY,0,0,0,1,1);
        shader.apply(VrmMaterial.parse(json),1,false,258);
        float[] red = raster();
        assertTrue(red[0] > .99 && red[1] < .01, "VRM1 mask B=0 stops animation");
        shader.apply(VrmMaterial.parse(json.replace("\"kind\"", "\"uvAnimationMaskChannel\":0,\"kind\"")),1,false,258);
        float[] green = raster();
        assertTrue(green[1] > .99 && green[0] < .01, "VRM0 mask R=1 allows animation");
    }

    @Test void normalTextureChangesLightingAndZeroUvDerivativeRemainsFinite() {
        String json = "{\"kind\":\"mtoon\",\"shadeColor\":[0,0,0],\"toony\":1}";
        float[] front = draw(json,1,1,0);
        texture(2,1,1,128,128,0,255);
        float[] back = draw(json,1,1,4);
        assertTrue(front[0] > back[0] + .3, "Normal map must change the toon lighting result");
        shader.use(IDENTITY,IDENTITY,1,0,0,1,0);
        shader.apply(VrmMaterial.parse(json.replace("\"kind\"", "\"textures\":{\"normal\":{\"texCoord\":1}},\"kind\"")),1,false,4);
        for (float value : raster()) assertTrue(Float.isFinite(value));
    }

    @Test void rimMaskAffectsMatcapAndParametricRimTogether() {
        texture(6,1,1,0,255,0,255);
        texture(5,1,1,0,0,0,255);
        String json = "{\"kind\":\"mtoon\",\"baseColor\":[0,0,0,1],\"rimColor\":[1,0,0],\"rimLift\":1,\"rimLightingMix\":0}";
        float[] both = draw(json,0,1,64);
        assertTrue(both[0] > .99 && both[1] > .99);
        float[] masked = draw(json,0,1,96);
        assertEquals(0, masked[0], .001);
        assertEquals(0, masked[1], .001);
    }

    @Test void fogIncludesEmissionAndOutlineLightingIncludesEmission() {
        String json = "{\"kind\":\"mtoon\",\"baseColor\":[0,0,0,1],\"emissive\":[1,0,0],\"outlineColor\":[1,1,1],\"outlineLightingMix\":1}";
        shader.use(IDENTITY,IDENTITY,0,0,0,1,0);
        shader.apply(VrmMaterial.parse(json),1,true,0);
        assertTrue(raster()[0] > .99, "Lit outline includes the emissive contribution");
        shader.apply(VrmMaterial.parse(json),1,false,0);
        shader.setFog(0,0.1f,0,0,1,1,0);
        float[] fog = raster();
        assertEquals(0,fog[0],0.001);
        assertEquals(1,fog[2],0.001);
    }

    @Test void srgbFlagOnLinearAttachmentsStillRequiresShaderEncoding() {
        glEnable(GL_FRAMEBUFFER_SRGB);
        float[] pixel = draw("{\"kind\":\"unlit\",\"baseColor\":[0.25,0,0,1]}",0,1,0);
        // Enabling FRAMEBUFFER_SRGB does not convert linear floating point or RGBA8 attachments.
        assertEquals(.5371, pixel[0], .003);
        targetFormat(GL_RGBA8);
        pixel = draw("{\"kind\":\"unlit\",\"baseColor\":[0.25,0,0,1]}",0,1,0);
        assertEquals(.5371, pixel[0], .004);
    }

    @Test void actualSrgbAttachmentEncodesExactlyOnce() {
        targetFormat(GL_SRGB8_ALPHA8);
        glEnable(GL_FRAMEBUFFER_SRGB);
        float[] pixel = draw("{\"kind\":\"unlit\",\"baseColor\":[0.25,0,0,1]}",0,1,0);
        assertEquals(.5371, pixel[0], .004);
        glDisable(GL_FRAMEBUFFER_SRGB);
        pixel = draw("{\"kind\":\"unlit\",\"baseColor\":[0.25,0,0,1]}",0,1,0);
        assertEquals(.5371, pixel[0], .004, "Disabled hardware conversion still needs one shader encode");
    }

    @Test void defaultFramebufferColorEncodingQueryUsesSpecificAttachment() {
        glBindFramebuffer(GL_FRAMEBUFFER, 0);
        glEnable(GL_FRAMEBUFFER_SRGB);
        shader.use(IDENTITY,IDENTITY,1,0,0,1,0);
        assertEquals(GL_NO_ERROR, glGetError(), "BACK must be queried as BACK_LEFT");
        glBindFramebuffer(GL_FRAMEBUFFER, framebuffer);
    }

    @Test void hardwareSrgbTexturesFilterInLinearSpaceWithoutDoubleDecoding() {
        glActiveTexture(GL_TEXTURE1);
        glBindTexture(GL_TEXTURE_2D, textures[1]);
        ByteBuffer blackWhite = BufferUtils.createByteBuffer(8);
        blackWhite.put(new byte[]{0,0,0,(byte)255,(byte)255,(byte)255,(byte)255,(byte)255}).flip();
        glTexImage2D(GL_TEXTURE_2D,0,GL_SRGB8_ALPHA8,2,1,0,GL_RGBA,GL_UNSIGNED_BYTE,blackWhite);
        glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MIN_FILTER,GL_LINEAR);
        glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MAG_FILTER,GL_LINEAR);
        glVertexAttrib2f(3,0.5f,0.5f);
        String json = "{\"baseColor\":[0,0,0,1],\"emissive\":[1,1,1],\"textures\":{\"emissive\":{\"texCoord\":1}}}";
        shader.use(IDENTITY,IDENTITY,0,0,0,1,0);
        shader.apply(VrmMaterial.parse(json),1,false,2,2);
        assertEquals(.7354,raster()[0],.004, "Black/white midpoint is linear 0.5, encoded around 188/255");

        glGenerateMipmap(GL_TEXTURE_2D);
        glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MIN_FILTER,GL_NEAREST_MIPMAP_NEAREST);
        json = "{\"baseColor\":[0,0,0,1],\"emissive\":[1,1,1],\"textures\":{\"emissive\":{\"scale\":[128,128]}}}";
        shader.apply(VrmMaterial.parse(json),1,false,2,2);
        assertEquals(.7354,raster()[0],.008, "Mipmap generation must preserve the linear average");
    }

    @Test void outlineWidthModesUseMetresOrScreenHeightAndTextureChannels() {
        glVertexAttrib3f(1,1,0,0);
        for (int mode : new int[]{1,2}) {
            String json = "{\"kind\":\"mtoon\",\"outlineMode\":" + mode
                    + ",\"outlineWidth\":0.02,\"outlineColor\":[1,1,1],\"outlineLightingMix\":0}";
            shader.use(IDENTITY,IDENTITY,1,0,0,1,0);
            shader.apply(VrmMaterial.parse(json),1,true,0);
            raster();
            assertEquals(0, pixelAt(0,16)[3], .001, "Outline expansion displaces the left edge, mode=" + mode);
            texture(7,1,1,255,0,0,255);
            shader.apply(VrmMaterial.parse(json),1,true,128);
            raster();
            assertEquals(1, pixelAt(0,16)[3], .001, "VRM1 G=0 removes outline width");
            shader.apply(VrmMaterial.parse(json.replace("\"kind\"", "\"outlineWidthTextureChannel\":0,\"kind\"")),1,true,128);
            raster();
            assertEquals(0, pixelAt(0,16)[3], .001, "VRM0 R=1 retains outline width");
        }
    }

    @Test void shadingShiftTextureUsesRedLinearValueAndScale() {
        texture(4,1,1,255,0,0,255);
        String json = "{\"kind\":\"mtoon\",\"shadeColor\":[0,0,0],\"toony\":1,\"shadeShiftTextureScale\":2}";
        shader.use(IDENTITY,IDENTITY,1,0,0,-1,0);
        shader.apply(VrmMaterial.parse(json),1,false,0);
        float dark = raster()[0];
        shader.apply(VrmMaterial.parse(json),1,false,16);
        float bright = raster()[0];
        assertTrue(bright > dark + .4);
        shader.apply(VrmMaterial.parse(json.replace("Scale\":2", "Scale\":0")),1,false,16);
        assertEquals(dark,raster()[0],.001);
    }

    @Test void legacyShadingGradeMultipliesInsteadOfAdding() {
        texture(4,1,1,0,0,0,255);
        String json = "{\"kind\":\"mtoon\",\"shadeColor\":[0,0,0],\"toony\":1,\"shadingShiftMode\":1}";
        float dark = draw(json,1,1,16)[0];
        float lit = draw(json.replace("\"kind\"", "\"shadingGradeRate\":0,\"kind\""),1,1,16)[0];
        assertTrue(lit > dark + .4);
    }

    @Test void occlusionDoesNotRemoveDirectLightOrEmissionAndMetallicMapUsesBlue() {
        texture(10,1,1,0,255,255,255);
        String json = "{\"metallic\":0,\"roughness\":1,\"emissive\":[0,0,0.2]}";
        float[] clear = draw(json,1,1,0);
        float[] occluded = draw(json,1,1,1024);
        assertTrue(occluded[0] > .9, "Direct light survives full ambient occlusion");
        assertTrue(clear[0] > occluded[0]);
        assertEquals(.4845,draw(json,0,1,1024)[2],.003, "Emission survives full ambient occlusion");
        texture(9,1,1,0,255,0,255);
        float dielectric = draw("{\"metallic\":1,\"roughness\":1}",1,1,512)[0];
        texture(9,1,1,0,255,255,255);
        float metal = draw("{\"metallic\":1,\"roughness\":1}",1,1,512)[0];
        assertTrue(dielectric > metal + .4, "Metallic factor is multiplied by texture B");
    }

    @Test void textureRotationIsAroundOriginAndUvAnimationPrecedesTransform() {
        texture(1,2,2, 255,0,0,255, 0,255,0,255, 0,0,255,255, 255,255,0,255);
        glVertexAttrib2f(3,.25f,.75f); // glTF UV (.25,.25), image row 1 = blue.
        String json = "{\"kind\":\"mtoon\",\"baseColor\":[0,0,0,1],\"emissive\":[1,1,1],\"uvScroll\":[0.25,0],\"textures\":{\"emissive\":{\"texCoord\":1,\"scale\":[2,1]}}}";
        shader.use(IDENTITY,IDENTITY,0,0,0,1,1);
        shader.apply(VrmMaterial.parse(json),1,false,2);
        float[] pixel = raster();
        assertTrue(pixel[2] > .99 && pixel[0] < .01, "(.25+.25)*2 wraps to x=0; transform must follow animation");
        json = "{\"kind\":\"unlit\",\"textures\":{\"baseColor\":{\"texCoord\":1,\"rotation\":1.57079632679}}}";
        texture(0,2,2, 255,0,0,255, 0,255,0,255, 0,0,255,255, 255,255,0,255);
        pixel = draw(json,0,1,1);
        assertTrue(pixel[0] > .99 && pixel[1] > .99 && pixel[2] < .01, "KHR rotation uses the origin: (-.25,.25) wraps to (.75,.25)");
        json = "{\"kind\":\"mtoon\",\"baseColor\":[0,0,0,1],\"emissive\":[1,1,1],\"uvRotation\":1.57079632679,\"textures\":{\"emissive\":{\"texCoord\":1}}}";
        shader.use(IDENTITY,IDENTITY,0,0,0,1,1);
        shader.apply(VrmMaterial.parse(json),1,false,2);
        pixel = raster();
        assertTrue(pixel[0] > .99 && pixel[1] < .01 && pixel[2] < .01, "MToon clockwise rotation uses centre .5 and differs from KHR texture rotation");
    }

    private static float[] draw(String json, float light, float opacity, int textureMask) {
        shader.use(IDENTITY,IDENTITY,light,0,0,1,0);
        shader.apply(VrmMaterial.parse(json),opacity,false,textureMask);
        return raster();
    }

    private static float[] raster() {
        glClear(GL_COLOR_BUFFER_BIT);
        glDrawArrays(GL_TRIANGLES,0,3);
        return pixelAt(16,16);
    }

    private static float[] pixelAt(int x, int y) {
        FloatBuffer pixel = BufferUtils.createFloatBuffer(4);
        glReadPixels(x,y,1,1,GL_RGBA,GL_FLOAT,pixel);
        return new float[]{pixel.get(0),pixel.get(1),pixel.get(2),pixel.get(3)};
    }

    private static void texture(int slot, int width, int height, int... rgba) {
        glActiveTexture(GL_TEXTURE0 + slot);
        glBindTexture(GL_TEXTURE_2D,textures[slot]);
        ByteBuffer pixels = BufferUtils.createByteBuffer(rgba.length);
        for (int value : rgba) pixels.put((byte)value);
        pixels.flip();
        glTexImage2D(GL_TEXTURE_2D,0,GL_RGBA8,width,height,0,GL_RGBA,GL_UNSIGNED_BYTE,pixels);
        glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MIN_FILTER,GL_NEAREST);
        glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MAG_FILTER,GL_NEAREST);
        glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_WRAP_S,GL_REPEAT);
        glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_WRAP_T,GL_REPEAT);
    }

    private static void targetFormat(int format) {
        int binding = glGetInteger(GL_TEXTURE_BINDING_2D);
        glBindTexture(GL_TEXTURE_2D,colorTarget);
        glTexImage2D(GL_TEXTURE_2D,0,format,32,32,0,GL_RGBA,GL_FLOAT,(ByteBuffer)null);
        glBindTexture(GL_TEXTURE_2D,binding);
    }
}
