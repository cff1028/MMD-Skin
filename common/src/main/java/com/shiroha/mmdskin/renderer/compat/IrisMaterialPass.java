package com.shiroha.mmdskin.renderer.compat;

import com.shiroha.mmdskin.compat.vr.mirror.VrMirrorScenePass;
import com.shiroha.mmdskin.compat.vr.mirror.IrisMirrorSceneCompat;
import com.shiroha.mmdskin.config.ConfigManager;
import com.shiroha.mmdskin.renderer.performance.RenderPerformanceProfiler;
import com.shiroha.mmdskin.renderer.runtime.model.shared.VrmGlState;
import net.minecraft.client.Minecraft;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.joml.Matrix4f;
import org.joml.Vector3f;

import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import static org.lwjgl.opengl.GL33C.*;

/** Per-eye authored draws, shared by the opaque scene and late-submission fallback. */
public final class IrisMaterialPass {
    private static final Logger LOGGER = LogManager.getLogger();
    private static final Queue QUEUE = new Queue();
    private static boolean reportedDrawFailure;
    private static IrisSceneColor pendingComposite;
    private static boolean experimentalLighting;
    enum Pass { DIRECT, REFERENCE, COVERED, UNMEASURED, DISPLAY_REFERENCE, VISIBLE }
    private static Pass currentPass = Pass.DIRECT;
    private static int colorSpace = IrisSceneLayout.DISPLAY;
    static final int SCENE_TEXTURE_UNIT = 11; // VRM material textures occupy slots 0 through 10.
    static final int FRONT_DEPTH_TEXTURE_UNIT = 12;
    static final int OPAQUE_DEPTH_TEXTURE_UNIT = 13;
    static final int BASE_TEXTURE_UNIT = 14;
    private static List<Entry> nativeEntries = List.of();
    private static float jitterX, jitterY;
    private static final Vector3f viewLight = new Vector3f();

    private IrisMaterialPass() {}

    public static void beginWorld() {
        if (skipWorld()) return;
        // Also discards geometry left by an aborted previous eye/world render.
        pendingComposite = null;
        nativeEntries = List.of();
        viewLight.zero();
        boolean active = IrisCompat.isIrisShaderActive();
        experimentalLighting = active && ConfigManager.isExperimentalAvatarLightingEnabled();
        QUEUE.begin(active);
    }

    public static boolean isCollecting() {
        return QUEUE.collecting && !skipWorld();
    }

    public static boolean usesExperimentalLighting() {
        return experimentalLighting && isCollecting();
    }

    private static boolean skipWorld() {
        return (VrMirrorScenePass.isRendering() && !IrisMirrorSceneCompat.isShaded()) || IrisCompat.isRenderingShadows();
    }

    /** Capture geometry and materials before submission. Deferred draws must reuse the solved pose. */
    public static void submit(float viewZ, Runnable draw) {
        if (!isCollecting()) throw new IllegalStateException("No Iris material collection is active");
        QUEUE.submit(viewZ, draw);
    }

    /**
     * Both depth layers are ready after translucency. Some packs defer opaque lighting until
     * composition.
     */
    public static void beforeComposites(IrisSceneColor scene) {
        if (!isCollecting() || QUEUE.entries.isEmpty()) return;
        if (experimentalLighting) scene.readLightDirection(viewLight);
        if (!scene.hasOpaqueColor()) return;
        if (scene.awaitsComposite()) pendingComposite = scene;
        else drawOpaqueScene(scene);
    }

    public static void afterCompositeQuad(Object renderer) {
        var scene = pendingComposite;
        if (scene == null || !isCollecting() || !scene.isLightingOutput(renderer)) return;
        pendingComposite = null;
        drawOpaqueScene(scene);
    }

    private static void drawOpaqueScene(IrisSceneColor scene) {
        try (VrmGlState ignored = new VrmGlState(BASE_TEXTURE_UNIT + 1)) {
            if (!scene.bindOpaque()) return;
            jitterX = scene.jitterX();
            jitterY = scene.jitterY();
            try {
                nativeEntries = QUEUE.takeCovered();
                drawCovered(scene, nativeEntries, scene.layout());
            } finally {
                jitterX = jitterY = 0;
            }
        }
    }

