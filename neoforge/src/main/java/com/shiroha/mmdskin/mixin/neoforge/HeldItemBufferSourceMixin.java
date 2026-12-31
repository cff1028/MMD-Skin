package com.shiroha.mmdskin.mixin.neoforge;

import com.shiroha.mmdskin.renderer.integration.player.HeldItemFadeBuffer;
import net.minecraft.client.renderer.MultiBufferSource;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Submit faded held items after the world's ordinary entity and block-entity layers. */
@Mixin(MultiBufferSource.BufferSource.class)
public abstract class HeldItemBufferSourceMixin {
    @Inject(method = "endBatch()V", at = @At("TAIL"))
    private void mmdskin$flushFadedHeldItems(CallbackInfo ci) {
        if (!com.shiroha.mmdskin.renderer.compat.IrisCompat.isRenderingShadows())
            HeldItemFadeBuffer.flushWorld((MultiBufferSource.BufferSource) (Object) this);
    }
}
