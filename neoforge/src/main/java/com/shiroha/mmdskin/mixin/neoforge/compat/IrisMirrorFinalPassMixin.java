package com.shiroha.mmdskin.mixin.neoforge.compat;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.shiroha.mmdskin.compat.vr.mirror.IrisMirrorFinalPass;
import com.shiroha.mmdskin.compat.vr.mirror.IrisMirrorSceneCompat;
import com.shiroha.mmdskin.compat.vr.mirror.VrMirrorRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.ModifyArgs;
import org.spongepowered.asm.mixin.injection.invoke.arg.Args;

@Pseudo
@Mixin(targets = "net.irisshaders.iris.pipeline.FinalPassRenderer", remap = false)
public abstract class IrisMirrorFinalPassMixin {
    @WrapOperation(method = "renderFinalPass()V", at = @At(value = "INVOKE",
            target = "Lnet/irisshaders/iris/pathways/FullScreenQuadRenderer;renderQuad()V"), require = 0)
    private void mmdskin$drawMirrorOutput(@Coerce Object quad, Operation<Void> original) {
        if (IrisMirrorSceneCompat.canCropFinalPass()) IrisMirrorFinalPass.draw(() -> original.call(quad));
        else original.call(quad);
    }

    @ModifyArgs(method = "renderFinalPass()V", at = @At(value = "INVOKE",
            target = "Lnet/irisshaders/iris/gl/IrisRenderSystem;copyTexSubImage2D(IIIIIIIII)V"), require = 0)
    private void mmdskin$copyMirrorOutput(Args args) {
        if (!IrisMirrorSceneCompat.isShaded()) return;
        var rect = VrMirrorRenderer.displayPixels(args.get(7), args.get(8));
        if (rect != null) {
            args.set(3, rect.x()); args.set(4, rect.y());
            args.set(5, rect.x()); args.set(6, rect.y());
            args.set(7, rect.width()); args.set(8, rect.height());
        }
    }
}
