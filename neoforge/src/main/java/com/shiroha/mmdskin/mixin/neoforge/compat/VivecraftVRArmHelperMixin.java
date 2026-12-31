package com.shiroha.mmdskin.mixin.neoforge.compat;

import com.shiroha.mmdskin.compat.vr.VRArmHider;
import com.shiroha.mmdskin.renderer.integration.player.ItemRenderHelper;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArgs;
import org.spongepowered.asm.mixin.injection.invoke.arg.Args;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Pseudo
@Mixin(targets = "org.vivecraft.client_vr.render.helpers.VRArmHelper", remap = false)
public abstract class VivecraftVRArmHelperMixin {
    @ModifyArgs(method = {"renderVRHand_Main(F)V", "renderVRHand_Offhand(FZ)V"}, at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/ItemInHandRenderer;renderArmWithItem(Lnet/minecraft/client/player/AbstractClientPlayer;FFLnet/minecraft/world/InteractionHand;FLnet/minecraft/world/item/ItemStack;FLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;I)V",
            remap = true), remap = false)
    private static void mmdskin$previewOnGameHand(Args args) {
        InteractionHand hand = args.get(3);
        if (ItemRenderHelper.replacesControllerItem(hand)) args.set(5, ItemStack.EMPTY);
    }

    @Inject(method = "renderVRHands(FZZZZ)V", at = @At("HEAD"), cancellable = true, remap = false)
    private static void mmdskin$cancelVivecraftHands(float partialTick,
                                                     boolean renderMainHand,
                                                     boolean renderOffhand,
                                                     boolean menuMainHand,
                                                     boolean menuOffhand,
                                                     CallbackInfo ci) {
        if (VRArmHider.shouldHideVRArms()) {
            ci.cancel();
        }
    }
}
