package com.shiroha.mmdskin.mixin.neoforge;

import com.shiroha.mmdskin.compat.vr.mirror.DesktopMirrorInput;
import net.minecraft.client.MouseHandler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(MouseHandler.class)
public abstract class DesktopMirrorMouseMixin {
    @Inject(method = "onPress", at = @At("HEAD"), cancellable = true)
    private void mmdskin$mirrorMouse(long window, int button, int action, int mods, CallbackInfo ci) {
        if (DesktopMirrorInput.onMouseButton(window, button, action)) ci.cancel();
    }
    @Inject(method = "releaseMouse", at = @At("HEAD"))
    private void mmdskin$releaseMirrorDrag(CallbackInfo ci) { DesktopMirrorInput.cancel(); }
}
