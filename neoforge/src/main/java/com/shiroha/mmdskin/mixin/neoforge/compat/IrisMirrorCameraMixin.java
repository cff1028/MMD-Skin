package com.shiroha.mmdskin.mixin.neoforge.compat;

import com.shiroha.mmdskin.compat.vr.mirror.IrisMirrorSceneCompat;
import com.shiroha.mmdskin.compat.vr.mirror.VrMirrorScenePass;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArgs;
import org.spongepowered.asm.mixin.injection.invoke.arg.Args;

import java.util.function.DoubleSupplier;

/**
 * The mirror clips at its glass plane. Packs that linearize depth with the near uniform need this eye's
 * moving clip distance in addition to its projection matrix.
 */
@Pseudo
@Mixin(targets = "net.irisshaders.iris.uniforms.CameraUniforms", remap = false)
public abstract class IrisMirrorCameraMixin {
    @ModifyArgs(method = "addCameraUniforms", at = @At(value = "INVOKE",
            target = "Lnet/irisshaders/iris/gl/uniform/UniformHolder;uniform1f(Lnet/irisshaders/iris/gl/uniform/UniformUpdateFrequency;Ljava/lang/String;Ljava/util/function/DoubleSupplier;)Lnet/irisshaders/iris/gl/uniform/UniformHolder;"), require = 0)
    private static void mmdskin$mirrorNearPlane(Args args) {
        if (IrisMirrorSceneCompat.usesMirrorUniforms() && "near".equals(args.get(1))) {
            Enum<?> original = args.get(0);
            for (Enum<?> frequency : original.getDeclaringClass().getEnumConstants()) {
                if ("PER_FRAME".equals(frequency.name())) {
                    args.set(0, frequency);
                    args.set(2, (DoubleSupplier) VrMirrorScenePass::nearPlane);
                    return;
                }
            }
        }
    }
}
