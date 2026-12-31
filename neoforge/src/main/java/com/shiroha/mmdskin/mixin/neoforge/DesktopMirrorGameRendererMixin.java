package com.shiroha.mmdskin.mixin.neoforge;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.shiroha.mmdskin.compat.vr.mirror.DesktopMirrorFrame;
import com.shiroha.mmdskin.compat.vr.mirror.DesktopMirrorInput;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.renderer.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(GameRenderer.class)
public abstract class DesktopMirrorGameRendererMixin {
    @Inject(method = "render", at = @At("HEAD"))
    private void mmdskin$mirrorFrame(DeltaTracker delta, boolean renderLevel, CallbackInfo ci) {
        DesktopMirrorFrame.begin();
    }
    @WrapMethod(method = "pick(F)V")
    private void mmdskin$mirrorPick(float partialTick, Operation<Void> original) {
        original.call(partialTick);
        DesktopMirrorInput.filterPick();
    }
}
