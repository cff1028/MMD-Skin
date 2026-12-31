package com.shiroha.mmdskin.renderer.integration.player;

import com.shiroha.mmdskin.player.runtime.FirstPersonManager;
import com.shiroha.mmdskin.renderer.api.RenderParams;
import com.shiroha.mmdskin.renderer.integration.ModelPropertyHelper;
import com.shiroha.mmdskin.renderer.runtime.model.AbstractMMDModel;
import com.shiroha.mmdskin.renderer.runtime.model.MMDModelManager.Model;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.util.Mth;
import org.joml.Vector3f;

public final class PlayerRenderHelper {

    private PlayerRenderHelper() {}

    public static RenderParams calculateRenderParams(AbstractClientPlayer player, Model modelData, float tickDelta) {
        RenderParams params = new RenderParams();
        params.bodyPitch = 0.0f;
        params.translation = new Vector3f(0.0f);
        if (modelData.model instanceof AbstractMMDModel model && model.remotePose().pose() != null) {
            params.bodyYaw = model.remotePose().pose().bodyYawDeg();
            return params;
        }
        float vrBodyYaw = FirstPersonManager.vrRuntime().getBodyYawDegrees(player, tickDelta);
        params.bodyYaw = Float.isFinite(vrBodyYaw) ? vrBodyYaw : player.yBodyRot;

        if (modelData.model instanceof AbstractMMDModel model && model.isDesktopPoseActive()) {
            // Match the desktop driver's local basis and let the procedural torso
            // own swim/glide pitch. The mirror draws this same already-solved pose.
            params.bodyYaw = Mth.rotLerp(tickDelta, player.yBodyRotO, player.yBodyRot);
            return params;
        }

        if (modelData.model instanceof AbstractMMDModel model && model.isVrActive()) {
            // Tracking is already solved in this yaw-aligned space. Flying/swimming
            // pitch belongs to the procedural torso, not a second rotation of the
            // entire avatar (which would also move the tracked head and hands).
            // The mirror reuses the same native pose and needs the same transform.
            return params;
        }

        if (player.isFallFlying()) {
            params.bodyPitch = player.getXRot() + getPropertyFloat(modelData, "flyingPitch", 0.0f);
            params.translation = getPropertyVector(modelData, "flyingTrans");
        } else if (player.isSleeping()) {
            params.bodyYaw = player.getBedOrientation().toYRot() + 180.0f;
            params.bodyPitch = getPropertyFloat(modelData, "sleepingPitch", 0.0f);
            params.translation = getPropertyVector(modelData, "sleepingTrans");
        } else if (player.isSwimming()) {
            params.bodyPitch = player.getXRot() + getPropertyFloat(modelData, "swimmingPitch", 0.0f);
            params.translation = getPropertyVector(modelData, "swimmingTrans");
        } else if (player.isVisuallyCrawling()) {
            params.bodyPitch = getPropertyFloat(modelData, "crawlingPitch", 0.0f);
            params.translation = getPropertyVector(modelData, "crawlingTrans");
        }

        return params;
    }

    public static float[] getModelSize(Model modelData) {
        return ModelPropertyHelper.getModelSize(modelData.properties);
    }

    public static float getPropertyFloat(Model modelData, String key, float defaultValue) {
        return ModelPropertyHelper.getFloat(modelData.properties, key, defaultValue);
    }

    public static Vector3f getPropertyVector(Model modelData, String key) {
        return ModelPropertyHelper.getVector(modelData.properties, key);
    }
}
