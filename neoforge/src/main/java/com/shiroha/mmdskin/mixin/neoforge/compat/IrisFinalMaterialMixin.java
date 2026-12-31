package com.shiroha.mmdskin.mixin.neoforge.compat;

import com.shiroha.mmdskin.renderer.compat.IrisMaterialPass;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.shiroha.mmdskin.compat.vr.mirror.IrisMirrorSceneCompat;
import com.shiroha.mmdskin.renderer.compat.IrisSceneColor;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Pseudo
@Mixin(targets = "net.irisshaders.iris.pipeline.IrisRenderingPipeline", remap = false)
public abstract class IrisFinalMaterialMixin implements IrisMirrorSceneCompat.Source {
    @Unique private final IrisSceneColor mmdskin$scene = new IrisSceneColor();
    @Unique private Object mmdskin$programSet;

    @Override public Object mmdskin$mirrorPrograms() { return mmdskin$programSet; }

    // Only GameRenderer presents the monitor image. Iris' own no-converter path avoids
    // compiling a display shader and allocating its full-size swap texture on mirror resizes.
    @ModifyExpressionValue(method = "<init>", at = @At(value = "INVOKE",
            target = "Lnet/irisshaders/iris/shaderpack/properties/PackDirectives;supportsColorCorrection()Z"), require = 0)
    private boolean mmdskin$skipMirrorDisplayConverter(boolean packHandlesDisplay) {
        return packHandlesDisplay || IrisMirrorSceneCompat.isCreatingMirrorPipeline();
    }

    @Inject(method = "<init>(Lnet/irisshaders/iris/shaderpack/programs/ProgramSet;)V", at = @At("RETURN"), remap = false, require = 0)
    private void mmdskin$configureScene(@Coerce Object programs, CallbackInfo ci) {
        mmdskin$programSet = programs;
        mmdskin$scene.configure(this, programs);
    }

    @Inject(method = "finalizeLevelRendering()V", at = @At("HEAD"), remap = false, require = 0)
    private void mmdskin$shadeRefractedScene(CallbackInfo ci) {
        IrisMaterialPass.beforeComposites(mmdskin$scene);
    }

    @Inject(method = "destroy()V", at = @At("HEAD"), remap = false, require = 0)
    private void mmdskin$releaseScene(CallbackInfo ci) {
        mmdskin$scene.close();
    }

    @Inject(method = "finalizeLevelRendering()V", at = @At("RETURN"), remap = false, require = 0)
    private void mmdskin$drawAuthoredMaterials(CallbackInfo ci) {
        IrisMaterialPass.finishIrisWorld(mmdskin$scene);
    }
}
