package com.shiroha.mmdskin.mixin.neoforge.compat;

import com.shiroha.mmdskin.renderer.compat.IrisMaterialPass;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Pseudo
@Mixin(targets = "net.irisshaders.iris.pipeline.CompositeRenderer", remap = false)
public abstract class IrisCompositeMaterialMixin {
    @Inject(method = "renderAll()V", at = @At(value = "INVOKE",
            target = "Lnet/irisshaders/iris/pathways/FullScreenQuadRenderer;renderQuad()V", shift = At.Shift.AFTER),
            remap = false, require = 0)
    private void mmdskin$afterOpaqueLighting(CallbackInfo ci) {
        IrisMaterialPass.afterCompositeQuad(this);
    }
}
