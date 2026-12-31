package com.shiroha.mmdskin.renderer.compat;

import com.shiroha.mmdskin.compat.vr.mirror.VrMirrorScenePass;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class IrisMaterialPassTest {
    private final Map<Field, Object> previous = new LinkedHashMap<>();
    private static boolean shaderActive, shadowActive;

    public static boolean packActive() { return shaderActive; }
    public static boolean shadowsActive() { return shadowActive; }

    @BeforeEach void simulatedIris() throws ReflectiveOperationException {
        shaderActive = true;
        shadowActive = false;
        replace(IrisCompat.class, "irisPresent", true);
        replace(IrisCompat.class, "irisApiInstance", null);
        replace(IrisCompat.class, "isShaderPackInUseMethod", getClass().getMethod("packActive"));
        replace(IrisCompat.class, "shadowStateDetected", true);
        replace(IrisCompat.class, "areShadowsBeingRenderedMethod", getClass().getMethod("shadowsActive"));
        replace(VrMirrorScenePass.class, "rendering", false);
        IrisMaterialPassTestAccess.discard();
    }

    @AfterEach void restoreRuntime() throws IllegalAccessException {
        IrisMaterialPassTestAccess.discard();
        for (var entry : previous.entrySet()) entry.getKey().set(null, entry.getValue());
    }

    @Test void finishingTwiceCannotReplayCommandsAndRequiresANewBegin() {
        IrisMaterialPass.Queue queue = new IrisMaterialPass.Queue();
        AtomicInteger draws = new AtomicInteger();
        queue.begin(true);
        queue.submit(-2, draws::incrementAndGet);
        var commands = queue.finish();
        assertEquals(1, commands.size());
        commands.forEach(entry -> entry.draw().run());
        assertTrue(queue.finish().isEmpty());
        assertEquals(1, draws.get());
        assertThrows(IllegalStateException.class, () -> queue.submit(0, () -> {}));
        queue.begin(true);
        queue.submit(-1, draws::incrementAndGet);
        queue.finish().forEach(entry -> entry.draw().run());
        assertEquals(2, draws.get());
    }

    @Test void aNewEyeDiscardsCommandsLeftByAnAbortedWorld() {
        AtomicInteger abandoned = new AtomicInteger(), current = new AtomicInteger();
        IrisMaterialPass.beginWorld();
        IrisMaterialPass.submit(-4, abandoned::incrementAndGet);
        IrisMaterialPass.beginWorld();
        IrisMaterialPass.submit(-2, current::incrementAndGet);
        IrisMaterialPassTestAccess.flush();
        assertEquals(0, abandoned.get());
        assertEquals(1, current.get());
        assertFalse(IrisMaterialPass.isCollecting());
        // LevelRenderer's fallback may run after the final-stage hook already drained the queue.
        assertDoesNotThrow(IrisMaterialPass::finishWorld);
    }

    @Test void disablingShadersBetweenFramesDropsPendingGeometry() {
        AtomicInteger draws = new AtomicInteger();
        IrisMaterialPass.beginWorld();
        IrisMaterialPass.submit(-1, draws::incrementAndGet);
        shaderActive = false;
        IrisMaterialPass.beginWorld();
        assertFalse(IrisMaterialPass.isCollecting());
        assertThrows(IllegalStateException.class, () -> IrisMaterialPass.submit(-1, () -> {}));
        IrisMaterialPassTestAccess.flush();
        assertEquals(0, draws.get());
    }

    @Test void farInstancesDrawFirstAndEqualDepthPreservesSubmissionOrder() {
        IrisMaterialPass.Queue queue = new IrisMaterialPass.Queue();
        List<String> draws = new ArrayList<>();
        queue.begin(true);
        queue.submit(-2, () -> draws.add("near"));
        queue.submit(-8, () -> draws.add("far-first"));
        queue.submit(-4, () -> draws.add("middle"));
        queue.submit(-8, () -> draws.add("far-second"));
        queue.finish().forEach(entry -> entry.draw().run());
        assertEquals(List.of("far-first", "far-second", "middle", "near"), draws);
    }

    @Test void drawingBeforeGlassLeavesOnlySubsequentSubmissionsForTheFinalFallback() {
        var queue = new IrisMaterialPass.Queue();
        var draws = new ArrayList<String>();
        queue.begin(true);
        queue.submit(-2, () -> draws.add("near"));
        queue.submit(-3, () -> draws.add("far"));
        queue.drain().forEach(entry -> entry.draw().run());
        assertEquals(List.of("far", "near"), draws);
        assertTrue(queue.drain().isEmpty());
        queue.submit(-1, () -> draws.add("late"));
        queue.finish().forEach(entry -> entry.draw().run());
        assertEquals(List.of("far", "near", "late"), draws);
        assertTrue(queue.finish().isEmpty());
    }

    @Test void sceneLayoutFollowsTheProgramsColorReadAndItsEncoding() {
        var display = IrisSceneLayout.RESOLVED;
        assertEquals(display, IrisSceneLayout.identify(6, "", "", "", ""));
        String solid = "vec4 solidColor = texelFetch( colortex5, pixel, 0); backColor = solidColor.rgb;";
        assertEquals(new IrisSceneLayout(5, false, IrisSceneLayout.LINEAR, false), IrisSceneLayout.identify(6, solid, "", "", ""));
        String encode = "return pow(c, vec3(0.25)); finalComposite = LinearToCurve(finalComposite);";
        String decode = "finalComposite = CurveToLinear(texelFetch(colortex2, p, 0).rgb) * 4096.0;";
        assertEquals(new IrisSceneLayout(2, true, IrisSceneLayout.FOURTH_ROOT, false), IrisSceneLayout.identify(6, encode, decode, "", ""));
        assertEquals(display, IrisSceneLayout.identify(6, encode, "", "", ""));
        assertEquals(display, IrisSceneLayout.identify(6, "", decode, "", ""));
        assertEquals(new IrisSceneLayout(6, false, IrisSceneLayout.REC2020, false),
                IrisSceneLayout.identify(6, "", "", "out vec3 scene_color; vec3 rgb = gbuffer_data_0 * rec709_to_rec2020;", ""));
    }

    @Test void nonFiniteSortKeysCannotDestabilizeTheDepthOrder() {
        IrisMaterialPass.Queue queue = new IrisMaterialPass.Queue();
        queue.begin(true);
        for (float depth : new float[]{Float.NaN, -2, Float.NEGATIVE_INFINITY, Float.POSITIVE_INFINITY})
            queue.submit(depth, () -> {});
        assertEquals(List.of(-2f, 0f, 0f, 0f), queue.finish().stream().map(IrisMaterialPass.Entry::viewZ).toList());
    }

    @Test void aDifferentExposureProgramNeedsNoPackSpecificParameters() {
        String source = "solidColor = texelFetch(colortex8, uv, 0); backColor = solidColor.rgb;";
        assertEquals(new IrisSceneLayout(8, false, IrisSceneLayout.LINEAR, false),
                IrisSceneLayout.identify(0, source, "", "", ""));
        assertTrue(IrisSceneLayout.identify(0, source, "", "", "solidColor = temporalAntiAliasing(").jittered());
        assertSame(IrisSceneLayout.RESOLVED, IrisSceneLayout.identify(7, "unrelated shader", "", "", ""));
    }

    @Test void refractedAndVisibleDrawsShareTheSameSnapshotAndFinishOnlyOnce() {
        var queue = new IrisMaterialPass.Queue();
        var draws = new ArrayList<String>();
        queue.begin(true);
        queue.submit(-2, () -> draws.add("near"));
        queue.submit(-8, () -> draws.add("far"));
        queue.takeCovered().forEach(entry -> entry.draw().run());
        queue.submit(-1, () -> draws.add("late"));
        queue.takeCovered().forEach(entry -> entry.draw().run());
        assertTrue(queue.takeCovered().isEmpty());
        queue.finish().forEach(entry -> entry.draw().run());
        assertEquals(List.of("far", "near", "late", "far", "near", "late"), draws);
        assertTrue(queue.finish().isEmpty());
    }

    @Test void shadowPassCannotCollectDrainOrResetTheMainEyeQueue() {
        AtomicInteger draws = new AtomicInteger();
        IrisMaterialPass.beginWorld();
        IrisMaterialPass.submit(-2, draws::incrementAndGet);
        shadowActive = true;
        assertFalse(IrisMaterialPass.isCollecting());
        IrisMaterialPass.beginWorld();
        assertDoesNotThrow(IrisMaterialPass::finishWorld);
        assertThrows(IllegalStateException.class, () -> IrisMaterialPass.submit(-8, () -> fail("shadow draw")));
        shadowActive = false;
        assertTrue(IrisMaterialPass.isCollecting());
        IrisMaterialPassTestAccess.flush();
        assertEquals(1, draws.get());
    }

    @Test void mirrorPassCannotCollectDrainOrResetTheMainEyeQueue() throws ReflectiveOperationException {
        AtomicInteger draws = new AtomicInteger();
        IrisMaterialPass.beginWorld();
        IrisMaterialPass.submit(-2, draws::incrementAndGet);
        setMirror(true);
        assertFalse(IrisMaterialPass.isCollecting());
        IrisMaterialPass.beginWorld();
        assertDoesNotThrow(IrisMaterialPass::finishWorld);
        assertThrows(IllegalStateException.class, () -> IrisMaterialPass.submit(-8, () -> fail("mirror draw")));
        setMirror(false);
        assertTrue(IrisMaterialPass.isCollecting());
        IrisMaterialPassTestAccess.flush();
        assertEquals(1, draws.get());
    }

    @Test void anInactiveQueueRejectsCommandsAndFinishIsHarmless() {
        IrisMaterialPass.Queue queue = new IrisMaterialPass.Queue();
        queue.begin(false);
        assertThrows(IllegalStateException.class, () -> queue.submit(-1, () -> {}));
        assertTrue(queue.finish().isEmpty());
        assertTrue(queue.finish().isEmpty());
    }

    private void replace(Class<?> owner, String name, Object value) throws ReflectiveOperationException {
        Field field = owner.getDeclaredField(name);
        field.setAccessible(true);
        previous.put(field, field.get(null));
        field.set(null, value);
    }

    private static void setMirror(boolean active) throws ReflectiveOperationException {
        Field field = VrMirrorScenePass.class.getDeclaredField("rendering");
        field.setAccessible(true);
        field.setBoolean(null, active);
    }
}
