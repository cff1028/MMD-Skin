package com.shiroha.mmdskin.mixin.neoforge;

import com.shiroha.mmdskin.stage.client.camera.MMDCameraController;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * The stage controller owns Escape during playback. Suppress vanilla pause and gameplay actions until it
 * releases input.
 */
@Mixin(Minecraft.class)
public abstract class MinecraftMixin {

    @Inject(method = "pauseGame", at = @At("HEAD"), cancellable = true)
    private void onPauseGame(boolean showPauseMenu, CallbackInfo ci) {
        if (MMDCameraController.getInstance().isActive()) {
            ci.cancel();
        }
    }

    @Inject(method = "handleKeybinds", at = @At("HEAD"), cancellable = true)
    private void onHandleKeybinds(CallbackInfo ci) {
        if (MMDCameraController.getInstance().shouldBlockInput()) {
            ci.cancel();
        }
    }
    @Inject(method = "close", at = @At("HEAD"))
    private void mmdskin$disposeSpatialMenu(CallbackInfo ci) {
        com.shiroha.mmdskin.ui.spatial.SpatialMenuHost.shutdown();
        com.shiroha.mmdskin.ui.spatial.render.SpatialMenuNativeFont.close();
        com.shiroha.mmdskin.compat.vr.keyboard.VrKeyboardUi.releaseRenderer();
    }
}

