package com.shiroha.mmdskin.compat.vr;

import com.shiroha.mmdskin.bonesync.PoseFrame;
import com.shiroha.mmdskin.config.ConfigManager;
import com.shiroha.mmdskin.config.ModelConfigManager;
import com.shiroha.mmdskin.player.model.PlayerModelResolver;
import com.shiroha.mmdskin.renderer.integration.ModelPropertyHelper;
import net.minecraft.client.player.LocalPlayer;

/** Sample a player's world model even when first-person rendering hides the local body. */
public final class LocalPoseSampler {
    private LocalPoseSampler() {}

    public static PoseFrame sample(LocalPlayer player) {
        if (player == null || player.isSpectator()) return null;
        boolean actualVr = VRArmHider.isLocalVrRuntimeActive();
        if (actualVr ? !ConfigManager.isVREnabled() : !ConfigManager.isDesktopVRPoseEnabled()) return null;
        var resolved = PlayerModelResolver.resolve(player);
        if (resolved == null) return null;
        var model = resolved.model();
        String name = model.getModelName();
        model.loadModelProperties(false);
        float scale = .09f * ModelPropertyHelper.getModelSize(model.properties)[0] * ModelConfigManager.getLiveConfig(name).modelScale;
        if (!Float.isFinite(scale) || scale <= 1e-6f) return null;
        if (actualVr) return VRBoneDriver.networkSample(model.model.getModelHandle(), player, name, scale);
        return DesktopPosePolicy.eligible(player, model) ? DesktopPoseDriver.networkSample(model, player, scale) : null;
    }
}
