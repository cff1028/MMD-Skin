package com.shiroha.mmdskin.mixin.neoforge.compat;

import com.shiroha.mmdskin.compat.vr.mirror.IrisMirrorClip;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Map;

@Pseudo
@Mixin(targets = "net.irisshaders.iris.pipeline.programs.SodiumPrograms", remap = false)
public abstract class IrisMirrorTerrainMixin implements IrisMirrorClip.TerrainHook {
    @ModifyVariable(method = "createGlShaders", at = @At("HEAD"), argsOnly = true, index = 2, require = 0)
    private Map<?, String> mmdskin$clipTerrain(Map<?, String> stages, String pass, Map<?, String> original) {
        return IrisMirrorClip.terrain(pass, stages);
    }

    @Inject(method = "buildProgram", at = @At("RETURN"), require = 0)
    private void mmdskin$bindTerrainClipBlock(CallbackInfoReturnable<?> cir) {
        IrisMirrorClip.terrainLinked(cir.getReturnValue());
    }
}
