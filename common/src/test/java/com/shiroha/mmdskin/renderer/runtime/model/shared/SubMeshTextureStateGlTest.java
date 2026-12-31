package com.shiroha.mmdskin.renderer.runtime.model.shared;

import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.systems.RenderSystem;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.lwjgl.opengl.GL;
import org.lwjgl.system.MemoryStack;

import java.nio.ByteBuffer;

import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.glfw.GLFW.*;
import static org.lwjgl.opengl.GL33C.*;

/** Opt-in native regression: run :common:test -PmmdskinGlTests=true with a desktop GL driver. */
@EnabledIfSystemProperty(named = "mmdskin.test.gl", matches = "true")
class SubMeshTextureStateGlTest {
    @Test
    void itemAtlasAndAlphaCutoutSurviveModelAndOutlinePasses() {
        inContext(() -> verifyPasses(false));
    }

    @Test
    void irisBasePassWritesOnlyOpaqueEffectiveMaterialsAndRetainsTextureCutouts() {
        inContext(() -> verifyPasses(true));
    }

    private static void inContext(Runnable test) {
        assertTrue(glfwInit(), "GLFW initialization");
        glfwWindowHint(GLFW_VISIBLE, GLFW_FALSE);
        glfwWindowHint(GLFW_CONTEXT_VERSION_MAJOR, 3);
        glfwWindowHint(GLFW_CONTEXT_VERSION_MINOR, 3);
        glfwWindowHint(GLFW_OPENGL_PROFILE, GLFW_OPENGL_CORE_PROFILE);
        long window = glfwCreateWindow(32, 32, "MMD texture-state regression", 0, 0);
        assertNotEquals(0, window, "Hidden GL context");
        try {
            glfwMakeContextCurrent(window);
            GL.createCapabilities();
            if (!RenderSystem.isOnRenderThread()) RenderSystem.initRenderThread();
            test.run();
        } finally {
            glfwMakeContextCurrent(0);
            GL.setCapabilities(null);
            glfwDestroyWindow(window);
            glfwTerminate();
        }
    }

    private static void verifyPasses(boolean baseOnly) {
        int program = createProgram();
        int vao = glGenVertexArrays();
        int indices = glGenBuffers();
        int atlas = glGenTextures();
        int modelTexture = glGenTextures();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            RenderSystem.activeTexture(GL_TEXTURE0);
            // A red item atlas has a transparent lower-left corner. The model uses opaque blue.
            upload(atlas, 2, 2, stack.bytes(
                    (byte) 230, (byte) 40, (byte) 20, (byte) 0,
                    (byte) 230, (byte) 40, (byte) 20, (byte) 255,
                    (byte) 230, (byte) 40, (byte) 20, (byte) 255,
                    (byte) 230, (byte) 40, (byte) 20, (byte) 255));
            upload(modelTexture, 1, 1, stack.bytes((byte) 20, (byte) 60, (byte) 220, (byte) 255));
            glBindVertexArray(vao);
            glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, indices);
            glBufferData(GL_ELEMENT_ARRAY_BUFFER, stack.ints(0, 1, 2), GL_STATIC_DRAW);
            glUseProgram(program);
            glUniform1i(glGetUniformLocation(program, "Sampler0"), 0);
            glViewport(0, 0, 32, 32);
            RenderSystem.disableBlend();
            RenderSystem.disableDepthTest();
            RenderSystem.disableCull();
            glDisable(GL_SCISSOR_TEST);
            ByteBuffer subMesh = stack.calloc(20);
            subMesh.putInt(8, 3).putFloat(12, 1).put(16, (byte) 1).put(17, (byte) 1);

            if (baseOnly) {
                // Test effective expression opacity, not merely the authored submesh alpha.
                float[][] cases = {{.5f, 2f, 1f}, {1f, .5f, 0f}, {1f, 1f, 1f}, {1f, Float.NaN, 0f}};
                for (float[] values : cases) {
                    subMesh.putFloat(12, values[0]);
                    glClearColor(0, 1, 0, 1); glClear(GL_COLOR_BUFFER_BIT);
                    SubMeshDrawHelper.draw(subMesh, 1, 4, GL_UNSIGNED_INT, ignored -> atlas,
                            SubMeshDrawHelper.opaqueOnly((ignored, alpha) -> alpha * values[1]));
                    ByteBuffer pixel = stack.malloc(4);
                    glReadPixels(24, 24, 1, 1, GL_RGBA, GL_UNSIGNED_BYTE, pixel);
                    assertEquals(values[2] == 1 ? 230 : 0, pixel.get(0) & 255,
                            "Only fully opaque effective alpha belongs in the Iris base pass");
                    glReadPixels(4, 4, 1, 1, GL_RGBA, GL_UNSIGNED_BYTE, pixel);
                    assertEquals(255, pixel.get(1) & 255, "The pack's texture alpha cutout must survive");
                }
                assertEquals(GL_NO_ERROR, glGetError());
                return;
            }

