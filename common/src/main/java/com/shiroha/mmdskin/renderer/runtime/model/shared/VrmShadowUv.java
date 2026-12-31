package com.shiroha.mmdskin.renderer.runtime.model.shared;

import org.apache.logging.log4j.LogManager;
import static org.lwjgl.opengl.GL33C.*;

final class VrmShadowUv implements AutoCloseable {
    private int program, vao, output;
    private long capacity;
    private boolean warnedMaskedAnimation;

    int prepare(VrmMaterial material, int uv0, int uv1, int vertices, float time, boolean features) {
        var uv = material.textures[0];
        int input = uv.texCoord == 1 ? uv1 : uv0;
        boolean animate = features && material.kind.equals("mtoon")
                && (material.uvRotation != 0 || material.uvScroll[0] != 0 || material.uvScroll[1] != 0);
        if (animate && !material.textures[8].path.isBlank()) {
            // A pack-owned fragment shader cannot evaluate our per-pixel animation mask.
            // Keep the static authored mapping for its shadow, without CPU/GPU readback.
            if (!warnedMaskedAnimation) {
                warnedMaskedAnimation = true;
                LogManager.getLogger().warn("Iris native geometry uses static UVs for VRM masked UV animation; the final material retains its full animation");
            }
            animate = false;
        }
        if (!animate && uv.rotation == 0 && uv.offset[0] == 0 && uv.offset[1] == 0
                && uv.scale[0] == 1 && uv.scale[1] == 1) return input;
        if (vertices <= 0 || !init()) return 0;
        int priorProgram = glGetInteger(GL_CURRENT_PROGRAM), priorVao = glGetInteger(GL_VERTEX_ARRAY_BINDING);
        int priorArray = glGetInteger(GL_ARRAY_BUFFER_BINDING), priorFeedback = glGetInteger(GL_TRANSFORM_FEEDBACK_BUFFER_BINDING);
        int priorIndexed = glGetIntegeri(GL_TRANSFORM_FEEDBACK_BUFFER_BINDING, 0);
        long priorStart = glGetInteger64i(GL_TRANSFORM_FEEDBACK_BUFFER_START, 0);
        long priorSize = glGetInteger64i(GL_TRANSFORM_FEEDBACK_BUFFER_SIZE, 0);
        boolean discard = glIsEnabled(GL_RASTERIZER_DISCARD);
        try {
            glBindVertexArray(vao);
            glBindBuffer(GL_ARRAY_BUFFER, input);
            glEnableVertexAttribArray(0);
            glVertexAttribPointer(0, 2, GL_FLOAT, false, 0, 0);
            glBindBuffer(GL_TRANSFORM_FEEDBACK_BUFFER, output);
            long bytes = (long) vertices * 8;
            if (capacity < bytes) { glBufferData(GL_TRANSFORM_FEEDBACK_BUFFER, bytes, GL_STREAM_COPY); capacity = bytes; }
            glBindBufferBase(GL_TRANSFORM_FEEDBACK_BUFFER, 0, output);
            glUseProgram(program);
            glUniform4f(glGetUniformLocation(program, "Transform"), uv.offset[0], uv.offset[1], uv.scale[0], uv.scale[1]);
            glUniform1f(glGetUniformLocation(program, "Angle"), uv.rotation);
            glUniform3f(glGetUniformLocation(program, "Animation"), animate ? material.uvScroll[0] * time : 0,
                    animate ? material.uvScroll[1] * time : 0, animate ? -material.uvRotation * time : 0);
            glEnable(GL_RASTERIZER_DISCARD);
            glBeginTransformFeedback(GL_POINTS);
            try { glDrawArrays(GL_POINTS, 0, vertices); } finally { glEndTransformFeedback(); }
            return output;
        } finally {
            if (!discard) glDisable(GL_RASTERIZER_DISCARD);
            if (priorIndexed != 0 && priorSize > 0) glBindBufferRange(GL_TRANSFORM_FEEDBACK_BUFFER, 0, priorIndexed, priorStart, priorSize);
            else glBindBufferBase(GL_TRANSFORM_FEEDBACK_BUFFER, 0, priorIndexed);
            glBindBuffer(GL_TRANSFORM_FEEDBACK_BUFFER, priorFeedback);
            glBindVertexArray(priorVao); glBindBuffer(GL_ARRAY_BUFFER, priorArray); glUseProgram(priorProgram);
        }
    }

    private boolean init() {
        if (program != 0) return true;
        int vertex = glCreateShader(GL_VERTEX_SHADER);
        glShaderSource(vertex, """
                #version 330 core
                layout(location=0) in vec2 InputUv;
                out vec2 ShadowUv;
                uniform vec4 Transform;
                uniform float Angle;
                uniform vec3 Animation;
                vec2 rotateUv(vec2 uv,float a){float s=sin(a),c=cos(a);return vec2(c*uv.x-s*uv.y,s*uv.x+c*uv.y);}
                void main(){
                    vec2 uv=vec2(InputUv.x,1.0-InputUv.y);
                    uv=rotateUv(uv-.5,Animation.z)+.5+Animation.xy;
                    uv=Transform.xy+rotateUv(uv*Transform.zw,Angle);
                    ShadowUv=vec2(uv.x,1.0-uv.y);
                    gl_Position=vec4(0,0,0,1);
                }
                """);
        glCompileShader(vertex);
        if (glGetShaderi(vertex, GL_COMPILE_STATUS) == GL_FALSE) {
            LogManager.getLogger().error("VRM shadow UV shader failed: {}", glGetShaderInfoLog(vertex));
            glDeleteShader(vertex); return false;
        }
        int candidate = glCreateProgram();
        glAttachShader(candidate, vertex);
        glTransformFeedbackVaryings(candidate, new String[]{"ShadowUv"}, GL_INTERLEAVED_ATTRIBS);
        glLinkProgram(candidate); glDeleteShader(vertex);
        if (glGetProgrami(candidate, GL_LINK_STATUS) == GL_FALSE) {
            LogManager.getLogger().error("VRM shadow UV program failed: {}", glGetProgramInfoLog(candidate));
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
