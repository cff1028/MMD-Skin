package com.shiroha.mmdskin.renderer.pipeline.shader;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.glfw.GLFW.*;
import static org.lwjgl.opengl.GL43C.*;

@EnabledIfSystemProperty(named = "mmdskin.test.gl", matches = "true")
class SkinningComputeShaderGlTest {
    private long window;
    private final List<Integer> buffers = new ArrayList<>();
    private SkinningComputeShader shader;
    private int externalProgram, genericStorage, copyWrite;
    private final int[] bindings = new int[13];
    private final long[] offsets = new long[13], sizes = new long[13];

    @BeforeEach void context() {
        assertTrue(glfwInit());
        glfwDefaultWindowHints();
        glfwWindowHint(GLFW_VISIBLE, GLFW_FALSE);
        glfwWindowHint(GLFW_CONTEXT_VERSION_MAJOR, 4);
        glfwWindowHint(GLFW_CONTEXT_VERSION_MINOR, 3);
        glfwWindowHint(GLFW_OPENGL_PROFILE, GLFW_OPENGL_CORE_PROFILE);
        window = glfwCreateWindow(32, 32, "MMD compute isolation", 0, 0);
        assertNotEquals(0, window, "An OpenGL 4.3 desktop driver is required");
        glfwMakeContextCurrent(window);
        GL.createCapabilities();
        shader = new SkinningComputeShader();
        assertTrue(shader.init());
        externalProgram = ShaderCompiler.compileComputeProgram(
                "#version 430 core\nlayout(local_size_x=1) in; void main() {}", "external compute fixture");
        assertNotEquals(0, externalProgram);
    }

    @AfterEach void close() {
        if (shader != null) shader.cleanup();
        glUseProgram(0);
        if (externalProgram != 0) glDeleteProgram(externalProgram);
        for (int buffer : buffers) glDeleteBuffers(buffer);
        glfwMakeContextCurrent(0);
        GL.setCapabilities(null);
        if (window != 0) glfwDestroyWindow(window);
        glfwTerminate();
    }

    @Test void dispatchSkinsMorphsAndPreservesExternalProgramAndStorageRanges() {
        int pos = floats(1, 2, 3), normal = floats(0, 1, 0);
        int indices = buffer(16);
        glBindBuffer(GL_COPY_WRITE_BUFFER, indices);
        glBufferSubData(GL_COPY_WRITE_BUFFER, 0, new int[]{0, 0, 0, 0});
        int weights = floats(1, 0, 0, 0);
        int bones = floats(1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, 4, 0, 0, 1);
        int uv = floats(.25f, .75f), morph = floats(2, 0, 0), morphWeight = floats(.5f);
        int uvMorph = floats(.2f, -.4f), uvWeight = floats(.5f);
        int outPos = buffer(12), outNormal = buffer(12), outUv = buffer(8);
        externalState();

        shader.dispatch(new SkinningComputeShader.DispatchParams(pos, normal, indices, weights, uv,
                outPos, outNormal, outUv, bones, morph, morphWeight, 1, uvMorph, uvWeight, 1, 1));

        assertExternalState();
        glMemoryBarrier(GL_BUFFER_UPDATE_BARRIER_BIT);
        assertArrayEquals(new float[]{6, 2, 3}, read(outPos, 3), .0001f);
        assertArrayEquals(new float[]{0, 1, 0}, read(outNormal, 3), .0001f);
        assertArrayEquals(new float[]{.35f, .55f}, read(outUv, 2), .0001f);
        assertEquals(GL_NO_ERROR, glGetError());
    }

    @Test void restoresComputeStateWhenDispatchPreparationThrows() {
        externalState();
        assertThrows(IllegalStateException.class, () -> {
            try (var ignored = new SkinningComputeState(13)) {
                glUseProgram(0);
                for (int i = 0; i < 13; i++) glBindBufferBase(GL_SHADER_STORAGE_BUFFER, i, 0);
                throw new IllegalStateException("failed preparation");
            }
        });
        assertExternalState();
        assertEquals(GL_NO_ERROR, glGetError());
    }

