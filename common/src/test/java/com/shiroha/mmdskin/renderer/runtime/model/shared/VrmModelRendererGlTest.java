package com.shiroha.mmdskin.renderer.runtime.model.shared;

import com.shiroha.mmdskin.NativeFunc;
import com.shiroha.mmdskin.config.ConfigData;
import com.shiroha.mmdskin.config.ConfigManager;
import com.shiroha.mmdskin.config.AbstractMmdSkinConfig;
import com.shiroha.mmdskin.renderer.compat.IrisMaterialPassTestAccess;
import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.renderer.FogParameters;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.lwjgl.opengl.GL;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.glfw.GLFW.*;
import static org.lwjgl.opengl.GL33C.*;

@EnabledIfSystemProperty(named = "mmdskin.test.gl", matches = "true")
class VrmModelRendererGlTest {
    private long window;

    @BeforeEach
    void context() {
        assertTrue(glfwInit());
        glfwDefaultWindowHints();
        glfwWindowHint(GLFW_VISIBLE, GLFW_FALSE);
        glfwWindowHint(GLFW_CONTEXT_VERSION_MAJOR, 3);
        glfwWindowHint(GLFW_CONTEXT_VERSION_MINOR, 3);
        glfwWindowHint(GLFW_OPENGL_PROFILE, GLFW_OPENGL_CORE_PROFILE);
        window = glfwCreateWindow(32, 32, "VRM renderer integration", 0, 0);
        assertNotEquals(0, window, "A desktop GL driver is required for these checks");
        glfwMakeContextCurrent(window);
        GL.createCapabilities();
        if (!RenderSystem.isOnRenderThread()) RenderSystem.initRenderThread();
        RenderSystem.setShaderFog(FogParameters.NO_FOG);
    }

    @AfterEach
    void closeContext() {
        glfwMakeContextCurrent(0);
        GL.setCapabilities(null);
        if (window != 0) glfwDestroyWindow(window);
        glfwTerminate();
    }

