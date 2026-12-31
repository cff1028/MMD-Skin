package com.shiroha.mmdskin.mixin.neoforge.compat;

import com.shiroha.mmdskin.compat.vr.mirror.IrisMirrorSceneCompat;
import com.shiroha.mmdskin.compat.vr.mirror.VrMirrorScenePass;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Pack camera math uses the optical field of view. Texel addressing still uses viewWidth/Height. */
@Pseudo
@Mixin(targets = "net.irisshaders.iris.uniforms.ViewportUniforms", remap = false)
public abstract class IrisMirrorAspectMixin {
    @Inject(method = "getAspectRatio()F", at = @At("HEAD"), cancellable = true, require = 0)
    private static void mmdskin$mirrorAspect(CallbackInfoReturnable<Float> result) {
        if (IrisMirrorSceneCompat.usesMirrorUniforms()) result.setReturnValue(VrMirrorScenePass.opticalAspect());
    }
}
