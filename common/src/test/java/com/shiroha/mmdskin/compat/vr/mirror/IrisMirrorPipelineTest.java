package com.shiroha.mmdskin.compat.vr.mirror;

import org.junit.jupiter.api.Test;

import java.util.OptionalInt;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class IrisMirrorPipelineTest {
    public enum Phase { NONE, ENTITIES }
    public enum Clouds { DEFAULT, OFF }
    public enum Particles { MIXED, BEFORE }
    public interface Pipeline {
        void beginLevelRendering();
        void renderShadows(Object level, Object camera);
        void beginHand();
        void beginTranslucents();
        void finalizeLevelRendering();
        void finalizeGameRendering();
        void destroy();
        void setPhase(Phase phase);
        Phase getPhase();
        Clouds getCloudSetting();
        Particles getParticleRenderingSettings();
        Object getSodiumPrograms();
        Object getFrameUpdateNotifier();
        OptionalInt getForcedShadowRenderDistanceChunksForDisplay();
        boolean shouldDisableFrustumCulling();
        boolean shouldRenderSun();
        boolean allowConcurrentCompute();
        void futureUnsupportedOperation();
    }

    @Test void auxiliarySceneBindsItsTargetWithoutExecutingPackPasses() {
        AtomicInteger binds = new AtomicInteger();
        Object notifier = new Object();
        Pipeline pipeline = (Pipeline) IrisMirrorSceneCompat.createPipeline(Pipeline.class, binds::incrementAndGet, notifier);
        pipeline.beginLevelRendering();
        pipeline.renderShadows(new Object(), new Object());
        pipeline.beginHand(); pipeline.beginTranslucents();
        pipeline.finalizeLevelRendering(); pipeline.finalizeGameRendering(); pipeline.destroy();
        assertEquals(1, binds.get());
        assertSame(notifier, pipeline.getFrameUpdateNotifier());
        assertNull(pipeline.getSodiumPrograms());
        assertFalse(pipeline.allowConcurrentCompute());
        assertTrue(pipeline.getForcedShadowRenderDistanceChunksForDisplay().isEmpty());
    }

    @Test void isolatedSceneUsesNormalCullingAndVisibleWorldLayers() {
        Pipeline pipeline = (Pipeline) IrisMirrorSceneCompat.createPipeline(Pipeline.class, () -> {}, new Object());
        pipeline.setPhase(Phase.ENTITIES);
        assertEquals(Phase.NONE, pipeline.getPhase());
        assertEquals(Clouds.DEFAULT, pipeline.getCloudSetting());
        assertEquals(Particles.MIXED, pipeline.getParticleRenderingSettings());
        assertFalse(pipeline.shouldDisableFrustumCulling());
        assertTrue(pipeline.shouldRenderSun());
    }

    @Test void unknownPipelineContractsFailInsteadOfSilentlyReturningWrongDefaults() {
        Pipeline pipeline = (Pipeline) IrisMirrorSceneCompat.createPipeline(Pipeline.class, () -> {}, new Object());
        assertThrows(UnsupportedOperationException.class, pipeline::futureUnsupportedOperation);
        assertEquals(pipeline, pipeline);
        assertNotEquals(new Object(), pipeline);
    }

    @Test void cropOnlyFinalColorOutputEvenWhenItSamplesDistantTexels() {
        assertTrue(IrisMirrorFinalPass.colorOnly("#version 330\nvoid main(){ frag = texture(scene, uv + distortion); }"));
        assertTrue(IrisMirrorFinalPass.colorOnly("#extension GL_ARB_shader_texture_lod : enable\n// color buffer\nvoid main(){}"));
        for (String source : new String[]{"imageStore(outputImage,p,c);", "atomicCounterIncrement(c);",
                "buffer History { float previous[]; };", "#extension GL_NV_shader_buffer_store : require",
                "#include \"custom.glsl\"", "#define WRITE store", "subgroupAdd(v)", ""}) {
            assertFalse(IrisMirrorFinalPass.colorOnly(source));
        }
    }
}
