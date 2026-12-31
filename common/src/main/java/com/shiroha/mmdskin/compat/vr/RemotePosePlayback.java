package com.shiroha.mmdskin.compat.vr;

import com.shiroha.mmdskin.bonesync.PoseFrame;
import com.shiroha.mmdskin.bridge.runtime.NativeModelPort;
import net.minecraft.world.entity.Entity;

/** Network input and simulation clock belonging to one observer-side model instance. */
public final class RemotePosePlayback {
    private PoseFrame pose;
    private long lastFrame = Long.MIN_VALUE;
    private long lastUpdate;

    public static long frameId(Entity entity, float partialTick) {
        return ((long) entity.tickCount << 32) | Integer.toUnsignedLong(Float.floatToIntBits(partialTick));
    }

    public boolean beginFrame(long frame) {
        if (lastFrame == frame) return false;
        lastFrame = frame;
        return true;
    }

    public void setPose(PoseFrame next) {
        if (next == null || pose == null || next.getClass() != pose.getClass()) lastUpdate = 0;
        pose = next;
    }

    public PoseFrame pose() { return pose; }

    public void apply(NativeModelPort nativeModel, long handle, long now) {
        if (pose == null) return;
        nativeModel.setVrMovementOptions(handle, pose.flightEnabled(), pose.swimmingEnabled(), pose.maxTilt());
        if (pose instanceof PoseFrame.Vr vr) {
            nativeModel.setVrIkParams(handle, vr.ikStrength());
            nativeModel.setVrArmLengthScale(handle, vr.armLengthScale());
            nativeModel.applyVrTrackingInput(handle, vr.tracking(), vr.unitsPerWorld());
            nativeModel.setVrThumbCalibration(handle, vr.leftThumbAxis(), vr.rightThumbAxis());
            nativeModel.setVrFingerTracking(handle, vr.fingers(), vr.validHands());
            nativeModel.setVrMovement(handle, lastFrame, vr.velocityX(), vr.velocityY(), vr.velocityZ(),
                    vr.turnRate(), vr.mode(), vr.crouching());
        } else if (pose instanceof PoseFrame.Desktop desktop) {
            // Advance with actual observer-side simulation time even if the sender has a different frame rate.
            float[] input = desktop.input();
            float dt = lastUpdate == 0 ? 0 : (now - lastUpdate) * 1e-9f;
            input[10] = input[10] > 0 ? Math.clamp(dt, 0, .05f) : 0;
            nativeModel.setDesktopPose(handle, lastFrame, true, desktop.mode(), input);
        }
        lastUpdate = now;
    }
}
