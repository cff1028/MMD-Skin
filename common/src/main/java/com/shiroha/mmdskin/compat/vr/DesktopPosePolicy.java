package com.shiroha.mmdskin.compat.vr;

import com.shiroha.mmdskin.renderer.runtime.model.MMDModelManager;
import com.shiroha.mmdskin.stage.client.camera.MMDCameraController;
import net.minecraft.world.entity.player.Player;

public final class DesktopPosePolicy {
    private DesktopPosePolicy() {}

    public static boolean eligible(Player player, MMDModelManager.Model model) {
        return eligible(true, true, false, false, player.isAlive(), player.isSpectator(),
                player.isSleeping(), player.isPassenger(), player.onClimbable(),
                player.isVisuallyCrawling() && !player.isSwimming(), model.entityData.playCustomAnim,
                model.entityData.playStageAnim || MMDCameraController.getInstance().isStagePlayingModel(model.model.getModelHandle()));
    }

    public static boolean eligible(boolean enabled, boolean localPlayer, boolean actualVr,
                                   boolean inventory, boolean alive, boolean spectator,
                                   boolean sleeping, boolean riding, boolean climbing,
                                   boolean landCrawling, boolean customAnimation, boolean stageAnimation) {
        return enabled && localPlayer && !actualVr && !inventory && alive && !spectator
                && !sleeping && !riding && !climbing && !landCrawling
                && !customAnimation && !stageAnimation;
    }

    static int movementMode(boolean grounded, boolean flying, boolean gliding,
                            boolean swimming, boolean inWater) {
        if (swimming) return VrMovementMode.SWIM;
        // Native receives grounded separately: wading keeps planted feet while the
        // actual water plane determines whether an arm may paddle at all.
        if (inWater) return VrMovementMode.WATER;
        return VrMovementMode.select(false, grounded, flying, gliding, false, false);
    }
}
