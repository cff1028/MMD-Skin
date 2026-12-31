package com.shiroha.mmdskin.ui.spatial.render;

import com.shiroha.mmdskin.ui.spatial.lumen.input.InputState;
import com.shiroha.mmdskin.ui.spatial.lumen.render.Canvas;
import com.shiroha.mmdskin.ui.spatial.lumen.ui.MenuApp;
import com.shiroha.mmdskin.ui.spatial.lumen.ui.SurfaceSpec;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.lwjgl.system.MemoryStack;

import java.nio.FloatBuffer;
import java.util.Objects;
import java.util.function.Consumer;

import static org.lwjgl.nanovg.NanoVG.*;
import static org.lwjgl.nanovg.NanoVGGL3.*;
import static org.lwjgl.opengl.GL33C.*;

/**
 * Update the menu once on its GL context thread. Both eyes can draw the same surface without advancing
 * menu state.
 */
public final class SpatialMenuCanvasTarget implements AutoCloseable {
    public static final int PIXEL_RATIO = 2;
    public static final int WIDTH = Canvas.WIDTH * PIXEL_RATIO;
    public static final int HEIGHT = Canvas.HEIGHT * PIXEL_RATIO;
    private long vg;
    private Canvas canvas;
    private int framebuffer, texture, depthStencil, program, vertexArray;
    private int projectionUniform, cropUniform, samplerUniform, previewSizeUniform, opacityUniform, backdropUniform;
    private int outgoingUniform, contentMixUniform, snapshotFramebuffer;
    private Snapshot outgoing = new Snapshot(), spare = new Snapshot();
    private static final Matrix4fc FULL_QUAD = new Matrix4f().scaling(2, 2, 1);
    private Thread contextThread;
    private boolean frameOpen, releaseItemIcons;

    /** The caller owns frame deduplication; input.endFrame() is not called here. */
    public void render(MenuApp app, InputState input, float deltaSeconds) {
        render(app, input, deltaSeconds, true);
    }

    public void render(MenuApp app, InputState input, float deltaSeconds, boolean pointerDot) {
        Objects.requireNonNull(app);
        Objects.requireNonNull(input);
        renderSurface(surface -> {
            float dt = Float.isFinite(deltaSeconds) ? Math.max(0, deltaSeconds) : 0;
            app.renderSurface(surface, input, dt);
            if (pointerDot && Float.isFinite(input.x) && Float.isFinite(input.y) && input.x >= 0 &&
                input.y >= 0 && input.x < Canvas.WIDTH && input.y < Canvas.HEIGHT) {
                surface.circle(input.x, input.y, input.down ? 4 : 5, 0xEFFFFFFF);
                surface.stroke(input.x - 5, input.y - 5, 10, 10, 5, 0x990B1828, 1);
            }
        });
    }

    public void renderSurface(Consumer<Canvas> painter) {
        Objects.requireNonNull(painter);
        checkThread();
        try (NanoVgGlState ignored = new NanoVgGlState()) {
            NanoVgGlState.prepare();
            initialize();
            glBindFramebuffer(GL_FRAMEBUFFER, framebuffer);
            glViewport(0, 0, WIDTH, HEIGHT);
            glStencilMask(0xff);
            glClearColor(0, 0, 0, 0);
            glClearStencil(0);
            glClear(GL_COLOR_BUFFER_BIT | GL_STENCIL_BUFFER_BIT);
            try {
                nvgBeginFrame(vg, Canvas.WIDTH, Canvas.HEIGHT, PIXEL_RATIO);
                frameOpen = true;
                painter.accept(canvas);
                nvgEndFrame(vg);
                frameOpen = false;
                canvas.finishFrame();
            } finally {
                if (frameOpen) nvgCancelFrame(vg);
                frameOpen=false;
                if(releaseItemIcons){clearSessionImages();releaseItemIcons=false;}
            }
        }
    }

    /** Release session images, retaining the panel and font atlas. */
    public void clearItemIcons() {
        if(canvas==null)return;
        checkThread();
        if(frameOpen){releaseItemIcons=true;return;}
        try(NanoVgGlState ignored=new NanoVgGlState()){clearSessionImages();}
    }

    private void clearSessionImages() {
        canvas.clearItemIcons();
        canvas.clearLayers();
        clearDesktopSnapshots();
    }

    /**
     * The host maps a centered unit quad through each eye's matrices. Picking and rendering both ignore
     * world occlusion.
     */
    public void draw(Matrix4fc mvp, SurfaceSpec spec) {
        composite(Objects.requireNonNull(mvp), spec, 1, false, null, 1);
    }

