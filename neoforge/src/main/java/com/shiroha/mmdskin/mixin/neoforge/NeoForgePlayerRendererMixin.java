package com.shiroha.mmdskin.mixin.neoforge;

import com.mojang.blaze3d.vertex.PoseStack;
import com.shiroha.mmdskin.neoforge.YsmCompat;
import com.shiroha.mmdskin.renderer.integration.player.PlayerMixinDelegate;
import com.shiroha.mmdskin.renderer.integration.player.PlayerMixinDelegate.RenderAction;
import com.shiroha.mmdskin.renderer.integration.state.LivingEntityRenderStateBridge;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.LivingEntityRenderer;
import net.minecraft.client.renderer.entity.state.LivingEntityRenderState;
import net.minecraft.client.renderer.entity.state.PlayerRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(LivingEntityRenderer.class)
public abstract class NeoForgePlayerRendererMixin {
    // Vivecraft 1.21.4 inherits this render-state path, so a separate player hook would draw twice.
    @Inject(
        method = "render(Lnet/minecraft/client/renderer/entity/state/LivingEntityRenderState;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;I)V",
        at = @At("HEAD"),
        cancellable = true
    )
    private void mmdskin$renderPlayer(LivingEntityRenderState state, PoseStack matrixStack,
                                      MultiBufferSource vertexConsumers, int packedLight, CallbackInfo ci) {
        if (!(state instanceof PlayerRenderState playerState)) {
            return;
        }

        if (!(((LivingEntityRenderStateBridge) playerState).mmdskin$getLivingEntity() instanceof AbstractClientPlayer player)) {
            return;
        }

        float tickDelta = ((LivingEntityRenderStateBridge) playerState).mmdskin$getTickDelta();
        RenderAction action = PlayerMixinDelegate.handleRender(
                player, playerState.bodyRot, tickDelta, matrixStack, vertexConsumers, packedLight,
                YsmCompat.isYsmActive(player));

        if (action == RenderAction.SKIP_LOCAL_BODY) return;
        PlayerMixinDelegate.renderSceneModel(player, tickDelta, matrixStack, packedLight);
        if (action == RenderAction.CANCEL) {
            com.shiroha.mmdskin.compat.vr.mirror.VrMirrorNameTags.render(
                    player, playerState, matrixStack, vertexConsumers, packedLight, tickDelta);
            ci.cancel();
        }
    }
}
