package com.shiroha.mmdskin.renderer.runtime.model.opengl;

import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.function.IntConsumer;
import static org.lwjgl.opengl.GL33C.*;

/** Prepared without GL. The render thread advances transfers before painting the menu. */
final class ModelUploadPlan {
    static final int CHUNK_BYTES = 256 * 1024;
    private static final long FRAME_NANOS = 1_500_000L;
    interface Step { boolean advance(int maxBytes); }
    private final ArrayDeque<Step> steps = new ArrayDeque<>();

    void add(Step step) { steps.add(step); }
    void once(Runnable action) { add(limit -> { action.run(); return true; }); }

    boolean advanceFrame() {
        long start = System.nanoTime();
        for (int i = 0; i < 4 && !steps.isEmpty(); i++) {
            if (steps.element().advance(CHUNK_BYTES)) steps.remove();
            if (System.nanoTime() - start >= FRAME_NANOS) break;
        }
        return steps.isEmpty();
    }

    void finishImmediately() {
        while (!steps.isEmpty()) if (steps.element().advance(Integer.MAX_VALUE)) steps.remove();
    }

    void buffer(int size, ByteBuffer data, int usage, IntConsumer assign) {
        add(new Step() {
            private int buffer, offset;
            public boolean advance(int maxBytes) {
                int previous = glGetInteger(GL_COPY_WRITE_BUFFER);
                try {
                    if (buffer == 0) {
                        buffer = glGenBuffers();
                        assign.accept(buffer);
                        glBindBuffer(GL_COPY_WRITE_BUFFER, buffer);
                        if (data != null && maxBytes >= size) {
                            glBufferData(GL_COPY_WRITE_BUFFER, data, usage);
                            return true;
                        }
                        glBufferData(GL_COPY_WRITE_BUFFER, size, usage);
                        if (data == null) return true;
                    } else glBindBuffer(GL_COPY_WRITE_BUFFER, buffer);
                    int length = Math.min(maxBytes, size - offset);
                    glBufferSubData(GL_COPY_WRITE_BUFFER, offset, data.slice(offset, length));
                    offset += length;
                    return offset == size;
                } finally { glBindBuffer(GL_COPY_WRITE_BUFFER, previous); }
            }
        });
    }
}