    /** Fade the wrist/detail panel and its placement preview over the existing VR eye image. */
    public void drawMenu(Matrix4fc mvp, SurfaceSpec spec, float opacity, Matrix4fc placementPreview) {
        composite(Objects.requireNonNull(mvp), spec, opacity, false, placementPreview, 1);
    }

    public void drawDesktopMenu(Matrix4fc mvp, SurfaceSpec spec, float opacity, float contentMix) {
        composite(Objects.requireNonNull(mvp), spec, opacity, true, null, contentMix);
    }

    /** A faint, antialiased placement plane; reuses the quad without another texture or FBO. */
    public void drawDistancePreview(Matrix4fc mvp, SurfaceSpec spec) {
        composite(null, spec, 1, false, Objects.requireNonNull(mvp), 1);
    }

    private void composite(Matrix4fc panel, SurfaceSpec spec, float opacity, boolean backdrop, Matrix4fc preview, float contentMix) {
        Objects.requireNonNull(spec);
        if (texture == 0 || opacity <= 0) return;
        checkThread();
        validateCrop(spec);
        if ((panel != null && !panel.isFinite()) || (preview != null && !preview.isFinite()))
            throw new IllegalArgumentException("Non-finite spatial menu transform");
        try (NanoVgGlState ignored = new NanoVgGlState(); MemoryStack stack = MemoryStack.stackPush()) {
            NanoVgGlState.prepare();
            glEnable(GL_BLEND);
            glBlendEquationSeparate(GL_FUNC_ADD, GL_FUNC_ADD);
            glBlendFuncSeparate(GL_ONE, GL_ONE_MINUS_SRC_ALPHA, GL_ONE, GL_ONE_MINUS_SRC_ALPHA);
            prepareQuad(spec, opacity);
            if (backdrop) {
                glUniform1i(backdropUniform, 1);
                glDrawArrays(GL_TRIANGLES, 0, 6);
            }
            glUniform1i(backdropUniform, 0);
            FloatBuffer matrix = stack.mallocFloat(16);
            if (preview != null) {
                glUniform2f(previewSizeUniform, spec.width(), spec.height());
                glUniformMatrix4fv(projectionUniform, false, preview.get(matrix));
                glDrawArrays(GL_TRIANGLES, 0, 6);
            }
            if (panel != null) {
                drawPanel(panel, matrix, contentMix);
            }
        }
    }

    private void prepareQuad(SurfaceSpec spec, float opacity) {
        glUseProgram(program);
        // Logical origin is top-left; texture origin is bottom-left.
        glUniform4f(cropUniform, spec.x() / Canvas.WIDTH, 1 - (spec.y() + spec.height()) / Canvas.HEIGHT,
                (spec.x() + spec.width()) / Canvas.WIDTH, 1 - spec.y() / Canvas.HEIGHT);
        glUniform1i(samplerUniform, 0);
        glUniform1i(outgoingUniform, 0);
        glUniform1f(contentMixUniform, 1);
        glUniform1f(opacityUniform, opacity);
        glUniform1i(backdropUniform, 0);
        glBindTexture(GL_TEXTURE_2D, texture);
        glBindVertexArray(vertexArray);
    }

    private void drawPanel(Matrix4fc panel, FloatBuffer matrix, float contentMix) {
        glUniform2f(previewSizeUniform, 0, 0);
        glUniformMatrix4fv(projectionUniform, false, panel.get(matrix));
        if (contentMix >= 1 || outgoing.texture == 0) {
            glDrawArrays(GL_TRIANGLES, 0, 6);
            return;
        }
        // NanoVG's state guard owns unit zero. Preserve the game's second sampler for this draw.
        glActiveTexture(GL_TEXTURE1);
        int boundTexture = glGetInteger(GL_TEXTURE_BINDING_2D), boundSampler = glGetInteger(GL_SAMPLER_BINDING);
        try {
            glBindTexture(GL_TEXTURE_2D, outgoing.texture);
            glBindSampler(1, 0);
            glUniform1i(outgoingUniform, 1);
            glUniform1f(contentMixUniform, contentMix);
            glDrawArrays(GL_TRIANGLES, 0, 6);
        } finally {
            glBindTexture(GL_TEXTURE_2D, boundTexture);
            glBindSampler(1, boundSampler);
            glActiveTexture(GL_TEXTURE0);
        }
    }

