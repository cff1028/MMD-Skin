package com.shiroha.mmdskin.mixin.neoforge.compat;

import com.mojang.blaze3d.vertex.VertexFormat;
import com.shiroha.mmdskin.compat.vr.mirror.IrisMirrorClip;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Pseudo
@Mixin(targets = "net.irisshaders.iris.pipeline.programs.ShaderCreator", remap = false)
public abstract class IrisMirrorGeometryMixin implements IrisMirrorClip.GeometryHook {
    @ModifyVariable(method = "link", at = @At("HEAD"), argsOnly = true, index = 5, require = 0)
    private static String mmdskin$clipFragment(String fragment, String name, String vertex, String geometry,
                                              String control, String evaluation, String original, VertexFormat format, boolean fallback) {
        return IrisMirrorClip.fragment(name, fragment);
    }

    @Inject(method = "link", at = @At("RETURN"), require = 0)
    private static void mmdskin$bindClipBlock(CallbackInfoReturnable<Integer> cir) {
        IrisMirrorClip.linked(cir.getReturnValueI());
    }
}
