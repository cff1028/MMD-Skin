package com.shiroha.mmdskin.renderer.pipeline.shader;

import static org.lwjgl.opengl.GL43C.*;

/** The bindings a skinning dispatch temporarily borrows from the active world pipeline. */
public final class SkinningComputeState implements AutoCloseable {
    private final int program = glGetInteger(GL_CURRENT_PROGRAM);
    private final int genericStorage = glGetInteger(GL_SHADER_STORAGE_BUFFER_BINDING);
    private final int[] buffers;
    private final long[] offsets;
    private final long[] sizes;

    /** Some shader packs keep their voxel or lighting data bound between world draws. */
    public static SkinningComputeState preserveStorage(int bindings) {
        var caps = org.lwjgl.opengl.GL.getCapabilities();
        if (bindings <= 0 || !(caps.OpenGL43 || caps.GL_ARB_shader_storage_buffer_object)) return null;
        return new SkinningComputeState(Math.min(bindings, glGetInteger(GL_MAX_SHADER_STORAGE_BUFFER_BINDINGS)));
    }

    SkinningComputeState(int bindingCount) {
        buffers = new int[bindingCount];
        offsets = new long[bindingCount];
        sizes = new long[bindingCount];
        // Only these slots are changed by skinning. Querying every implementation slot
        // on each eye/shadow draw adds unnecessary driver round trips.
        for (int i = 0; i < bindingCount; i++) {
            buffers[i] = glGetIntegeri(GL_SHADER_STORAGE_BUFFER_BINDING, i);
            offsets[i] = glGetInteger64i(GL_SHADER_STORAGE_BUFFER_START, i);
            sizes[i] = glGetInteger64i(GL_SHADER_STORAGE_BUFFER_SIZE, i);
        }
    }

    @Override
    public void close() {
        try {
            for (int i = 0; i < buffers.length; i++) {
                if (buffers[i] == 0 || sizes[i] == 0) {
                    glBindBufferBase(GL_SHADER_STORAGE_BUFFER, i, buffers[i]);
                } else {
                    glBindBufferRange(GL_SHADER_STORAGE_BUFFER, i, buffers[i], offsets[i], sizes[i]);
                }
            }
        } finally {
            // glBindBufferBase/Range also overwrite the generic binding. Restore it last.
            glBindBuffer(GL_SHADER_STORAGE_BUFFER, genericStorage);
            glUseProgram(program);
        }
    }

    static CopyWriteBinding copyWrite() {
        return new CopyWriteBinding();
    }

    static final class CopyWriteBinding implements AutoCloseable {
        private final int buffer = glGetInteger(GL_COPY_WRITE_BUFFER_BINDING);

        @Override
        public void close() {
            glBindBuffer(GL_COPY_WRITE_BUFFER, buffer);
        }
    }
}