    @Test
    void authoredColorUsesOnlyTheSelectedTargetAndRestoresNonstandardMrtRouting() {
        try (Scene scene = new Scene(new String[]{material("unlit", "OPAQUE", "1,0,0,1", "")}, -2)) {
            scene.clear(0, 0, 1);
            int extra = glGenTextures();
            try {
                glBindTexture(GL_TEXTURE_2D, extra);
                glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, 32, 32, 0, GL_RGBA, GL_UNSIGNED_BYTE, 0L);
                glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT2, GL_TEXTURE_2D, extra, 0);
                glDrawBuffers(new int[]{GL_COLOR_ATTACHMENT2, GL_COLOR_ATTACHMENT0});
                assertEquals(GL_FRAMEBUFFER_COMPLETE, glCheckFramebufferStatus(GL_FRAMEBUFFER));
                scene.draw(1, 1);
                assertEquals(GL_COLOR_ATTACHMENT2, glGetInteger(GL_DRAW_BUFFER0));
                assertEquals(GL_COLOR_ATTACHMENT0, glGetInteger(GL_DRAW_BUFFER1));
                glReadBuffer(GL_COLOR_ATTACHMENT2);
                assertPixel(scene.pixel(), 255, 0, 0, 1);
                glReadBuffer(GL_COLOR_ATTACHMENT0);
                assertPixel(scene.pixel(), 0, 0, 255, 1, "Never overwrite a pack's normal/history attachment");
                assertEquals(GL_NO_ERROR, glGetError());
            } finally { glDeleteTextures(extra); }
        }
    }

    @Test
    void deferredMaterialRetainsVisibilityExpressionsAndFeatureStateWithoutAdvancingPose() {
        ConfigData config = new ConfigData();
        config.vrmMaterialsEnabled = true;
        ConfigManager.init(new AbstractMmdSkinConfig(config) {});
        try (Scene scene = new Scene(new String[]{material("mtoon", "OPAQUE", "0,0,0,1",
                "\"emissive\":[1,0,0]")}, -2)) {
            scene.clear(0, 0, 1);
            IrisMaterialPassTestAccess.collect();
            scene.draw(1, 1);
            assertPixel(scene.pixel(), 0, 0, 255, 1, "World collection must not write private G-buffer colors");
            scene.submeshes.put(16, (byte) 0);
            config.vrmMaterialsEnabled = false;
            scene.nativeInput.materials[0] = material("unlit", "OPAQUE", "0,1,0,1", "");
            IrisMaterialPassTestAccess.flush();
            assertPixel(scene.pixel(), 255, 0, 0, 1, "Deferred draw owns its visibility/material/feature snapshot");
            assertEquals(1, scene.nativeInput.metadataReads);
            assertEquals(1, scene.nativeInput.centerReads);
            assertEquals(1, scene.nativeInput.timeReads);
            assertEquals(GL_NO_ERROR, glGetError());
        } finally {
            IrisMaterialPassTestAccess.discard();
            ConfigManager.init(null);
        }
    }

    @Test
    void featureToggleUsesBaseOnlyTexturesAndRestoresEffectsWithoutReloadingThePose() {
        ConfigData config=new ConfigData();config.vrmMaterialsEnabled=false;
        ConfigManager.init(new AbstractMmdSkinConfig(config) {});
        String json=material("mtoon","MASK","1,1,1,1",
                "\"shadingShiftMode\":1,\"emissive\":[0,1,0],\"textures\":{\"baseColor\":{\"path\":\"base\"},\"emissive\":{\"path\":\"glow\"}}");
        try (Scene scene=new Scene(new String[]{json},-2)) {
            scene.nativeInput.image("base",1,1,64,0,0,255);
            scene.nativeInput.image("glow",1,1,255,255,255,255);
            glBindBuffer(GL_ARRAY_BUFFER,scene.color);
            glBufferData(GL_ARRAY_BUFFER,new float[12],GL_STATIC_DRAW);
            scene.clear(0,0,0);scene.draw(1,1);
            assertPixel(scene.pixel(),64,0,0,2,"Basic mode still draws MToon with zero vertex alpha");
            assertEquals(1,scene.nativeInput.loads,"Disabled effects must not load the emission image");
            config.vrmMaterialsEnabled=true;
            scene.clear(0,0,0);scene.draw(1,1);
            assertEquals(255,scene.pixel()[1],2,"Reenabling restores the original emission");
            assertEquals(2,scene.nativeInput.loads);
            config.vrmMaterialsEnabled=false;
            scene.clear(0,0,0);scene.draw(1,1);
            assertPixel(scene.pixel(),64,0,0,2);
            assertEquals(GL_NO_ERROR,glGetError());
        } finally {ConfigManager.init(null);}
    }

    @Test
    void translucentMeshesSortBackToFrontAndRespectDepthWritesAndQueue() {
        String near = material("unlit", "BLEND", "0,0,1,0.5", "\"renderQueue\":3000");
        String far = material("unlit", "BLEND", "1,0,0,0.5", "\"renderQueue\":3000");
        try (Scene scene = new Scene(new String[]{near, far}, -2, -8)) {
            scene.clear(0, 0, 0);
            scene.draw(1, 1);
            assertPixel(scene.pixel(), 64, 0, 128, 3);
            assertEquals(1f, scene.depth(), .0001f, "Ordinary transparency must preserve the depth buffer");
        }
        near = material("unlit", "BLEND", "0,0,1,0.5", "\"renderQueue\":2501,\"transparentWithZWrite\":true");
        far = material("unlit", "BLEND", "1,0,0,0.5", "\"renderQueue\":2501,\"transparentWithZWrite\":true");
        try (Scene scene = new Scene(new String[]{near, far}, -2, -8)) {
            scene.clear(0, 0, 0);
            scene.draw(1, 1);
            assertPixel(scene.pixel(), 64, 0, 128, 3);
            assertEquals(.1f, scene.depth(), .0001f, "Transparent ZWrite must retain the nearest surface");
        }
        near = material("unlit", "BLEND", "0,0,1,0.5", "\"renderQueue\":3000");
        far = material("unlit", "BLEND", "1,0,0,0.5", "\"renderQueue\":3001");
        try (Scene scene = new Scene(new String[]{near, far}, -2, -8)) {
            scene.clear(0, 0, 0);
            scene.draw(1, 1);
            assertPixel(scene.pixel(), 128, 0, 64, 3);
        }
    }

    @Test
    void cpuModelWithoutGpuOriginalDataUsesUnifiedCentersOnFirstDraw() {
        String near = material("unlit", "BLEND", "0,0,1,0.5", "\"renderQueue\":3000");
        String far = material("unlit", "BLEND", "1,0,0,0.5", "\"renderQueue\":3000");
        // FakeNative has CPU vertices, and every GPU-original read throws.
        try (Scene scene = new Scene(new String[]{near, far}, -2, -8)) {
            assertEquals(0, scene.nativeInput.gpuOriginalReads,
                    "Renderer construction must not read uninitialized GPU skinning data");
            assertEquals(0, scene.nativeInput.centerReads,
                    "Posed centers are first requested by refresh, not the constructor");
            scene.clear(0, 0, 0);
            scene.draw(1, 1);
            assertPixel(scene.pixel(), 64, 0, 128, 3,
                    "The first CPU draw must sort using unified posed centers");
            assertEquals(1, scene.nativeInput.centerReads);
            assertEquals(0, scene.nativeInput.gpuOriginalReads);
        }
    }

    @Test
    void animatedCentersRefreshTransparentOrderOncePerPoseRevision() {
        String blue = material("unlit", "BLEND", "0,0,1,0.5", "\"renderQueue\":3000");
        String red = material("unlit", "BLEND", "1,0,0,0.5", "\"renderQueue\":3000");
        try (Scene scene = new Scene(new String[]{blue, red}, -2, -8)) {
            scene.nativeInput.centerDepths = new float[]{-2, -8};
            scene.clear(0, 0, 0);
            scene.draw(1, 1);
            assertPixel(scene.pixel(), 64, 0, 128, 3);

            scene.nativeInput.centerDepths = new float[]{-8, -2};
            scene.clear(0, 0, 0);
            scene.draw(1, 1);
            assertPixel(scene.pixel(), 64, 0, 128, 3, "Repeated eye draws reuse the same pose centers");
            assertEquals(1, scene.nativeInput.centerReads);

            scene.clear(0, 0, 0);
            scene.draw(2, 1);
            assertPixel(scene.pixel(), 128, 0, 64, 3, "New pose centers must reverse transparent order");
            assertEquals(2, scene.nativeInput.centerReads);
        }
    }

    @Test
    void opaqueTextureAlphaIsIgnoredButVisibilityAndFadeStillApply() {
        String opaque = material("unlit", "OPAQUE", "1,0,0,0", "");
        try (Scene scene = new Scene(new String[]{opaque}, -2)) {
            // Native base alpha is intentionally zero: opaque coverage and user visibility are separate.
            scene.submeshes.putFloat(12, 0f);
            scene.clear(0, 1, 0);
            scene.draw(1, 1);
            assertPixel(scene.pixel(), 255, 0, 0, 1);
            assertEquals(.1f, scene.depth(), .0001f);

            scene.clear(0, 1, 0);
            scene.draw(1, 0);
            assertPixel(scene.pixel(), 0, 255, 0, 1);
            assertEquals(1f, scene.depth(), .0001f);

            scene.clear(0, 1, 0);
            scene.draw(1, .5f);
            assertPixel(scene.pixel(), 128, 128, 0, 2);

            scene.submeshes.put(16, (byte) 0);
            scene.clear(0, 1, 0);
            scene.draw(1, 1);
            assertPixel(scene.pixel(), 0, 255, 0, 1);
        }
    }

    @Test
    void fadingOpaqueSurfaceDrawsAfterOpaqueSurfacesBehindIt() {
        String blue = material("unlit", "OPAQUE", "0,0,1,1", "");
        String red = material("unlit", "OPAQUE", "1,0,0,1", "");
        try (Scene scene = new Scene(new String[]{blue, red}, -2, -8)) {
            scene.materialOpacity = new float[]{.5f, 1f};
            scene.clear(0, 0, 0);
            scene.draw(1, 1);
            assertPixel(scene.pixel(), 128, 0, 128, 3,
                    "A faded opaque surface must composite over the solid surface behind it");
            assertEquals(.7f, scene.depth(), .0001f, "Only the opaque red surface writes depth");
        }
    }

    @Test
    void sameImageKeepsIndependentSamplersAndLoadsOnlyOnce() {
        String repeat = material("unlit", "OPAQUE", "1,1,1,1", texture("stripe", GL_REPEAT));
        String clamp = material("unlit", "OPAQUE", "1,1,1,1", texture("stripe", GL_CLAMP_TO_EDGE));
        try (Scene scene = new Scene(new String[]{repeat, clamp}, -2, -2)) {
            scene.nativeInput.image("stripe", 2, 1, 255, 0, 0, 255, 0, 255, 0, 255);
            scene.setUv(1.25f, .5f);
            scene.submeshes.put(36, (byte) 0);
            scene.clear(0, 0, 0);
            scene.draw(1, 1);
            assertPixel(scene.pixel(), 255, 0, 0, 1);

            scene.submeshes.put(16, (byte) 0).put(36, (byte) 1);
            scene.clear(0, 0, 0);
            scene.draw(1, 1);
            assertPixel(scene.pixel(), 0, 255, 0, 1);
            assertEquals(1, scene.nativeInput.loads);
            assertEquals(1, scene.nativeInput.deletes, "Decoded native pixels are released after upload");
            assertEquals(GL_NO_ERROR, glGetError());
        }
    }

    @Test
    void colorTextureFilteringOccursInLinearLight() {
        String json = material("unlit", "OPAQUE", "1,1,1,1",
                "\"textures\":{\"baseColor\":{\"path\":\"black-white\",\"minFilter\":9729,\"magFilter\":9729}}");
        try (Scene scene = new Scene(new String[]{json}, -2)) {
            scene.nativeInput.image("black-white", 2, 1, 0, 0, 0, 255, 255, 255, 255, 255);
            scene.setUv(.5f, .5f);
            scene.clear(0, 0, 0);
            scene.draw(1, 1);
            assertPixel(scene.pixel(), 188, 188, 188, 3,
                    "Half black and half white must interpolate to 0.5 linear light before sRGB output");
        }
    }

    @Test
    void sameImageKeepsColorAndDataStorageIndependent() {
        try (FakeNative nativeInput = new FakeNative(new String[]{"{}"}, -2)) {
            nativeInput.image("shared", 1, 1, 128, 128, 255, 255);
            String json = material("mtoon", "OPAQUE", "1,1,1,1",
                    "\"textures\":{\"baseColor\":{\"path\":\"shared\"},\"normal\":{\"path\":\"shared\"}}");
            int colorTexture, dataTexture;
            try (VrmMaterialTextures owner = new VrmMaterialTextures()) {
                assertEquals(5, owner.bind(nativeInput, VrmMaterial.fromJson(json), true));
                glActiveTexture(GL_TEXTURE0);
                colorTexture = glGetInteger(GL_TEXTURE_BINDING_2D);
                assertEquals(GL_SRGB8_ALPHA8, glGetTexLevelParameteri(GL_TEXTURE_2D, 0, GL_TEXTURE_INTERNAL_FORMAT));
                glActiveTexture(GL_TEXTURE2);
                dataTexture = glGetInteger(GL_TEXTURE_BINDING_2D);
                assertEquals(GL_RGBA8, glGetTexLevelParameteri(GL_TEXTURE_2D, 0, GL_TEXTURE_INTERNAL_FORMAT));
                assertNotEquals(colorTexture, dataTexture, "Normal data must not inherit base-color sRGB decoding");
                assertEquals(2, nativeInput.deletes, "Both decoded images must release their native handles");
            }
            assertFalse(glIsTexture(colorTexture));
            assertFalse(glIsTexture(dataTexture));
        }
    }

    @Test
    void failedTextureFallsBackAndEmissionStillWorksInDarkness() {
        String json = material("mtoon", "OPAQUE", "0,0,0,1",
                "\"emissive\":[0.25,0,0],\"textures\":{\"emissive\":{\"path\":\"missing\"}}");
        try (Scene scene = new Scene(new String[]{json}, -2)) {
            scene.intensity = 0;
            scene.clear(0, 0, 0);
            scene.draw(1, 1);
            assertPixel(scene.pixel(), 137, 0, 0, 2);
            scene.clear(0, 0, 0);
            scene.draw(2, 1);
            assertPixel(scene.pixel(), 137, 0, 0, 2);
            assertEquals(1, scene.nativeInput.loads, "A failed decode is not retried every frame");
            assertEquals(0, scene.nativeInput.deletes, "A null native handle must not be deleted");
        }
    }

    @Test
    void cpuAndComputeInputBuffersRenderIdenticallyAndFrontCullingIsPreserved() {
        String json = material("unlit", "OPAQUE", "0.1,0.3,0.8,1", "");
        try (Scene scene = new Scene(new String[]{json}, -2)) {
            scene.clear(0, 0, 0);
            scene.draw(1, 1);
            int[] cpu = scene.pixel();
            int computePositions = glGenBuffers();
            try {
                glBindBuffer(GL_ARRAY_BUFFER, computePositions);
                glBufferData(GL_ARRAY_BUFFER, scene.nativeInput.positions.duplicate(), GL_STATIC_DRAW);
                scene.clear(0, 0, 0);
                scene.drawWithPositions(1, 1, computePositions);
                assertArrayEquals(cpu, scene.pixel(), "Material output must not depend on the skinning source");
            } finally {
                glDeleteBuffers(computePositions);
            }
        }
        json = material("unlit", "OPAQUE", "1,0,0,1", "\"doubleSided\":false,\"cullMode\":1");
        try (Scene scene = new Scene(new String[]{json}, -2)) {
            scene.clear(0, 1, 0);
            scene.draw(1, 1);
            assertPixel(scene.pixel(), 0, 255, 0, 1, "VRM0 front-face culling must not become back-face culling");
        }
    }

    @Test
    void drawRestoresAllTextureUnitsSamplersAndHostileUnpackState() {
        String json = material("unlit", "OPAQUE", "1,1,1,1", texture("red", GL_REPEAT));
        try (Scene scene = new Scene(new String[]{json}, -2)) {
            scene.nativeInput.image("red", 1, 1, 255, 0, 0, 255);
            scene.clear(0, 1, 0);
            int program = createProgram();
            int vao = glGenVertexArrays(), buffer = glGenBuffers(), pbo = glGenBuffers();
            int[] textureIds = new int[11], samplerIds = new int[11];
            int[] unpack = {GL_UNPACK_ALIGNMENT, GL_UNPACK_ROW_LENGTH, GL_UNPACK_SKIP_ROWS,
                    GL_UNPACK_SKIP_PIXELS, GL_UNPACK_IMAGE_HEIGHT, GL_UNPACK_SKIP_IMAGES};
            int[] values = {8, 7, 2, 3, 5, 1};
            try {
                for (int i = 0; i < 11; i++) {
                    glActiveTexture(GL_TEXTURE0 + i);
                    textureIds[i] = glGenTextures();
                    samplerIds[i] = glGenSamplers();
                    glBindTexture(GL_TEXTURE_2D, textureIds[i]);
                    glBindSampler(i, samplerIds[i]);
                }
                glActiveTexture(GL_TEXTURE0 + 10);
                glUseProgram(program);
                glBindVertexArray(vao);
                glBindBuffer(GL_ARRAY_BUFFER, buffer);
                glBindBuffer(GL_PIXEL_UNPACK_BUFFER, pbo);
                glBufferData(GL_PIXEL_UNPACK_BUFFER, 16, GL_STATIC_DRAW);
                for (int i = 0; i < unpack.length; i++) glPixelStorei(unpack[i], values[i]);
                glEnable(GL_BLEND);
                glEnable(GL_CULL_FACE);
                glCullFace(GL_FRONT);
                glDisable(GL_DEPTH_TEST);
                glDepthMask(false);
                glBlendFuncSeparate(GL_ONE, GL_ZERO, GL_DST_ALPHA, GL_ONE_MINUS_DST_ALPHA);
                glBlendEquationSeparate(GL_FUNC_REVERSE_SUBTRACT, GL_MAX);

                scene.draw(1, 1);
                assertEquals(program, glGetInteger(GL_CURRENT_PROGRAM));
                assertEquals(vao, glGetInteger(GL_VERTEX_ARRAY_BINDING));
                assertEquals(buffer, glGetInteger(GL_ARRAY_BUFFER_BINDING));
                assertEquals(pbo, glGetInteger(GL_PIXEL_UNPACK_BUFFER_BINDING));
                assertEquals(GL_TEXTURE0 + 10, glGetInteger(GL_ACTIVE_TEXTURE));
                for (int i = 0; i < 11; i++) {
                    glActiveTexture(GL_TEXTURE0 + i);
                    assertEquals(textureIds[i], glGetInteger(GL_TEXTURE_BINDING_2D), "texture unit " + i);
                    assertEquals(samplerIds[i], glGetInteger(GL_SAMPLER_BINDING), "sampler unit " + i);
                }
                for (int i = 0; i < unpack.length; i++) assertEquals(values[i], glGetInteger(unpack[i]));
                assertTrue(glIsEnabled(GL_BLEND));
                assertTrue(glIsEnabled(GL_CULL_FACE));
                assertFalse(glIsEnabled(GL_DEPTH_TEST));
                assertFalse(glGetBoolean(GL_DEPTH_WRITEMASK));
                assertEquals(GL_FRONT, glGetInteger(GL_CULL_FACE_MODE));
                assertEquals(GL_ONE, glGetInteger(GL_BLEND_SRC_RGB));
                assertEquals(GL_ZERO, glGetInteger(GL_BLEND_DST_RGB));
                assertEquals(GL_DST_ALPHA, glGetInteger(GL_BLEND_SRC_ALPHA));
                assertEquals(GL_ONE_MINUS_DST_ALPHA, glGetInteger(GL_BLEND_DST_ALPHA));
                assertEquals(GL_FUNC_REVERSE_SUBTRACT, glGetInteger(GL_BLEND_EQUATION_RGB));
                assertEquals(GL_MAX, glGetInteger(GL_BLEND_EQUATION_ALPHA));
                assertPixel(scene.pixel(), 255, 0, 0, 1, "Texture upload must temporarily neutralize the caller's PBO/unpack state");
                assertEquals(GL_NO_ERROR, glGetError());
            } finally {
                glBindBuffer(GL_PIXEL_UNPACK_BUFFER, 0);
                for (int i = 0; i < unpack.length; i++) glPixelStorei(unpack[i], i == 0 ? 4 : 0);
                glUseProgram(0);
                glDeleteProgram(program);
                glBindVertexArray(0);
                glDeleteVertexArrays(vao);
                glDeleteBuffers(buffer);
                glDeleteBuffers(pbo);
                for (int id : textureIds) glDeleteTextures(id);
                for (int id : samplerIds) glDeleteSamplers(id);
            }
        }
    }

    @Test
    void textureOwnerReleasesUploadedImagesAndSamplers() {
        try (FakeNative nativeInput = new FakeNative(new String[]{"{}"}, -2)) {
            nativeInput.image("owned", 1, 1, 255, 255, 255, 255);
            VrmMaterial material = VrmMaterial.fromJson(material("unlit", "OPAQUE", "1,1,1,1", texture("owned", GL_REPEAT)));
            VrmMaterialTextures owner = new VrmMaterialTextures();
            int id, sampler;
            try {
                assertEquals(1, owner.bind(nativeInput, material));
                glActiveTexture(GL_TEXTURE0);
                id = glGetInteger(GL_TEXTURE_BINDING_2D);
                sampler = glGetInteger(GL_SAMPLER_BINDING);
                assertTrue(glIsTexture(id));
                assertTrue(glIsSampler(sampler));
            } finally {
                owner.close();
            }
            assertFalse(glIsTexture(id));
            assertFalse(glIsSampler(sampler));
            owner.close();
            assertEquals(1, nativeInput.deletes);
            assertEquals(GL_NO_ERROR, glGetError());
        }
    }

    @Test
    void expressionMaterialsRefreshOncePerRevisionWhileStaticMaterialsStayCached() {
        String dynamic = material("unlit", "OPAQUE", "1,0,0,1", "\"hasExpressions\":true");
        try (Scene scene = new Scene(new String[]{dynamic}, -2)) {
            scene.clear(0, 0, 0);
            scene.draw(10, 1);
            assertPixel(scene.pixel(), 255, 0, 0, 1);
            scene.nativeInput.materials[0] = material("unlit", "OPAQUE", "0,0,1,1", "\"hasExpressions\":true");
            scene.clear(0, 0, 0);
            scene.draw(10, 1);
            assertPixel(scene.pixel(), 255, 0, 0, 1, "Second eye/mirror reuses the same revision");
            assertEquals(1, scene.nativeInput.metadataReads);
            scene.clear(0, 0, 0);
            scene.draw(11, 1);
            assertPixel(scene.pixel(), 0, 0, 255, 1);
            assertEquals(2, scene.nativeInput.metadataReads);
            assertEquals(2, scene.nativeInput.timeReads);
        }
        try (Scene scene = new Scene(new String[]{material("unlit", "OPAQUE", "1,0,0,1", "")}, -2)) {
            scene.clear(0, 0, 0);
            scene.draw(10, 1);
            scene.clear(0, 0, 0);
            scene.draw(11, 1);
            assertEquals(1, scene.nativeInput.metadataReads, "Static JSON must not be reallocated each frame");
            assertEquals(2, scene.nativeInput.timeReads, "Static materials can still animate UVs");
        }
    }

    @Test
    void uvAnimationUsesNativePoseTimeAndDoesNotAdvanceForRepeatedDraws() {
        String json = material("mtoon", "OPAQUE", "0,0,0,1",
                "\"emissive\":[1,1,1],\"uvScroll\":[1,0],\"textures\":{\"emissive\":{"
                        + "\"path\":\"stripe\",\"minFilter\":9728,\"magFilter\":9728}}");
        try (Scene scene = new Scene(new String[]{json}, -2)) {
            scene.nativeInput.image("stripe", 2, 1, 255, 0, 0, 255, 0, 255, 0, 255);
            scene.intensity = 0;
            scene.setUv(.25f, .5f);
            scene.clear(0, 0, 0);
            scene.draw(1, 1);
            assertPixel(scene.pixel(), 255, 0, 0, 1);
            scene.nativeInput.time = .5f;
            scene.clear(0, 0, 0);
            scene.draw(1, 1);
            assertPixel(scene.pixel(), 255, 0, 0, 1);
            scene.clear(0, 0, 0);
            scene.draw(2, 1);
            assertPixel(scene.pixel(), 0, 255, 0, 1);
            assertEquals(1, scene.nativeInput.metadataReads);
        }
    }

    private static String material(String kind, String alphaMode, String color, String extra) {
        return "{\"version\":1,\"kind\":\"" + kind + "\",\"alphaMode\":\"" + alphaMode
                + "\",\"baseColor\":[" + color + "],\"doubleSided\":true"
                + (extra.isEmpty() ? "" : "," + extra) + "}";
    }

    private static String texture(String path, int wrapS) {
        return "\"textures\":{\"baseColor\":{\"path\":\"" + path + "\",\"wrapS\":" + wrapS
                + ",\"wrapT\":33071,\"minFilter\":9728,\"magFilter\":9728}}";
    }

    private static void assertPixel(int[] actual, int red, int green, int blue, int tolerance) {
        assertPixel(actual, red, green, blue, tolerance, "Rendered pixel");
    }

    private static void assertPixel(int[] actual, int red, int green, int blue, int tolerance, String message) {
        assertAll(message,
                () -> assertEquals(red, actual[0], tolerance, "red"),
                () -> assertEquals(green, actual[1], tolerance, "green"),
                () -> assertEquals(blue, actual[2], tolerance, "blue"));
    }

    private static int createProgram() {
        int vertex = glCreateShader(GL_VERTEX_SHADER), fragment = glCreateShader(GL_FRAGMENT_SHADER);
        glShaderSource(vertex, "#version 330 core\nvoid main(){gl_Position=vec4(0,0,0,1);}");
        glShaderSource(fragment, "#version 330 core\nout vec4 color;void main(){color=vec4(1);}");
        glCompileShader(vertex);
        glCompileShader(fragment);
        assertEquals(GL_TRUE, glGetShaderi(vertex, GL_COMPILE_STATUS));
        assertEquals(GL_TRUE, glGetShaderi(fragment, GL_COMPILE_STATUS));
        int program = glCreateProgram();
        glAttachShader(program, vertex);
        glAttachShader(program, fragment);
        glLinkProgram(program);
        glDeleteShader(vertex);
        glDeleteShader(fragment);
        assertEquals(GL_TRUE, glGetProgrami(program, GL_LINK_STATUS));
        return program;
    }

    private static final class Scene implements AutoCloseable {
        final FakeNative nativeInput;
        final VrmModelRenderer renderer;
        final ByteBuffer submeshes;
        final int position, normal, uv0, uv1, color, indices, framebuffer, target, depth;
        float intensity = 1f;
        float[] materialOpacity;

        Scene(String[] materials, float... z) {
            nativeInput = new FakeNative(materials, z);
            renderer = new VrmModelRenderer(nativeInput, 1);
            position = upload(nativeInput.positions);
            normal = floats(z.length * 3, 0, 0, 1);
            uv0 = floats(z.length * 3, .5f, .5f);
            uv1 = floats(z.length * 3, .5f, .5f);
            color = floats(z.length * 3, 1, 1, 1, 1);
            indices = upload(nativeInput.indices);
            submeshes = MemoryUtil.memAlloc(z.length * 20).order(ByteOrder.nativeOrder());
            for (int i = 0; i < z.length; i++) {
                submeshes.putInt(i * 20, i).putInt(i * 20 + 4, i * 3).putInt(i * 20 + 8, 3)
                        .putFloat(i * 20 + 12, 1).put(i * 20 + 16, (byte) 1).put(i * 20 + 17, (byte) 1);
            }
            framebuffer = glGenFramebuffers();
            target = glGenTextures();
            depth = glGenRenderbuffers();
            glBindTexture(GL_TEXTURE_2D, target);
            glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, 32, 32, 0, GL_RGBA, GL_UNSIGNED_BYTE, (ByteBuffer) null);
            glBindRenderbuffer(GL_RENDERBUFFER, depth);
            glRenderbufferStorage(GL_RENDERBUFFER, GL_DEPTH_COMPONENT24, 32, 32);
            glBindFramebuffer(GL_FRAMEBUFFER, framebuffer);
            glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, target, 0);
            glFramebufferRenderbuffer(GL_FRAMEBUFFER, GL_DEPTH_ATTACHMENT, GL_RENDERBUFFER, depth);
            glDrawBuffer(GL_COLOR_ATTACHMENT0);
            glReadBuffer(GL_COLOR_ATTACHMENT0);
            assertEquals(GL_FRAMEBUFFER_COMPLETE, glCheckFramebufferStatus(GL_FRAMEBUFFER));
        }

        void clear(float r, float g, float b) {
            glBindFramebuffer(GL_FRAMEBUFFER, framebuffer);
            glViewport(0, 0, 32, 32);
            glDisable(GL_SCISSOR_TEST);
            glDisable(GL_FRAMEBUFFER_SRGB);
            glDepthMask(true);
            glDepthFunc(GL_LESS);
            glClearDepth(1);
            glClearColor(r, g, b, 1);
            glClear(GL_COLOR_BUFFER_BIT | GL_DEPTH_BUFFER_BIT);
        }

        void setUv(float u, float v) {
            float[] values = new float[(int) nativeInput.GetVertexCount(1) * 2];
            for (int i = 0; i < values.length; i += 2) { values[i] = u; values[i + 1] = v; }
            glBindBuffer(GL_ARRAY_BUFFER, uv0);
            glBufferData(GL_ARRAY_BUFFER, values, GL_STATIC_DRAW);
        }

        void draw(long revision, float opacity) { drawWithPositions(revision, opacity, position); }

        void drawWithPositions(long revision, float opacity, int positions) {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                assertTrue(renderer.draw(nativeInput, 1, revision, submeshes, nativeInput.materials.length,
                        4, GL_UNSIGNED_INT, indices, positions, normal, uv0, uv1, color,
                        new Matrix4f().ortho(-1, 1, -1, 1, 1, 11).get(stack.mallocFloat(16)),
                        new Matrix4f().get(stack.mallocFloat(16)), intensity, new Vector3f(0, 0, 1),
                        (id, alpha) -> opacity * (materialOpacity == null ? 1 : materialOpacity[id])));
            }
        }

        int[] pixel() {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                ByteBuffer rgba = stack.malloc(4);
                glReadPixels(16, 16, 1, 1, GL_RGBA, GL_UNSIGNED_BYTE, rgba);
                return new int[]{rgba.get(0) & 255, rgba.get(1) & 255, rgba.get(2) & 255, rgba.get(3) & 255};
            }
        }

        float depth() {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                var value = stack.mallocFloat(1);
                glReadPixels(16, 16, 1, 1, GL_DEPTH_COMPONENT, GL_FLOAT, value);
                return value.get(0);
            }
        }

        @Override public void close() {
            renderer.close();
            for (int id : new int[]{position, normal, uv0, uv1, color, indices}) glDeleteBuffers(id);
            glBindFramebuffer(GL_FRAMEBUFFER, 0);
            glDeleteFramebuffers(framebuffer);
            glDeleteTextures(target);
            glDeleteRenderbuffers(depth);
            MemoryUtil.memFree(submeshes);
            nativeInput.close();
        }

        private static int upload(ByteBuffer bytes) {
            int id = glGenBuffers();
            glBindBuffer(GL_ARRAY_BUFFER, id);
            glBufferData(GL_ARRAY_BUFFER, bytes.duplicate(), GL_STATIC_DRAW);
            return id;
        }

        private static int floats(int count, float... pattern) {
            float[] values = new float[count * pattern.length];
            for (int i = 0; i < count; i++) System.arraycopy(pattern, 0, values, i * pattern.length, pattern.length);
            int id = glGenBuffers();
            glBindBuffer(GL_ARRAY_BUFFER, id);
            glBufferData(GL_ARRAY_BUFFER, values, GL_STATIC_DRAW);
            return id;
        }
    }

    private static final class FakeNative extends NativeFunc implements AutoCloseable {
        final String[] materials;
        final ByteBuffer positions, indices;
        final Map<String, Image> images = new HashMap<>();
        int loads, deletes, metadataReads, timeReads, centerReads, gpuOriginalReads;
        float time;
        float[] centerDepths;
        private record Image(long handle, int width, int height, ByteBuffer pixels) {}

        FakeNative(String[] materials, float... z) {
            this.materials = materials;
            centerDepths = z.clone();
            positions = MemoryUtil.memAlloc(z.length * 36).order(ByteOrder.nativeOrder());
            indices = MemoryUtil.memAlloc(z.length * 12).order(ByteOrder.nativeOrder());
            for (int i = 0; i < z.length; i++) {
                positions.putFloat(-1).putFloat(-1).putFloat(z[i]);
                positions.putFloat(3).putFloat(-1).putFloat(z[i]);
                positions.putFloat(-1).putFloat(3).putFloat(z[i]);
                indices.putInt(i * 3).putInt(i * 3 + 1).putInt(i * 3 + 2);
            }
            positions.flip();
            indices.flip();
        }

        void image(String path, int width, int height, int... rgba) {
            ByteBuffer pixels = MemoryUtil.memAlloc(rgba.length);
            for (int value : rgba) pixels.put((byte) value);
            pixels.flip();
            images.put(path, new Image(images.size() + 1, width, height, pixels));
        }

        @Override public long GetMaterialCount(long model) { return materials.length; }
        @Override public String GetVrmMaterialJson(long model, long material) { metadataReads++; return materials[(int) material]; }
        @Override public float GetVrmMaterialTime(long model) { timeReads++; return time; }
        @Override public boolean CopyVrmSubmeshCenters(long model, ByteBuffer buffer) {
            centerReads++;
            if (centerDepths == null) return false;
            for (int i = 0; i < centerDepths.length; i++) {
                buffer.putFloat(i * 12, 0).putFloat(i * 12 + 4, 0).putFloat(i * 12 + 8, centerDepths[i]);
            }
            return true;
        }
        @Override public long GetVertexCount(long model) { return positions.capacity() / 12; }
        @Override public long GetIndexElementSize(long model) { return 4; }
        @Override public long GetIndexCount(long model) { return indices.capacity() / 4; }
        @Override public long GetIndices(long model) { return MemoryUtil.memAddress(indices); }
        @Override public long GetSubMeshCount(long model) { return materials.length; }
        @Override public int GetSubMeshBeginIndex(long model, long pos) { return (int) pos * 3; }
        @Override public int GetSubMeshVertexCount(long model, long pos) { return 3; }
        @Override public int CopyOriginalPositionsToBuffer(long model, ByteBuffer buffer, int count) {
            gpuOriginalReads++;
            throw new AssertionError("CPU models have no GPU original-position buffer");
        }
        @Override public long GetOriginalPositions(long model) {
            gpuOriginalReads++;
            throw new AssertionError("CPU models have no GPU original-position pointer");
        }
        @Override public void InitGpuSkinningData(long model) {
            throw new AssertionError("The shared material renderer must not initialize GPU skinning for CPU models");
        }
        @Override public void CopyDataToByteBuffer(ByteBuffer buffer, long data, long bytes) {
            MemoryUtil.memCopy(data, MemoryUtil.memAddress(buffer), bytes);
        }
        @Override public long LoadTexture(String path) { loads++; return images.containsKey(path) ? images.get(path).handle : 0; }
        @Override public void DeleteTexture(long handle) { deletes++; }
        @Override public int GetTextureX(long handle) { return image(handle).width; }
        @Override public int GetTextureY(long handle) { return image(handle).height; }
        @Override public boolean TextureHasAlpha(long handle) { return true; }
        @Override public long GetTextureData(long handle) { return MemoryUtil.memAddress(image(handle).pixels); }

        private Image image(long handle) { return images.values().stream().filter(i -> i.handle == handle).findFirst().orElseThrow(); }

        @Override public void close() {
            MemoryUtil.memFree(positions);
            MemoryUtil.memFree(indices);
            images.values().forEach(image -> MemoryUtil.memFree(image.pixels));
        }
    }
}
