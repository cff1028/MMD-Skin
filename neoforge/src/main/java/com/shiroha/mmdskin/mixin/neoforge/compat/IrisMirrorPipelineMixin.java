package com.shiroha.mmdskin.mixin.neoforge.compat;

import com.shiroha.mmdskin.compat.vr.mirror.IrisMirrorSceneCompat;
import com.shiroha.mmdskin.compat.vr.mirror.VrMirrorRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Optional;

/** Route only the scoped reflected world; never mutate Iris's cached main-view pipelines. */
@Pseudo
@Mixin(targets = "net.irisshaders.iris.pipeline.PipelineManager", remap = false, priority = 1100)
public abstract class IrisMirrorPipelineMixin {
    @Inject(method = "destroyPipeline()V", at = @At("HEAD"), require = 0)
    private void mmdskin$releaseMirrorShaders(CallbackInfo ci) {
        VrMirrorRenderer.releaseShaderViews();
    }

    @Inject(method = {"preparePipeline", "getPipelineNullable"}, at = @At("HEAD"), cancellable = true, require = 0)
    private void mmdskin$isolatedMirrorPipeline(CallbackInfoReturnable<Object> ci) {
        Object pipeline = IrisMirrorSceneCompat.pipelineOverride();
        if (pipeline != null) ci.setReturnValue(pipeline);
    }

    @Inject(method = "getPipeline", at = @At("HEAD"), cancellable = true, require = 0)
    private void mmdskin$isolatedMirrorPipelineOptional(CallbackInfoReturnable<Optional<?>> ci) {
        Object pipeline = IrisMirrorSceneCompat.pipelineOverride();
        if (pipeline != null) ci.setReturnValue(Optional.of(pipeline));
    }
}
