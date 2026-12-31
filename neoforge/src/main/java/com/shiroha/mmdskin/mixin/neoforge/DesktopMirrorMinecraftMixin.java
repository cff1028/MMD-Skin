package com.shiroha.mmdskin.mixin.neoforge;

import com.shiroha.mmdskin.compat.vr.mirror.DesktopMirrorInput;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(Minecraft.class)
public abstract class DesktopMirrorMinecraftMixin {
    @Inject(method = "startAttack", at = @At("HEAD"), cancellable = true)
    private void mmdskin$mirrorAttack(CallbackInfoReturnable<Boolean> ci) {
        if (DesktopMirrorInput.blocksAttack()) ci.setReturnValue(false);
    }
    @Inject(method = "continueAttack", at = @At("HEAD"), cancellable = true)
    private void mmdskin$mirrorMining(boolean held, CallbackInfo ci) {
        if (!DesktopMirrorInput.blocksAttack()) return;
        var gameMode = Minecraft.getInstance().gameMode;
        if (gameMode != null) gameMode.stopDestroyBlock();
        ci.cancel();
    }
    @Inject(method = "startUseItem", at = @At("HEAD"), cancellable = true)
    private void mmdskin$mirrorUse(CallbackInfo ci) {
        if (DesktopMirrorInput.blocksUse()) ci.cancel();
    }
    @Inject(method = "setScreen", at = @At("HEAD"))
    private void mmdskin$cancelMirrorForScreen(Screen next, CallbackInfo ci) { DesktopMirrorInput.cancel(); }
    @Inject(method = "setWindowActive", at = @At("HEAD"))
    private void mmdskin$cancelMirrorForFocus(boolean active, CallbackInfo ci) {
        if (!active) DesktopMirrorInput.cancel();
    }
}