    public static void finishWorld() { finishIrisWorld(null); }

    /** The resolved entity color includes the pack's lighting, shadows, exposure and tone mapping. */
    public static void finishIrisWorld(IrisSceneColor scene) {
        if (skipWorld()) return;
        pendingComposite = null;
        List<Entry> measuredInScene = nativeEntries;
        nativeEntries = List.of();
        List<Entry> covered = scene == null ? List.of() : QUEUE.takeCovered();
        boolean useLayers = scene != null && (!covered.isEmpty() || !measuredInScene.isEmpty());
        List<Entry> entries = QUEUE.finish();
        if (entries.isEmpty()) return;
        var target = Minecraft.getInstance().getMainRenderTarget();
        try (VrmGlState state = useLayers ? new VrmGlState(BASE_TEXTURE_UNIT + 1) : new VrmGlState()) {
            int fallbackDepth = experimentalLighting ? target.getDepthTextureId() : 0;
            boolean resolved = useLayers && scene.bindResolved(target.getColorTextureId(), fallbackDepth,
                    target.viewWidth, target.viewHeight);
            if (resolved) {
                if (experimentalLighting && viewLight.lengthSquared() == 0) scene.readLightDirection(viewLight);
                if (!measuredInScene.isEmpty()) {
                    // Pure BLEND, black bases and silhouettes can provide no radiometric reference.
                    // Only those fragments are completed in the resolved, display-referred image.
                    scene.beginCoveredMaterials();
                    draw(measuredInScene, IrisSceneLayout.RESOLVED, Pass.UNMEASURED, scene.srgbTexture());
                }
                if (experimentalLighting) {
                    // Share the finished image's lighting reference between visible and covered materials.
                    scene.beginBaseReference();
                    draw(entries, IrisSceneLayout.RESOLVED, Pass.DISPLAY_REFERENCE, scene.srgbTexture());
                    scene.beginCoveredMaterials();
                    if (!covered.isEmpty()) draw(covered, IrisSceneLayout.RESOLVED, Pass.COVERED, scene.srgbTexture());
                    scene.endDepthSampling();
                } else if (!covered.isEmpty()) {
                    drawCovered(scene, covered, IrisSceneLayout.RESOLVED);
                }
                if (state.framebufferSrgb()) glEnable(GL_FRAMEBUFFER_SRGB); else glDisable(GL_FRAMEBUFFER_SRGB);
            }
            glBindFramebuffer(GL_DRAW_FRAMEBUFFER, target.frameBufferId);
            glDrawBuffer(GL_COLOR_ATTACHMENT0);
            glViewport(0, 0, target.viewWidth, target.viewHeight);
            if (resolved && experimentalLighting) {
                draw(entries, IrisSceneLayout.RESOLVED, Pass.VISIBLE, scene.srgbTexture() && state.framebufferSrgb());
            } else {
                draw(entries, null);
            }
        }
    }

    private static void drawCovered(IrisSceneColor scene, List<Entry> entries, IrisSceneLayout layout) {
        scene.beginBaseReference();
        draw(entries, layout, Pass.REFERENCE, scene.srgbTexture());
        scene.beginCoveredMaterials();
        draw(entries, layout, Pass.COVERED, scene.srgbTexture());
    }

    public static boolean isBaseReference() { return currentPass == Pass.REFERENCE || currentPass == Pass.DISPLAY_REFERENCE; }
    public static boolean writesAlpha() { return isBaseReference() || writesSurfaceData(); }

    /**
     * Preserve alpha metadata and exact depth. Packs compare opaque and translucent depth to identify
     * water and glass.
     */
    public static boolean writesSurfaceData() { return currentPass == Pass.DIRECT || currentPass == Pass.VISIBLE; }

    public static FloatBuffer projection(Matrix4f projection, FloatBuffer destination) {
        if (jitterX == 0 && jitterY == 0) return projection.get(destination);
        return new Matrix4f(projection).translateLocal(jitterX, jitterY, 0).get(destination);
    }

    public static final class ShaderUniforms {
        private final int pass;
        private final int lightDirection;
        private final int mirrorPlane;

