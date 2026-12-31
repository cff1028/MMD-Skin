package com.shiroha.mmdskin.renderer.compat;

import com.mojang.blaze3d.systems.RenderSystem;
import com.shiroha.mmdskin.config.AbstractMmdSkinConfig;
import com.shiroha.mmdskin.config.ConfigData;
import com.shiroha.mmdskin.config.ConfigManager;
import com.shiroha.mmdskin.renderer.pipeline.shader.ToonShaderCpu;
import com.shiroha.mmdskin.renderer.runtime.model.shared.IrisToonRenderer;
import com.shiroha.mmdskin.renderer.runtime.model.shared.MMDMaterial;
import com.shiroha.mmdskin.renderer.runtime.model.shared.VrmGlState;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.ARBDrawBuffersBlend;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL40C;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.glfw.GLFW.*;
import static org.lwjgl.opengl.GL33C.*;

@EnabledIfSystemProperty(named = "mmdskin.test.gl", matches = "true")
class IrisMaterialPassGlTest {
    private long window;
    private final List<Integer> textures = new ArrayList<>(), buffers = new ArrayList<>();
    private final List<Integer> samplers = new ArrayList<>(), vaos = new ArrayList<>();
    private int fbo, otherFbo, depth, positions, normals, uvs, indices;
    private ByteBuffer submeshes;
    private final Matrix4f projection = new Matrix4f().setOrtho(-1, 1, -1, 1, 0, 10);
    private ToonShaderCpu shader;
    private IrisToonRenderer renderer;
    private ConfigData config;

