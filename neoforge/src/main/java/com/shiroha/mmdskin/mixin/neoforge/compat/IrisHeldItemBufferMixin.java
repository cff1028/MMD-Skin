package com.shiroha.mmdskin.mixin.neoforge.compat;

import com.shiroha.mmdskin.renderer.compat.IrisCompat;
import com.shiroha.mmdskin.renderer.integration.player.HeldItemFadeBuffer;
import net.minecraft.client.renderer.MultiBufferSource;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Iris overrides endBatch without calling BufferSource's method, including with shaders disabled. */
@Pseudo
@Mixin(targets = "net.irisshaders.batchedentityrendering.impl.FullyBufferedMultiBufferSource", remap = false)
public abstract class IrisHeldItemBufferMixin {
    @Inject(method = {"endBatch()V", "method_22993()V"}, at = @At("TAIL"), remap = false, require = 0)
    private void mmdskin$flushAfterIrisEntities(CallbackInfo ci) {
        if (!IrisCompat.isRenderingShadows())
            HeldItemFadeBuffer.flushWorld((MultiBufferSource.BufferSource) (Object) this);
    }
}