    /** Freeze exactly the presented contents, including a partial tab change or an earlier crossfade. */
    public void captureDesktopSurface(SurfaceSpec spec, float contentMix) {
        if (texture == 0 || (contentMix <= 0 && outgoing.texture != 0)) return;
        checkThread();
        validateCrop(spec);
        boolean mixed = contentMix < 1 && outgoing.texture != 0;
        Snapshot next = mixed ? spare : outgoing;
        int w = Math.max(Math.round(spec.width() * PIXEL_RATIO), mixed ? outgoing.width : 0);
        int h = Math.max(Math.round(spec.height() * PIXEL_RATIO), mixed ? outgoing.height : 0);
        try (NanoVgGlState ignored = new NanoVgGlState(); MemoryStack stack = MemoryStack.stackPush()) {
            NanoVgGlState.prepare();
            next.allocate(w, h);
            if (snapshotFramebuffer == 0) snapshotFramebuffer = glGenFramebuffers();
            glBindFramebuffer(GL_DRAW_FRAMEBUFFER, snapshotFramebuffer);
            glFramebufferTexture2D(GL_DRAW_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, next.texture, 0);
            if (glCheckFramebufferStatus(GL_DRAW_FRAMEBUFFER) != GL_FRAMEBUFFER_COMPLETE)
                throw new IllegalStateException("Incomplete desktop menu snapshot framebuffer");
            glViewport(0, 0, w, h);
            glDisable(GL_BLEND);
            prepareQuad(spec, 1);
            drawPanel(FULL_QUAD, stack.mallocFloat(16), contentMix);
            if (mixed) { spare = outgoing; outgoing = next; }
        }
    }

    private static final class Snapshot {
        int texture, width, height;
        void allocate(int w, int h) {
            if (texture != 0 && width == w && height == h) return;
            if (texture == 0) texture = glGenTextures();
            allocateTexture(texture, w, h);
            width = w;
            height = h;
        }
        void release() {
            if (texture != 0) glDeleteTextures(texture);
            texture = width = height = 0;
        }
    }

    private void clearDesktopSnapshots() {
        if (snapshotFramebuffer != 0) glDeleteFramebuffers(snapshotFramebuffer);
        snapshotFramebuffer = 0;
        outgoing.release();
        spare.release();
    }

    public int textureId() { return texture; }
    public int framebufferId() { return framebuffer; }

    private void checkThread() {
        if (contextThread != null && contextThread != Thread.currentThread())
            throw new IllegalStateException("Spatial menu GL resources used off their context thread");
    }