        public ShaderUniforms(int program) {
            pass = glGetUniformLocation(program, "IrisMaterialPass");
            lightDirection = glGetUniformLocation(program, "IrisViewLight");
            mirrorPlane = glGetUniformLocation(program, "MmdskinMirrorPlane");
            int previous = glGetInteger(GL_CURRENT_PROGRAM);
            glUseProgram(program);
            try {
                glUniform1i(glGetUniformLocation(program, "IrisNativeColor"), SCENE_TEXTURE_UNIT);
                glUniform1i(glGetUniformLocation(program, "IrisFrontDepth"), FRONT_DEPTH_TEXTURE_UNIT);
                glUniform1i(glGetUniformLocation(program, "IrisOpaqueDepth"), OPAQUE_DEPTH_TEXTURE_UNIT);
                glUniform1i(glGetUniformLocation(program, "IrisBaseReference"), BASE_TEXTURE_UNIT);
            } finally {
                glUseProgram(previous);
            }
        }

        public void apply() {
            com.shiroha.mmdskin.compat.vr.mirror.IrisMirrorClip.applyMaterial(mirrorPlane);
            glUniform2i(pass, currentPass.ordinal(), colorSpace);
            if (currentPass == Pass.DIRECT) glUniform3f(lightDirection, 0, 0, 0);
            else glUniform3f(lightDirection, viewLight.x, viewLight.y, viewLight.z);
        }
    }

    static void draw(List<Entry> entries, IrisSceneLayout scene) {
        draw(entries, scene, scene == null ? Pass.DIRECT : Pass.COVERED, false);
    }

    static void draw(List<Entry> entries, IrisSceneLayout scene, Pass pass, boolean srgbTexture) {
        glDisable(GL_SCISSOR_TEST);
        configureSurfaceDepth();
        currentPass = pass;
        colorSpace = scene == null ? IrisSceneLayout.DISPLAY : scene.encoding();
        if (srgbTexture && colorSpace == IrisSceneLayout.DISPLAY) colorSpace = IrisSceneLayout.LINEAR_DISPLAY;
        glColorMask(true, true, true, writesAlpha());
        try {
            for (Entry entry : entries) {
                long drawTimer = RenderPerformanceProfiler.get().startTimer();
                try {
                    entry.draw.run();
                } catch (RuntimeException exception) {
                    if (!reportedDrawFailure) {
                        reportedDrawFailure = true;
                        LOGGER.error("[Iris] Deferred material draw failed", exception);
                    }
                } finally {
                    RenderPerformanceProfiler.get().endTimer(RenderPerformanceProfiler.SECTION_DRAW, drawTimer);
                }
            }
        } finally {
            currentPass = Pass.DIRECT;
            colorSpace = IrisSceneLayout.DISPLAY;
        }
    }

    static void configureSurfaceDepth() {
        glDepthFunc(GL_LEQUAL);
        // Packs may jitter their geometry for TAA while their final image is resolved.
        // A one-pixel slope bias lets the unjittered authored surface replace its own
        // base depth without disabling occlusion by water, glass or solid world geometry.
        glEnable(GL_POLYGON_OFFSET_FILL);
        glPolygonOffset(-1.0f, -1.0f);
    }

    record Entry(float viewZ, Runnable draw) {}

    static final class Queue {
        private boolean collecting;
        private int coveredCount;
        private final List<Entry> entries = new ArrayList<>();

        void begin(boolean active) {
            entries.clear();
            coveredCount = 0;
            collecting = active;
        }

        void submit(float viewZ, Runnable draw) {
            if (!collecting) throw new IllegalStateException("Material pass has already finished");
            entries.add(new Entry(Float.isFinite(viewZ) ? viewZ : 0, draw));
        }

        List<Entry> finish() {
            collecting = false;
            return drain();
        }

        List<Entry> drain() {
            var result = sortedFrom(0);
            entries.clear();
            coveredCount = 0;
            return result;
        }

        List<Entry> takeCovered() {
            var result = sortedFrom(coveredCount);
            coveredCount = entries.size();
            return result;
        }

        private List<Entry> sortedFrom(int start) {
            if (start == entries.size()) return List.of();
            List<Entry> result = new ArrayList<>(entries.subList(start, entries.size()));
            // Farther instances first; each renderer retains its own authored material queue.
            result.sort(Comparator.comparingDouble(Entry::viewZ));
            return result;
        }
    }
}