    @Test void allocationAndEveryUploadPreserveCopyBindingAndCallerBufferPositions() {
        externalState();
        int[] output = SkinningComputeShader.createOutputBuffers(1);
        for (int buffer : output) buffers.add(buffer);
        assertExternalState();
        int bone = SkinningComputeShader.createBoneMatrixBuffer(); buffers.add(bone);
        int[] morph = SkinningComputeShader.createMorphBuffers(1);
        int[] uvMorph = SkinningComputeShader.createUvMorphBuffers(1);
        for (int buffer : morph) buffers.add(buffer);
        for (int buffer : uvMorph) buffers.add(buffer);
        buffers.add(SkinningComputeShader.createSkinnedUvBuffer(1));
        assertExternalState();

        FloatBuffer matrices = BufferUtils.createFloatBuffer(32);
        matrices.position(3).limit(25);
        shader.uploadBoneMatrices(bone, matrices, 1);
        assertEquals(3, matrices.position()); assertEquals(25, matrices.limit());
        ByteBuffer offsets = BufferUtils.createByteBuffer(12);
        shader.uploadMorphOffsets(morph[0], offsets);
        shader.uploadUvMorphOffsets(uvMorph[0], offsets);
        FloatBuffer weights = BufferUtils.createFloatBuffer(1);
        weights.put(0, .5f).position(1);
        shader.updateMorphWeights(morph[1], weights);
        shader.updateUvMorphWeights(uvMorph[1], weights);
        assertEquals(1, weights.position());
        assertExternalState();
        assertThrows(IllegalArgumentException.class,
                () -> shader.uploadBoneMatrices(bone, BufferUtils.createFloatBuffer(4), 1));
        assertExternalState();
        assertEquals(GL_NO_ERROR, glGetError());
    }

    private void externalState() {
        int alignment = glGetInteger(GL_SHADER_STORAGE_BUFFER_OFFSET_ALIGNMENT);
        int ranges = buffer((long) alignment * 14 + 64);
        genericStorage = buffer(64); copyWrite = buffer(64);
        for (int i = 0; i < 13; i++) {
            if (i % 3 == 0) glBindBufferBase(GL_SHADER_STORAGE_BUFFER, i, 0);
            else glBindBufferRange(GL_SHADER_STORAGE_BUFFER, i, ranges, (long) alignment * i, 32);
            bindings[i] = glGetIntegeri(GL_SHADER_STORAGE_BUFFER_BINDING, i);
            offsets[i] = glGetInteger64i(GL_SHADER_STORAGE_BUFFER_START, i);
            sizes[i] = glGetInteger64i(GL_SHADER_STORAGE_BUFFER_SIZE, i);
        }
        glBindBuffer(GL_SHADER_STORAGE_BUFFER, genericStorage);
        glBindBuffer(GL_COPY_WRITE_BUFFER, copyWrite);
        glUseProgram(externalProgram);
    }

    private void assertExternalState() {
        assertEquals(externalProgram, glGetInteger(GL_CURRENT_PROGRAM));
        assertEquals(genericStorage, glGetInteger(GL_SHADER_STORAGE_BUFFER_BINDING));
        assertEquals(copyWrite, glGetInteger(GL_COPY_WRITE_BUFFER_BINDING));
        for (int i = 0; i < 13; i++) {
            assertEquals(bindings[i], glGetIntegeri(GL_SHADER_STORAGE_BUFFER_BINDING, i), "slot " + i);
            assertEquals(offsets[i], glGetInteger64i(GL_SHADER_STORAGE_BUFFER_START, i), "offset " + i);
            assertEquals(sizes[i], glGetInteger64i(GL_SHADER_STORAGE_BUFFER_SIZE, i), "size " + i);
        }
    }

    private int buffer(long bytes) {
        int buffer = glGenBuffers(); buffers.add(buffer);
        glBindBuffer(GL_COPY_WRITE_BUFFER, buffer);
        glBufferData(GL_COPY_WRITE_BUFFER, bytes, GL_DYNAMIC_COPY);
        return buffer;
    }

    private int floats(float... values) {
        int buffer = buffer((long) values.length * 4);
        glBufferSubData(GL_COPY_WRITE_BUFFER, 0, values);
        return buffer;
    }

    private float[] read(int buffer, int size) {
        glBindBuffer(GL_COPY_READ_BUFFER, buffer);
        float[] values = new float[size];
        glGetBufferSubData(GL_COPY_READ_BUFFER, 0, values);
        return values;
    }
}