    private void initialize() {
        if (vg != 0) return;
        contextThread = Thread.currentThread();
        try {
            texture = glGenTextures();
            allocateTexture(texture, WIDTH, HEIGHT);
            depthStencil = glGenRenderbuffers();
            glBindRenderbuffer(GL_RENDERBUFFER, depthStencil);
            glRenderbufferStorage(GL_RENDERBUFFER, GL_DEPTH24_STENCIL8, WIDTH, HEIGHT);
            framebuffer = glGenFramebuffers();
            glBindFramebuffer(GL_FRAMEBUFFER, framebuffer);
            glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, texture, 0);
            glFramebufferRenderbuffer(GL_FRAMEBUFFER, GL_DEPTH_STENCIL_ATTACHMENT, GL_RENDERBUFFER, depthStencil);
            if (glCheckFramebufferStatus(GL_FRAMEBUFFER) != GL_FRAMEBUFFER_COMPLETE)
                throw new IllegalStateException("Spatial menu RGBA/stencil framebuffer is incomplete");
            program = createProgram();
            projectionUniform = glGetUniformLocation(program, "projection");
            cropUniform = glGetUniformLocation(program, "crop");
            samplerUniform = glGetUniformLocation(program, "panel");
            previewSizeUniform = glGetUniformLocation(program, "previewSize");
            opacityUniform = glGetUniformLocation(program, "visibility");
            backdropUniform = glGetUniformLocation(program, "backdrop");
            outgoingUniform = glGetUniformLocation(program, "outgoingPanel");
            contentMixUniform = glGetUniformLocation(program, "contentMix");
            vertexArray = glGenVertexArrays();
            // The launcher owns GL/GLES translation and dispatch. Keep NanoVG on that same provider.
            vg = nvgCreate(NVG_ANTIALIAS | NVG_STENCIL_STROKES);
            if (vg == 0) throw new IllegalStateException("Cannot create spatial menu NanoVG context");
            canvas = new Canvas(vg);
        } catch (RuntimeException | Error failure) {
            deleteResources();
            throw failure;
        }
    }

    private static void allocateTexture(int id, int width, int height) {
        glBindTexture(GL_TEXTURE_2D, id);
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, width, height, 0, GL_RGBA, GL_UNSIGNED_BYTE, 0L);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
    }

    private static void validateCrop(SurfaceSpec spec) {
        if (!Float.isFinite(spec.x()) || !Float.isFinite(spec.y()) ||
            !Float.isFinite(spec.width()) || !Float.isFinite(spec.height()) ||
            spec.x() < 0 || spec.y() < 0 || spec.width() <= 0 || spec.height() <= 0 ||
            spec.x() + spec.width() > Canvas.WIDTH || spec.y() + spec.height() > Canvas.HEIGHT)
            throw new IllegalArgumentException("Spatial menu crop is outside the logical canvas");
    }

    private static int createProgram() {
        int vertex = 0, fragment = 0, result = 0;
        try {
            vertex = compile(GL_VERTEX_SHADER, """
                #version 330 core
                const vec2 points[6] = vec2[6](vec2(0,0),vec2(1,0),vec2(1,1),
                    vec2(0,0),vec2(1,1),vec2(0,1));
                uniform mat4 projection;
                uniform vec4 crop;
                uniform bool backdrop;
                out vec2 uv;
                out vec2 quad;
                void main() {
                    vec2 p = points[gl_VertexID];
                    quad = p;
                    uv = mix(crop.xy, crop.zw, p);
                    gl_Position = backdrop ? vec4(p * 2.0 - 1.0, 0.0, 1.0)
                                           : projection * vec4(p - vec2(0.5), 0.0, 1.0);
                }
                """);
            fragment = compile(GL_FRAGMENT_SHADER, """
                #version 330 core
                uniform sampler2D panel;
                uniform sampler2D outgoingPanel;
                uniform float contentMix;
                uniform vec2 previewSize;
                uniform float visibility;
                uniform bool backdrop;
                in vec2 uv;
                in vec2 quad;
                out vec4 color;
                void main() {
                    if (backdrop) {
                        // Half the previous 160/255 tint. The blend function expects premultiplied RGB.
                        color = vec4(vec3(16, 21, 32) / 255.0, 1.0) * ((80.0 / 255.0) * visibility);
                        return;
                    }
                    if (previewSize.x <= 0.0) {
                        vec4 current = texture(panel, uv);
                        if (contentMix < 1.0) current = mix(texture(outgoingPanel, quad), current, contentMix);
                        color = current * visibility;
                        return;
                    }
                    vec2 q = abs((quad - 0.5) * previewSize) - previewSize * 0.5 + 24.0;
                    float edge = length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - 24.0;
                    float aa = max(fwidth(edge), 0.75);
                    float inside = 1.0 - smoothstep(-aa, aa, edge);
                    float border = 1.0 - smoothstep(1.5 - aa, 1.5 + aa, abs(edge));
                    float opacity = mix(0.10, 0.50, border) * inside * visibility;
                    color = vec4(vec3(0.52, 0.76, 1.0) * opacity, opacity);
                }
                """);
            result = glCreateProgram();
            glAttachShader(result, vertex);
            glAttachShader(result, fragment);
            glLinkProgram(result);
            if (glGetProgrami(result, GL_LINK_STATUS) == GL_FALSE)
                throw new IllegalStateException("Spatial menu shader link: " + glGetProgramInfoLog(result));
            return result;
        } catch (RuntimeException | Error failure) {
            if (result != 0) glDeleteProgram(result);
            throw failure;
        } finally {
            if (vertex != 0) glDeleteShader(vertex);
            if (fragment != 0) glDeleteShader(fragment);
        }
    }

    private static int compile(int type, String source) {
        int shader = glCreateShader(type);
        glShaderSource(shader, source);
        glCompileShader(shader);
        if (glGetShaderi(shader, GL_COMPILE_STATUS) == GL_FALSE) {
            String error = glGetShaderInfoLog(shader);
            glDeleteShader(shader);
            throw new IllegalStateException("Spatial menu shader compile: " + error);
        }
        return shader;
    }

    /** May be initialized again after resource reload, on the same or a new context thread. */
    @Override public void close() {
        if (contextThread == null) return;
        checkThread();
        try (NanoVgGlState ignored = new NanoVgGlState()) { deleteResources(); }
    }

    private void deleteResources() {
        clearDesktopSnapshots();
        if (canvas != null) canvas.clearLayers();
        if (vg != 0) nvgDelete(vg);
        if (vertexArray != 0) glDeleteVertexArrays(vertexArray);
        if (program != 0) glDeleteProgram(program);
        if (framebuffer != 0) glDeleteFramebuffers(framebuffer);
        if (depthStencil != 0) glDeleteRenderbuffers(depthStencil);
        if (texture != 0) glDeleteTextures(texture);
        vg = 0;
        canvas = null;
        vertexArray = program = framebuffer = depthStencil = texture = 0;
        contextThread = null;
    }
}