            for (boolean outline : new boolean[]{false, true}) {
                // The eye pass already bound this atlas before the extra mirror pass.
                RenderSystem.bindTexture(atlas);
                if (outline) {
                    SubMeshDrawHelper.drawOutline(subMesh, 1, 4, GL_UNSIGNED_INT,
                            ignored -> modelTexture, (ignored, alpha) -> alpha);
                } else {
                    SubMeshDrawHelper.draw(subMesh, 1, 4, GL_UNSIGNED_INT,
                            ignored -> modelTexture, (ignored, alpha) -> alpha);
                }
                // This is the same cached bind used by CompiledShaderProgram.apply for held items.
                RenderSystem.setShaderTexture(0, atlas);
                RenderSystem.bindTexture(atlas);
                int boundTexture = glGetInteger(GL_TEXTURE_BINDING_2D);
                glClearColor(0, 1, 0, 1);
                glClear(GL_COLOR_BUFFER_BIT);
                glDrawArrays(GL_TRIANGLES, 0, 3);
                ByteBuffer pixel = stack.malloc(4);
                glReadPixels(24, 24, 1, 1, GL_RGBA, GL_UNSIGNED_BYTE, pixel);
                boolean itemIsRed = (pixel.get(0) & 255) > 220 && (pixel.get(2) & 255) < 30;
                glReadPixels(4, 4, 1, 1, GL_RGBA, GL_UNSIGNED_BYTE, pixel);
                int cornerGreen = pixel.get(1) & 255;
                assertAll("After model pass; outline=" + outline,
                        () -> assertEquals(atlas, boundTexture, "Minecraft texture cache is stale"),
                        () -> assertTrue(itemIsRed, "Held item sampled the model's blue texture"),
                        () -> assertEquals(255, cornerGreen, "Transparent corner did not preserve background"));
                assertEquals(GL_NO_ERROR, glGetError());
            }
        } finally {
            RenderSystem.setShaderTexture(0, 0);
            RenderSystem.bindTexture(0);
            GlStateManager._deleteTexture(atlas);
            GlStateManager._deleteTexture(modelTexture);
            glUseProgram(0);
            glDeleteProgram(program);
            glDeleteBuffers(indices);
            glDeleteVertexArrays(vao);
        }
    }

    private static void upload(int texture, int width, int height, ByteBuffer rgba) {
        RenderSystem.bindTexture(texture);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, width, height, 0, GL_RGBA, GL_UNSIGNED_BYTE, rgba);
    }

    private static int createProgram() {
        int vertex = compile(GL_VERTEX_SHADER, """
                #version 330 core
                out vec2 uv;
                void main() {
                    vec2 p = vec2[3](vec2(-1,-1), vec2(3,-1), vec2(-1,3))[gl_VertexID];
                    uv = p * 0.5 + 0.5;
                    gl_Position = vec4(p, 0, 1);
                }
                """);
        int fragment = compile(GL_FRAGMENT_SHADER, """
                #version 330 core
                uniform sampler2D Sampler0;
                in vec2 uv;
                out vec4 color;
                void main() {
                    color = texture(Sampler0, uv);
                    if (color.a < 0.1) discard;
                }
                """);
        int program = glCreateProgram();
        glAttachShader(program, vertex);
        glAttachShader(program, fragment);
        glLinkProgram(program);
        glDeleteShader(vertex);
        glDeleteShader(fragment);
        assertEquals(GL_TRUE, glGetProgrami(program, GL_LINK_STATUS), glGetProgramInfoLog(program));
        return program;
    }

    private static int compile(int type, String source) {
        int shader = glCreateShader(type);
        glShaderSource(shader, source);
        glCompileShader(shader);
        assertEquals(GL_TRUE, glGetShaderi(shader, GL_COMPILE_STATUS), glGetShaderInfoLog(shader));
        return shader;
    }
}