    @BeforeEach void context() {
        assertTrue(glfwInit());
        glfwDefaultWindowHints();
        glfwWindowHint(GLFW_VISIBLE, GLFW_FALSE);
        glfwWindowHint(GLFW_CONTEXT_VERSION_MAJOR, 3);
        glfwWindowHint(GLFW_CONTEXT_VERSION_MINOR, 3);
        glfwWindowHint(GLFW_OPENGL_PROFILE, GLFW_OPENGL_CORE_PROFILE);
        window = glfwCreateWindow(32, 32, "Iris deferred material regression", 0, 0);
        assertNotEquals(0, window);
        glfwMakeContextCurrent(window);
        GL.createCapabilities();
        if (!RenderSystem.isOnRenderThread()) RenderSystem.initRenderThread();
        config = new ConfigData();
        config.toonOutlineEnabled = false;
        config.toonSpecularIntensity = 0;
        config.toonRimIntensity = 0;
        ConfigManager.init(new AbstractMmdSkinConfig(config) {});
        shader = new ToonShaderCpu();
        assertTrue(shader.init(), "The production Toon programs must compile on the test driver");
        renderer = new IrisToonRenderer();
        fbo = glGenFramebuffers();
        glBindFramebuffer(GL_FRAMEBUFFER, fbo);
        for (int i = 0; i < 3; i++) {
            int texture = texture(32, 32, null);
            glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0 + i, GL_TEXTURE_2D, texture, 0);
        }
        depth = glGenRenderbuffers();
        glBindRenderbuffer(GL_RENDERBUFFER, depth);
        glRenderbufferStorage(GL_RENDERBUFFER, GL_DEPTH_COMPONENT24, 32, 32);
        glFramebufferRenderbuffer(GL_FRAMEBUFFER, GL_DEPTH_ATTACHMENT, GL_RENDERBUFFER, depth);
        glDrawBuffers(new int[]{GL_COLOR_ATTACHMENT0, GL_COLOR_ATTACHMENT1, GL_COLOR_ATTACHMENT2});
        assertEquals(GL_FRAMEBUFFER_COMPLETE, glCheckFramebufferStatus(GL_FRAMEBUFFER));
        otherFbo = glGenFramebuffers();
        glBindFramebuffer(GL_FRAMEBUFFER, otherFbo);
        int otherColor = texture(32, 32, null);
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA16F, 32, 32, 0, GL_RGBA, GL_FLOAT, 0L);
        glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, otherColor, 0);
        assertEquals(GL_FRAMEBUFFER_COMPLETE, glCheckFramebufferStatus(GL_FRAMEBUFFER));
        positions = buffer(-1, -1, 0, 3, -1, 0, -1, 3, 0);
        normals = buffer(0, 0, 1, 0, 0, 1, 0, 0, 1);
        uvs = buffer(.5f, .5f, .5f, .5f, .5f, .5f);
        indices = glGenBuffers();
        buffers.add(indices);
        glBindBuffer(GL_ARRAY_BUFFER, indices);
        glBufferData(GL_ARRAY_BUFFER, new int[]{0, 1, 2}, GL_STATIC_DRAW);
        submeshes = BufferUtils.createByteBuffer(20).order(ByteOrder.nativeOrder());
        submeshes.putInt(0, 0).putInt(4, 0).putInt(8, 3).putFloat(12, 1);
        submeshes.put(16, (byte) 1).put(17, (byte) 1);
        clear();
        IrisMaterialPassTestAccess.discard();
    }

    @AfterEach void closeContext() {
        try {
            IrisMaterialPassTestAccess.discard();
            assertEquals(GL_NO_ERROR, glGetError(), "A deferred draw must not leave GL errors");
        } finally {
            if (renderer != null) renderer.close();
            if (shader != null) shader.cleanup();
            for (int value : textures) glDeleteTextures(value);
            for (int value : buffers) glDeleteBuffers(value);
            for (int value : samplers) glDeleteSamplers(value);
            for (int value : vaos) glDeleteVertexArrays(value);
            glDeleteFramebuffers(fbo);
            glDeleteFramebuffers(otherFbo);
            glDeleteRenderbuffers(depth);
            ConfigManager.init(null);
            glfwMakeContextCurrent(0);
            GL.setCapabilities(null);
            if (window != 0) glfwDestroyWindow(window);
            glfwTerminate();
        }
    }

    @Test void drawsOnlyToTheFirstMappedAttachmentAndRestoresTheOtherMrtOutputs() {
        int[] route = {GL_COLOR_ATTACHMENT2, GL_COLOR_ATTACHMENT0, GL_COLOR_ATTACHMENT1};
        glDrawBuffers(route);
        int[] first = pixel(0, 16), second = pixel(1, 16), untouched = pixel(2, 16);
        MMDMaterial material = material(128, 64, 32, 255);
        Matrix4f view = new Matrix4f().translation(0, 0, -2);
        Vector3f light = new Vector3f(0, 0, 1);
        IrisMaterialPassTestAccess.collect();
        submit(material, view, light);
        assertArrayEquals(untouched, pixel(2, 16), "Collection must not write the current G-buffer");
        // Later entity setup must not replace this command's matrix, material or submesh metadata.
        view.translate(100, 0, 0);
        light.set(0, 0, -1);
        material.tex = material(0, 255, 0, 255).tex;
        submeshes.put(16, (byte) 0);
        IrisMaterialPassTestAccess.flush();
        assertPixel(pixel(2, 16), 128, 64, 32);
        assertArrayEquals(first, pixel(0, 16), "Depth/material attachment 0 must survive a color-only draw");
        assertArrayEquals(second, pixel(1, 16), "Normal/history attachment 1 must survive a color-only draw");
        for (int i = 0; i < route.length; i++) assertEquals(route[i], glGetInteger(GL_DRAW_BUFFER0 + i));
        assertFalse(IrisMaterialPass.isCollecting());
        IrisMaterialPassTestAccess.flush();
        assertPixel(pixel(2, 16), 128, 64, 32);
    }

    @Test void productionToonDrawRestoresIndexedBlendMasksAndAllTouchedBindings() {
        config.toonOutlineEnabled = true;
        MMDMaterial material = material(128, 64, 32, 255);
        configureForeignState();
        Map<String, Object> before = state();
        IrisMaterialPassTestAccess.collect();
        submit(material, new Matrix4f().translation(0, 0, -2), new Vector3f(0, 0, 1));
        IrisMaterialPassTestAccess.flush();
        assertEquals(before, state(), "Custom material drawing must preserve each MRT slot's independent state");
    }

    @Test void translucentForegroundBlendsTheAuthoredColorAndAnOpaqueWallStillOccludesIt() {
        glDrawBuffers(new int[]{GL_COLOR_ATTACHMENT2, GL_COLOR_ATTACHMENT0, GL_COLOR_ATTACHMENT1});
        int[] otherColor = pixel(0, 20), normals = pixel(1, 20);
        glClearBufferfv(GL_COLOR, 0, new float[]{0, 0, 0, .37f});
        glClearDepth(.2);
        glClear(GL_DEPTH_BUFFER_BIT);
        glEnable(GL_SCISSOR_TEST);
        glScissor(0, 0, 10, 32);
        glClearDepth(.05);
        glClear(GL_DEPTH_BUFFER_BIT);
        glClearBufferfv(GL_COLOR, 0, new float[]{0, 1, 0, .37f});
        glDisable(GL_SCISSOR_TEST);

        IrisMaterialPassTestAccess.collect();
        var light = new Vector3f(0, 0, 1);
        submit(material(255, 0, 0, 255), new Matrix4f().translation(0, 0, -2), light);
        coveredInputs(255, 26, 51);
        IrisMaterialPass.draw(IrisMaterialPassTestAccess.drain(), IrisSceneLayout.RESOLVED);
        assertPixel(pixel(2, 20), 255, 0, 0);
        assertEquals(94, pixel(2, 20)[3], 1, "Packed scene alpha must survive the authored pass");
        assertEquals(.2f, depthAt(20), .0000001f, "An opaque avatar must not be reclassified as translucent");
        assertArrayEquals(otherColor, pixel(0, 20));
        assertArrayEquals(normals, pixel(1, 20));

        submit(material(0, 0, 255, 128), new Matrix4f().translation(0, 0, -1), light);
        IrisMaterialPassTestAccess.flush();
        assertPixel(pixel(2, 20), 127, 0, 128);
        assertPixel(pixel(2, 5), 0, 255, 0);
        assertEquals(.05f, depthAt(5), .00001f);
    }

    @Test void encodedCompositeWritesOnlyRgbAndRetainsTheOpaqueDepthSnapshot() {
        glDrawBuffer(GL_COLOR_ATTACHMENT0);
        glClearBufferfv(GL_COLOR, 0, new float[]{0, 0, 0, .37f});
        glClearDepth(.65);
        glClear(GL_DEPTH_BUFFER_BIT);
        IrisMaterialPassTestAccess.collect();
        submit(material(255, 0, 0, 255), new Matrix4f().translation(0, 0, -2), new Vector3f(0, 0, 1));
        coveredInputs(38, 26, 166);
        fillInput(IrisMaterialPass.BASE_TEXTURE_UNIT, 38);
        glActiveTexture(GL_TEXTURE0);
        IrisMaterialPass.draw(IrisMaterialPassTestAccess.drain(), new IrisSceneLayout(0, true, IrisSceneLayout.FOURTH_ROOT, false));
        assertPixel(pixel(0, 16), 38, 0, 0);
        assertEquals(94, pixel(0, 16)[3], 1);
        assertEquals(.65f, depthAt(16), .00001f);
        assertTrue(IrisMaterialPass.writesSurfaceData());
    }

    @Test void coveredRadianceTracksTheActualNativeImageAcrossExposureScalesAndEncodings() {
        MMDMaterial white = material(255, 255, 255, 255), red = material(255, 0, 0, 255);
        IrisMaterialPassTestAccess.collect();
        var view = new Matrix4f().translation(0, 0, -2);
        var light = new Vector3f(0, 0, 1);
        submit(white, view, light);
        var base = IrisMaterialPassTestAccess.drain();
        submit(red, view, light);
        var authored = IrisMaterialPassTestAccess.drain();
        for (int encoding : new int[]{IrisSceneLayout.LINEAR, IrisSceneLayout.FOURTH_ROOT, IrisSceneLayout.DISPLAY}) {
            var layout = new IrisSceneLayout(5, false, encoding, false);
            for (int nativeWhite : new int[]{255, 64, 4}) {
                coveredInputs(nativeWhite, 26, 166);
                glBindFramebuffer(GL_DRAW_FRAMEBUFFER, otherFbo);
                glDrawBuffer(GL_COLOR_ATTACHMENT0);
                int measurement = glGetFramebufferAttachmentParameteri(GL_DRAW_FRAMEBUFFER, GL_COLOR_ATTACHMENT0,
                        GL_FRAMEBUFFER_ATTACHMENT_OBJECT_NAME);
                IrisMaterialPass.draw(base, layout, IrisMaterialPass.Pass.REFERENCE, false);
                glBindFramebuffer(GL_DRAW_FRAMEBUFFER, fbo);
                glDrawBuffer(GL_COLOR_ATTACHMENT0);
                glActiveTexture(GL_TEXTURE0 + IrisMaterialPass.BASE_TEXTURE_UNIT);
                glBindTexture(GL_TEXTURE_2D, measurement);
                glActiveTexture(GL_TEXTURE0);
                IrisMaterialPass.draw(authored, layout);
                assertPixel(pixel(0, 16), nativeWhite, 0, 0);
            }
        }
    }

    @Test void visibleToonReceivesThePacksLocalShadowAndColoredLightOnlyOnMatchingGeometry() {
        var colors = BufferUtils.createByteBuffer(32 * 32 * 4);
        var depths = BufferUtils.createByteBuffer(32 * 32 * 4);
        for (int y = 0; y < 32; y++) {
            for (int x = 0; x < 32; x++) {
                colors.put((byte) (x < 10 ? 0 : 64)).put((byte) (x < 10 ? 0 : 96))
                        .put((byte) (x < 10 ? 0 : 180)).put((byte) 255);
                // The last strip is sky where the pack's rendering supplied no avatar base.
                depths.put((byte) (x < 24 ? 51 : 255)).put((byte) 0).put((byte) 0).put((byte) 255);
            }
        }
        glActiveTexture(GL_TEXTURE0 + IrisMaterialPass.SCENE_TEXTURE_UNIT);
        texture(32, 32, colors.flip());
        glActiveTexture(GL_TEXTURE0 + IrisMaterialPass.OPAQUE_DEPTH_TEXTURE_UNIT);
        int depthLayer = texture(32, 32, depths.flip());
        glActiveTexture(GL_TEXTURE0 + IrisMaterialPass.FRONT_DEPTH_TEXTURE_UNIT);
        glBindTexture(GL_TEXTURE_2D, depthLayer);
        glActiveTexture(GL_TEXTURE0);
        IrisMaterialPassTestAccess.collect();
        submit(material(255, 255, 255, 255), new Matrix4f().translation(0, 0, -2), new Vector3f(0, 0, 1));
        var draws = IrisMaterialPassTestAccess.drain();
        glBindFramebuffer(GL_DRAW_FRAMEBUFFER, otherFbo);
        glClearBufferfv(GL_COLOR, 0, new float[4]);
        int reference = glGetFramebufferAttachmentParameteri(GL_DRAW_FRAMEBUFFER, GL_COLOR_ATTACHMENT0,
                GL_FRAMEBUFFER_ATTACHMENT_OBJECT_NAME);
        IrisMaterialPass.draw(draws, IrisSceneLayout.RESOLVED, IrisMaterialPass.Pass.DISPLAY_REFERENCE, false);
        glBindFramebuffer(GL_DRAW_FRAMEBUFFER, fbo);
        glDrawBuffer(GL_COLOR_ATTACHMENT0);
        glActiveTexture(GL_TEXTURE0 + IrisMaterialPass.BASE_TEXTURE_UNIT);
        glBindTexture(GL_TEXTURE_2D, reference);
        glActiveTexture(GL_TEXTURE0);
        IrisMaterialPass.draw(draws, IrisSceneLayout.RESOLVED, IrisMaterialPass.Pass.VISIBLE, false);
        assertPixel(pixel(0, 4), 0, 0, 0);
        assertPixel(pixel(0, 16), 64, 96, 180);
        assertPixel(pixel(0, 30), 255, 255, 255);
        assertEquals(.2f, depthAt(16), .00001f);
    }

    @Test void worldColorAndDepthAloneCanSupplyVisibleLightWithoutSamplingTheDrawAttachment() {
        glBindFramebuffer(GL_FRAMEBUFFER, fbo);
        glDrawBuffer(GL_COLOR_ATTACHMENT0);
        int color = glGetFramebufferAttachmentParameteri(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0,
                GL_FRAMEBUFFER_ATTACHMENT_OBJECT_NAME);
        int worldDepth = glGenTextures();
        textures.add(worldDepth);
        glBindTexture(GL_TEXTURE_2D, worldDepth);
        glTexImage2D(GL_TEXTURE_2D, 0, GL_DEPTH_COMPONENT24, 32, 32, 0, GL_DEPTH_COMPONENT, GL_FLOAT, 0L);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
        glFramebufferTexture2D(GL_FRAMEBUFFER, GL_DEPTH_ATTACHMENT, GL_TEXTURE_2D, worldDepth, 0);
        glClearDepth(.2);
        glClear(GL_DEPTH_BUFFER_BIT);
        glClearBufferfv(GL_COLOR, 0, new float[]{.2f, .4f, .6f, 1});
        IrisMaterialPassTestAccess.collect();
        submit(material(255, 255, 255, 255), new Matrix4f().translation(0, 0, -2), new Vector3f(0, 0, 1));
        var draws = IrisMaterialPassTestAccess.drain();
        try (IrisSceneColor scene = new IrisSceneColor()) {
            assertFalse(scene.bindResolved(color, 0, 32, 32), "The original material pass requires separate depth layers");
            assertTrue(scene.bindResolved(color, worldDepth, 32, 32));
            scene.beginBaseReference();
            IrisMaterialPass.draw(draws, IrisSceneLayout.RESOLVED, IrisMaterialPass.Pass.DISPLAY_REFERENCE, false);
            scene.beginCoveredMaterials();
            scene.endDepthSampling();
            glBindFramebuffer(GL_FRAMEBUFFER, fbo);
            glClearBufferfv(GL_COLOR, 0, new float[]{1, 0, 1, 1});
            IrisMaterialPass.draw(draws, IrisSceneLayout.RESOLVED, IrisMaterialPass.Pass.VISIBLE, false);
            assertPixel(pixel(0, 16), 51, 102, 153);
        }
    }

    @Test void aBlackBackgroundOrEntirelyTransparentBaseUsesOnlyTheDisplayFallback() {
        glDrawBuffer(GL_COLOR_ATTACHMENT0);
        glClearBufferfv(GL_COLOR, 0, new float[]{0, 0, 0, .37f});
        IrisMaterialPassTestAccess.collect();
        submit(material(255, 0, 0, 128), new Matrix4f().translation(0, 0, -2), new Vector3f(0, 0, 1));
        var authored = IrisMaterialPassTestAccess.drain();
        coveredInputs(0, 26, 166);
        glActiveTexture(GL_TEXTURE0 + IrisMaterialPass.BASE_TEXTURE_UNIT);
        texture(32, 32, BufferUtils.createByteBuffer(32 * 32 * 4));
        glActiveTexture(GL_TEXTURE0);
        var hdr = new IrisSceneLayout(1, true, IrisSceneLayout.FOURTH_ROOT, false);
        IrisMaterialPass.draw(authored, hdr);
        assertPixel(pixel(0, 16), 0, 0, 0);
        IrisMaterialPass.draw(authored, IrisSceneLayout.RESOLVED, IrisMaterialPass.Pass.UNMEASURED, false);
        assertPixel(pixel(0, 16), 128, 0, 0);
        fillInput(IrisMaterialPass.BASE_TEXTURE_UNIT, 255);
        IrisMaterialPass.draw(authored, IrisSceneLayout.RESOLVED, IrisMaterialPass.Pass.UNMEASURED, false);
        assertPixel(pixel(0, 16), 128, 0, 0);
        assertEquals(94, pixel(0, 16)[3], 1);
    }

    @Test void openSkyOrAWallCannotIntroduceTheAvatarIntoExposureOrBloom() {
        glDrawBuffer(GL_COLOR_ATTACHMENT0);
        glClearBufferfv(GL_COLOR, 0, new float[]{0, .125f, 0, 1});
        var white = material(255, 255, 255, 255);
        IrisMaterialPassTestAccess.collect();
        submit(white, new Matrix4f().translation(0, 0, -2), new Vector3f(0, 0, 1));
        var commands = IrisMaterialPassTestAccess.drain();
        for (int encoding : new int[]{0, 1, 2, 3}) {
            var layout = new IrisSceneLayout(0, false, encoding, false);
            for (int[] z : List.of(new int[]{255, 255}, new int[]{13, 13},
                    new int[]{20, 30}, new int[]{65, 200})) {
                coveredInputs(255, z[0], z[1]);
                IrisMaterialPass.draw(commands, layout);
                assertPixel(pixel(0, 16), 0, 32, 0);
            }
        }
    }

    @Test void aPartlyTransparentAvatarBlendsOnceOnEachSideOfTheGlass() {
        glDrawBuffer(GL_COLOR_ATTACHMENT0);
        glClearBufferfv(GL_COLOR, 0, new float[]{0, 0, 0, .37f});
        // Column 0..7 has glass at depth .1; 8..15 has a stone wall at .05.
        // On the right the nearest scene surface is behind the avatar at .2.
        ByteBuffer front = BufferUtils.createByteBuffer(32 * 32 * 4);
        for (int y = 0; y < 32; y++) for (int x = 0; x < 32; x++)
            front.put((byte) (x < 8 ? 26 : x < 16 ? 13 : 255)).put((byte) 0).put((byte) 0).put((byte) 255);
        coveredInputs(255, 26, 255);
        glActiveTexture(GL_TEXTURE0 + IrisMaterialPass.FRONT_DEPTH_TEXTURE_UNIT);
        texture(32, 32, front.flip());
        glActiveTexture(GL_TEXTURE0);
        glEnable(GL_SCISSOR_TEST);
        glScissor(8, 0, 8, 32);
        glClearDepth(.05);
        glClear(GL_DEPTH_BUFFER_BIT);
        glClearBufferfv(GL_COLOR, 0, new float[]{0, 1, 0, .37f});
        glDisable(GL_SCISSOR_TEST);

        IrisMaterialPassTestAccess.collect();
        var light = new Vector3f(0, 0, 1);
        submit(material(255, 0, 0, 128), new Matrix4f().translation(0, 0, -2), light);
        var model = IrisMaterialPassTestAccess.drain();
        var scene = new IrisSceneLayout(5, false, IrisSceneLayout.LINEAR, false);
        IrisMaterialPass.draw(model, scene);
        assertPixel(pixel(0, 4), 128, 0, 0);
        assertPixel(pixel(0, 12), 0, 255, 0);
        assertPixel(pixel(0, 24), 0, 0, 0);
        assertEquals(94, pixel(0, 4)[3], 1);

        // Resolve the foreground glass into the display, then draw the retained pose against live depth.
        glEnable(GL_SCISSOR_TEST);
        glScissor(0, 0, 8, 32);
        submit(material(0, 0, 255, 128), new Matrix4f().translation(0, 0, -1), light);
        IrisMaterialPassTestAccess.flush();
        glDisable(GL_SCISSOR_TEST);
        IrisMaterialPass.draw(model, null);
        assertPixel(pixel(0, 4), 64, 0, 128);
        assertPixel(pixel(0, 12), 0, 255, 0);
        assertPixel(pixel(0, 24), 128, 0, 0);
    }

    @Test void finalTargetScopeRestoresSeparateFramebuffersViewportAndIndexedState() {
        configureForeignState();
        Map<String, Object> before = state();
        try (VrmGlState ignored = new VrmGlState(IrisMaterialPass.BASE_TEXTURE_UNIT + 1)) {
            glBindFramebuffer(GL_DRAW_FRAMEBUFFER, otherFbo);
            glBindFramebuffer(GL_READ_FRAMEBUFFER, fbo);
            glDrawBuffer(GL_COLOR_ATTACHMENT0);
            glViewport(0, 0, 32, 32);
            glDisable(GL_SCISSOR_TEST);
            glDisable(GL_FRAMEBUFFER_SRGB);
            IrisMaterialPass.configureSurfaceDepth();
            glDepthMask(true);
            glFrontFace(GL_CCW);
            glColorMask(true, true, true, true);
            glEnable(GL_BLEND);
            glBlendFuncSeparate(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA, GL_ONE, GL_ONE_MINUS_SRC_ALPHA);
            glBlendEquationSeparate(GL_FUNC_ADD, GL_FUNC_ADD);
            shader.useMain();
            glBindVertexArray(0);
            glBindBuffer(GL_ARRAY_BUFFER, 0);
            glActiveTexture(GL_TEXTURE0);
            glBindTexture(GL_TEXTURE_2D, 0);
            glBindSampler(0, 0);
            for (int i = IrisMaterialPass.SCENE_TEXTURE_UNIT; i <= IrisMaterialPass.BASE_TEXTURE_UNIT; i++) {
                glActiveTexture(GL_TEXTURE0 + i);
                glBindTexture(GL_TEXTURE_2D, 0);
                glBindSampler(i, 0);
            }
        }
        assertEquals(before, state());
    }

    @Test void slopeBiasResolvesJitteredBaseDepthWithoutDrawingThroughCloserWorldSurface() {
        glDrawBuffer(GL_COLOR_ATTACHMENT0);
        // z = x produces a nonzero depth slope across the rasterized surface. The
        // base program shifts X left by half a pixel, as a shader pack's TAA can do.
        // Its depth then lies slightly in front of the identical unjittered surface.
        glBindBuffer(GL_ARRAY_BUFFER, positions);
        glBufferData(GL_ARRAY_BUFFER, new float[]{-1, -1, -1, 3, -1, 3, -1, 3, -1}, GL_STATIC_DRAW);
        glDisable(GL_POLYGON_OFFSET_FILL);
        IrisMaterialPassTestAccess.collect();
        submit(material(255, 0, 0, 255), new Matrix4f().translation(-1f / 32, 0, -2), new Vector3f(0, 0, 1));
        IrisMaterialPassTestAccess.flush();

        // A closer opaque green wall covers the left half. A slope correction must
        // resolve the same-surface disagreement without bypassing world occlusion.
        glEnable(GL_SCISSOR_TEST);
        glScissor(0, 0, 16, 32);
        glClearBufferfv(GL_COLOR, 0, new float[]{0, 1, 0, 1});
        glDepthMask(true);
        glClearDepth(.05);
        glClear(GL_DEPTH_BUFFER_BIT);
        glDisable(GL_SCISSOR_TEST);
        MMDMaterial authored = material(0, 0, 255, 255);
        IrisMaterialPassTestAccess.collect();
        submit(authored, new Matrix4f().translation(0, 0, -2), new Vector3f(0, 0, 1));
        IrisMaterialPassTestAccess.flush();
        for (int x = 18; x < 28; x++)
            assertPixel(pixel(0, x), 255, 0, 0); // Reproduces exposed base colors without the fix.

        glPolygonOffset(.25f, 7.5f); // Preserve parameters even when the external enable is false.
        try (VrmGlState ignored = new VrmGlState()) {
            IrisMaterialPass.configureSurfaceDepth();
            IrisMaterialPassTestAccess.collect();
            submit(authored, new Matrix4f().translation(0, 0, -2), new Vector3f(0, 0, 1));
            IrisMaterialPassTestAccess.flush();
        }
        assertFalse(glIsEnabled(GL_POLYGON_OFFSET_FILL));
        assertEquals(.25f, glGetFloat(GL_POLYGON_OFFSET_FACTOR), 0);
        assertEquals(7.5f, glGetFloat(GL_POLYGON_OFFSET_UNITS), 0);
        for (int y = 4; y < 28; y++) {
            for (int x = 4; x < 28; x++) {
                int[] pixel = pixel(0, x, y);
                if (x < 16) assertPixel(pixel, 0, 255, 0);
                else assertPixel(pixel, 0, 0, 255);
            }
        }
        assertEquals(.05f, depthAt(8), .0001f, "The foreground wall keeps its original depth");
    }

    @Test void deferredColorsRespectTheWorldDepthBuffer() {
        glDrawBuffer(GL_COLOR_ATTACHMENT0);
        glEnable(GL_SCISSOR_TEST);
        glScissor(0, 0, 16, 32);
        glClearDepth(.1);
        glClear(GL_DEPTH_BUFFER_BIT);
        glDisable(GL_SCISSOR_TEST);
        IrisMaterialPassTestAccess.collect();
        submit(material(255, 0, 0, 255), new Matrix4f().translation(0, 0, -2), new Vector3f(0, 0, 1));
        IrisMaterialPassTestAccess.flush();
        assertPixel(pixel(0, 8), 51, 77, 102);
        assertPixel(pixel(0, 24), 255, 0, 0);
        assertEquals(.1f, depthAt(8), .0001f);
        assertEquals(.2f, depthAt(24), .0001f);
    }

    @Test void translucentTexturesBlendInFarToNearInstanceOrder() {
        glDrawBuffer(GL_COLOR_ATTACHMENT0);
        glClearBufferfv(GL_COLOR, 0, new float[]{0, 0, 0, 1});
        IrisMaterialPassTestAccess.collect();
        submit(material(0, 0, 255, 128), new Matrix4f().translation(0, 0, -2), new Vector3f(0, 0, 1));
        submit(material(255, 0, 0, 128), new Matrix4f().translation(0, 0, -8), new Vector3f(0, 0, 1));
        IrisMaterialPassTestAccess.flush();
        assertPixel(pixel(0, 16), 64, 0, 128);
    }

    @Test void alphaCutoutDoesNotWriteColorOrDepth() {
        glDrawBuffer(GL_COLOR_ATTACHMENT0);
        int[] before = pixel(0, 16);
        IrisMaterialPassTestAccess.collect();
        submit(material(255, 0, 0, 0), new Matrix4f().translation(0, 0, -2), new Vector3f(0, 0, 1));
        IrisMaterialPassTestAccess.flush();
        assertArrayEquals(before, pixel(0, 16));
        assertEquals(1, depthAt(16), .0001f);
    }

    @Test void modelReleasedBeforeTheFinalPassCannotDrawDeletedResources() {
        glDrawBuffer(GL_COLOR_ATTACHMENT0);
        int[] before = pixel(0, 16);
        IrisMaterialPassTestAccess.collect();
        submit(material(255, 0, 0, 255), new Matrix4f().translation(0, 0, -2), new Vector3f(0, 0, 1));
        renderer.close();
        IrisMaterialPassTestAccess.flush();
        assertArrayEquals(before, pixel(0, 16));
    }

    private void submit(MMDMaterial material, Matrix4f view, Vector3f light) {
        renderer.submit(shader, submeshes, 1, 4, GL_UNSIGNED_INT, indices, positions, normals, uvs,
                new MMDMaterial[]{material}, 0, projection, view, 1, light, (id, alpha) -> alpha);
    }

    private void clear() {
        glBindFramebuffer(GL_FRAMEBUFFER, fbo);
        glDrawBuffers(new int[]{GL_COLOR_ATTACHMENT0, GL_COLOR_ATTACHMENT1, GL_COLOR_ATTACHMENT2});
        glViewport(0, 0, 32, 32);
        glDisable(GL_SCISSOR_TEST);
        glDisable(GL_FRAMEBUFFER_SRGB);
        glDisable(GL_BLEND);
        glDisable(GL_CULL_FACE);
        glColorMask(true, true, true, true);
        glDepthMask(true);
        glFrontFace(GL_CCW);
        glClearDepth(1);
        glClear(GL_DEPTH_BUFFER_BIT);
        for (int i = 0; i < 3; i++) glClearBufferfv(GL_COLOR, i, new float[]{.2f + .2f * i, .3f, .4f, 1});
    }

    private void configureForeignState() {
        glBindFramebuffer(GL_DRAW_FRAMEBUFFER, fbo);
        glBindFramebuffer(GL_READ_FRAMEBUFFER, otherFbo);
        glDrawBuffers(new int[]{GL_COLOR_ATTACHMENT2, GL_COLOR_ATTACHMENT0, GL_COLOR_ATTACHMENT1});
        glViewport(2, 1, 26, 29);
        glScissor(3, 4, 20, 22);
        glEnable(GL_SCISSOR_TEST);
        glEnable(GL_FRAMEBUFFER_SRGB);
        glEnable(GL_POLYGON_OFFSET_FILL);
        glPolygonOffset(.75f, 3.5f);
        glDisable(GL_DEPTH_TEST);
        glDepthMask(false);
        glDepthFunc(GL_GREATER);
        glFrontFace(GL_CW);
        glEnable(GL_CULL_FACE);
        glCullFace(GL_FRONT);
        int count = glGetInteger(GL_MAX_DRAW_BUFFERS);
        for (int i = 0; i < count; i++) {
            if (i % 2 == 0) glDisablei(GL_BLEND, i); else glEnablei(GL_BLEND, i);
            glColorMaski(i, i % 2 == 0, i % 3 == 0, i % 2 != 0, i % 3 != 0);
            if (independentBlend()) {
                int src = i % 2 == 0 ? GL_ONE : GL_DST_ALPHA;
                int dst = i % 2 == 0 ? GL_ZERO : GL_ONE_MINUS_SRC_ALPHA;
                if (GL.getCapabilities().OpenGL40) {
                    GL40C.glBlendFuncSeparatei(i, src, dst, GL_ONE_MINUS_DST_ALPHA, GL_SRC_ALPHA);
                    GL40C.glBlendEquationSeparatei(i, GL_FUNC_REVERSE_SUBTRACT, GL_FUNC_SUBTRACT);
                } else {
                    ARBDrawBuffersBlend.glBlendFuncSeparateiARB(i, src, dst, GL_ONE_MINUS_DST_ALPHA, GL_SRC_ALPHA);
                    ARBDrawBuffersBlend.glBlendEquationSeparateiARB(i, GL_FUNC_REVERSE_SUBTRACT, GL_FUNC_SUBTRACT);
                }
            }
        }
        for (int i = 0; i <= IrisMaterialPass.BASE_TEXTURE_UNIT; i++) {
            glActiveTexture(GL_TEXTURE0 + i);
            texture(1, 1, BufferUtils.createByteBuffer(4).putInt(-1).flip());
            int sampler = glGenSamplers();
            samplers.add(sampler);
            glBindSampler(i, sampler);
        }
        glActiveTexture(GL_TEXTURE7);
        int vao = glGenVertexArrays();
        vaos.add(vao);
        glBindVertexArray(vao);
        glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, indices);
        glBindBuffer(GL_ARRAY_BUFFER, normals);
        shader.useOutline();
    }

    private static Map<String, Object> state() {
        Map<String, Object> state = new LinkedHashMap<>();
        for (int key : new int[]{GL_CURRENT_PROGRAM, GL_VERTEX_ARRAY_BINDING, GL_ARRAY_BUFFER_BINDING,
                GL_ELEMENT_ARRAY_BUFFER_BINDING, GL_DRAW_FRAMEBUFFER_BINDING, GL_READ_FRAMEBUFFER_BINDING,
                GL_ACTIVE_TEXTURE, GL_DEPTH_FUNC, GL_FRONT_FACE, GL_CULL_FACE_MODE}) state.put("value/" + key, glGetInteger(key));
        for (int key : new int[]{GL_SCISSOR_TEST, GL_FRAMEBUFFER_SRGB, GL_DEPTH_TEST, GL_CULL_FACE,
                GL_POLYGON_OFFSET_FILL}) state.put("enabled/" + key, glIsEnabled(key));
        state.put("polygonOffsetFactor", glGetFloat(GL_POLYGON_OFFSET_FACTOR));
        state.put("polygonOffsetUnits", glGetFloat(GL_POLYGON_OFFSET_UNITS));
        state.put("depthMask", glGetBoolean(GL_DEPTH_WRITEMASK));
        for (int key : new int[]{GL_VIEWPORT, GL_SCISSOR_BOX}) {
            int[] values = new int[4];
            glGetIntegerv(key, values);
            state.put("vector/" + key, Arrays.stream(values).boxed().toList());
        }
        ByteBuffer mask = BufferUtils.createByteBuffer(4);
        int[] blendKeys = {GL_BLEND_SRC_RGB, GL_BLEND_DST_RGB, GL_BLEND_SRC_ALPHA, GL_BLEND_DST_ALPHA,
                GL_BLEND_EQUATION_RGB, GL_BLEND_EQUATION_ALPHA};
        for (int i = 0; i < glGetInteger(GL_MAX_DRAW_BUFFERS); i++) {
            state.put("drawBuffer/" + i, glGetInteger(GL_DRAW_BUFFER0 + i));
            state.put("blendEnabled/" + i, glIsEnabledi(GL_BLEND, i));
            glGetBooleani_v(GL_COLOR_WRITEMASK, i, mask);
            state.put("colorMask/" + i, List.of(mask.get(0), mask.get(1), mask.get(2), mask.get(3)));
            for (int key : blendKeys) state.put("blend/" + i + "/" + key,
                    independentBlend() ? glGetIntegeri(key, i) : glGetInteger(key));
        }
        int active = glGetInteger(GL_ACTIVE_TEXTURE);
        for (int i = 0; i <= IrisMaterialPass.BASE_TEXTURE_UNIT; i++) {
            glActiveTexture(GL_TEXTURE0 + i);
            state.put("texture/" + i, glGetInteger(GL_TEXTURE_BINDING_2D));
            state.put("sampler/" + i, glGetInteger(GL_SAMPLER_BINDING));
        }
        glActiveTexture(active);
        return state;
    }

    private static boolean independentBlend() {
        return GL.getCapabilities().OpenGL40 || GL.getCapabilities().GL_ARB_draw_buffers_blend;
    }

    private MMDMaterial material(int r, int g, int b, int alpha) {
        MMDMaterial material = new MMDMaterial();
        ByteBuffer rgba = BufferUtils.createByteBuffer(4).put(new byte[]{(byte) r, (byte) g, (byte) b, (byte) alpha}).flip();
        material.tex = texture(1, 1, rgba);
        return material;
    }

    private void coveredInputs(int nativeWhite, int front, int opaque) {
        fillInput(IrisMaterialPass.SCENE_TEXTURE_UNIT, nativeWhite);
        fillInput(IrisMaterialPass.FRONT_DEPTH_TEXTURE_UNIT, front);
        fillInput(IrisMaterialPass.OPAQUE_DEPTH_TEXTURE_UNIT, opaque);
        fillInput(IrisMaterialPass.BASE_TEXTURE_UNIT, 255);
        glActiveTexture(GL_TEXTURE0);
    }

    private void fillInput(int unit, int gray) {
        ByteBuffer pixels = BufferUtils.createByteBuffer(32 * 32 * 4);
        for (int i = 0; i < 32 * 32; i++)
            pixels.put((byte) gray).put((byte) gray).put((byte) gray).put((byte) 255);
        glActiveTexture(GL_TEXTURE0 + unit);
        texture(32, 32, pixels.flip());
    }

    private int texture(int width, int height, ByteBuffer pixels) {
        int texture = glGenTextures();
        textures.add(texture);
        glBindTexture(GL_TEXTURE_2D, texture);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, width, height, 0, GL_RGBA, GL_UNSIGNED_BYTE, pixels);
        return texture;
    }

    private int buffer(float... data) {
        int buffer = glGenBuffers();
        buffers.add(buffer);
        glBindBuffer(GL_ARRAY_BUFFER, buffer);
        glBufferData(GL_ARRAY_BUFFER, data, GL_STATIC_DRAW);
        return buffer;
    }

    private int[] pixel(int attachment, int x) {
        return pixel(attachment, x, 16);
    }

    private int[] pixel(int attachment, int x, int y) {
        glBindFramebuffer(GL_READ_FRAMEBUFFER, fbo);
        glReadBuffer(GL_COLOR_ATTACHMENT0 + attachment);
        ByteBuffer pixel = BufferUtils.createByteBuffer(4);
        glReadPixels(x, y, 1, 1, GL_RGBA, GL_UNSIGNED_BYTE, pixel);
        return new int[]{Byte.toUnsignedInt(pixel.get(0)), Byte.toUnsignedInt(pixel.get(1)), Byte.toUnsignedInt(pixel.get(2)), Byte.toUnsignedInt(pixel.get(3))};
    }

    private float depthAt(int x) {
        glBindFramebuffer(GL_READ_FRAMEBUFFER, fbo);
        var pixel = BufferUtils.createFloatBuffer(1);
        glReadPixels(x, 16, 1, 1, GL_DEPTH_COMPONENT, GL_FLOAT, pixel);
        return pixel.get(0);
    }

    private static void assertPixel(int[] pixel, int r, int g, int b) {
        assertEquals(r, pixel[0], 2, "red");
        assertEquals(g, pixel[1], 2, "green");
        assertEquals(b, pixel[2], 2, "blue");
    }
}
