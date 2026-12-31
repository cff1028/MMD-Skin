package com.shiroha.mmdskin.mixin.neoforge.compat;

import com.shiroha.mmdskin.compat.vr.VivecraftActionInput;
import com.shiroha.mmdskin.compat.vr.OpenXrPhysicalInput;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import org.spongepowered.asm.mixin.injection.Coerce;
import com.shiroha.mmdskin.compat.vr.VivecraftMirrorInput;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Sample OpenXR actions after updatePose, before Vivecraft forwards them to game bindings. */
@Pseudo
@Mixin(targets = "org.vivecraft.client_vr.provider.openxr.MCOpenXR", remap = false)
public abstract class VivecraftOpenXRInputMixin {
    @Inject(method = "loadActionHandles()V", at = @At("RETURN"), remap = false)
    private void mmdskin$createPhysicalActions(CallbackInfo ci) { OpenXrPhysicalInput.register(this); }

    @WrapOperation(method = "loadDefaultBindings()V", at = @At(value = "INVOKE",
            target = "Lorg/lwjgl/openxr/XR10;xrSuggestInteractionProfileBindings(Lorg/lwjgl/openxr/XrInstance;Lorg/lwjgl/openxr/XrInteractionProfileSuggestedBinding;)I"), remap = false)
    private int mmdskin$appendPhysicalBindings(@Coerce Object instance, @Coerce Object suggestion, Operation<Integer> original) {
        return OpenXrPhysicalInput.suggestBindings(this, suggestion, () -> original.call(instance, suggestion));
    }

    // Desktop Vivecraft declares MCVR.processInputs abstract: require=0 cannot
    // make a HEAD injection into that method safe. Hook this concrete caller.
    @Inject(method = "poll(J)V", at = @At(value = "INVOKE",
            target = "Lorg/vivecraft/client_vr/provider/openxr/MCOpenXR;processInputs()V"),
            remap = false)
    private void mmdskin$sampleProviderActions(long frameIndex, CallbackInfo ci) {
        VivecraftActionInput.poll(this);
        VivecraftMirrorInput.refreshPriorities();
    }

    @Inject(method = "destroy()V", at = @At("HEAD"), remap = false)
    private void mmdskin$resetProviderActions(CallbackInfo ci) {
        VivecraftActionInput.reset();
        OpenXrPhysicalInput.reset();
    }
}
