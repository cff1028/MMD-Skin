package com.shiroha.mmdskin.renderer.runtime.model.shared;

import org.apache.logging.log4j.LogManager;
import static org.lwjgl.opengl.GL33C.*;

/** Supplies glTF color factors even when the pack omits Minecraft's ColorModulator uniform. */
final class VrmIrisVertexColor implements AutoCloseable {
    private int program, vao, output;
    private long capacity;

    int prepare(VrmMaterial material, int input, int vertices) {
        float[] factor = material.baseColor;
        boolean opaque = material.alphaMode == 0;
        if (!opaque && factor[0] == 1 && factor[1] == 1 && factor[2] == 1 && factor[3] == 1) return input;
        if (vertices <= 0 || !init()) return 0;
        int previousProgram = glGetInteger(GL_CURRENT_PROGRAM), previousVao = glGetInteger(GL_VERTEX_ARRAY_BINDING);
        int previousArray = glGetInteger(GL_ARRAY_BUFFER_BINDING), previousFeedback = glGetInteger(GL_TRANSFORM_FEEDBACK_BUFFER_BINDING);
        int previousIndexed = glGetIntegeri(GL_TRANSFORM_FEEDBACK_BUFFER_BINDING, 0);
        long previousStart = glGetInteger64i(GL_TRANSFORM_FEEDBACK_BUFFER_START, 0);
        long previousSize = glGetInteger64i(GL_TRANSFORM_FEEDBACK_BUFFER_SIZE, 0);
        boolean discard = glIsEnabled(GL_RASTERIZER_DISCARD);
        try {
            glBindVertexArray(vao);
            glBindBuffer(GL_ARRAY_BUFFER, input);
            glEnableVertexAttribArray(0); glVertexAttribPointer(0, 4, GL_FLOAT, false, 0, 0);
            glBindBuffer(GL_TRANSFORM_FEEDBACK_BUFFER, output);
            long bytes = (long) vertices * 16;
            if (capacity < bytes) { glBufferData(GL_TRANSFORM_FEEDBACK_BUFFER, bytes, GL_STREAM_COPY); capacity = bytes; }
            glBindBufferBase(GL_TRANSFORM_FEEDBACK_BUFFER, 0, output);
            glUseProgram(program);
            glUniform4fv(glGetUniformLocation(program, "Factor"), factor);
            glUniform1i(glGetUniformLocation(program, "Opaque"), opaque ? 1 : 0);
            glEnable(GL_RASTERIZER_DISCARD);
            glBeginTransformFeedback(GL_POINTS);
            try { glDrawArrays(GL_POINTS, 0, vertices); } finally { glEndTransformFeedback(); }
            return output;
        } finally {
            if (!discard) glDisable(GL_RASTERIZER_DISCARD);
            if (previousIndexed != 0 && previousSize > 0)
                glBindBufferRange(GL_TRANSFORM_FEEDBACK_BUFFER, 0, previousIndexed, previousStart, previousSize);
            else glBindBufferBase(GL_TRANSFORM_FEEDBACK_BUFFER, 0, previousIndexed);
            glBindBuffer(GL_TRANSFORM_FEEDBACK_BUFFER, previousFeedback);
            glBindVertexArray(previousVao); glBindBuffer(GL_ARRAY_BUFFER, previousArray); glUseProgram(previousProgram);
        }
    }

    private boolean init() {
        if (program != 0) return true;
        int shader = glCreateShader(GL_VERTEX_SHADER);
        glShaderSource(shader, """
                #version 330 core
                layout(location=0) in vec4 InputColor;
                uniform vec4 Factor;
                uniform bool Opaque;
                out vec4 MaterialColor;
                void main(){
                    MaterialColor=InputColor*Factor;
                    if(Opaque) MaterialColor.a=1.0;
                    gl_Position=vec4(0,0,0,1);
                }
                """);
        glCompileShader(shader);
        if (glGetShaderi(shader, GL_COMPILE_STATUS) == GL_FALSE) {
            LogManager.getLogger().error("VRM Iris vertex color shader failed: {}", glGetShaderInfoLog(shader));
            glDeleteShader(shader); return false;
        }
        int candidate = glCreateProgram();
        glAttachShader(candidate, shader);
        glTransformFeedbackVaryings(candidate, new String[]{"MaterialColor"}, GL_INTERLEAVED_ATTRIBS);
        glLinkProgram(candidate); glDeleteShader(shader);
        if (glGetProgrami(candidate, GL_LINK_STATUS) == GL_FALSE) {
            LogManager.getLogger().error("VRM Iris vertex color program failed: {}", glGetProgramInfoLog(candidate));
            glDeleteProgram(candidate); return false;
        }
        program = candidate; vao = glGenVertexArrays(); output = glGenBuffers();
        return true;
    }

    long getVramUsage() { return capacity; }

    @Override public void close() {
        if (program != 0) glDeleteProgram(program);
        if (vao != 0) glDeleteVertexArrays(vao);
        if (output != 0) glDeleteBuffers(output);
        program = vao = output = 0; capacity = 0;
    }
}
