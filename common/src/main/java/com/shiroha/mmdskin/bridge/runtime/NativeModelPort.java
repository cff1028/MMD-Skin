package com.shiroha.mmdskin.bridge.runtime;

public interface NativeModelPort {

    boolean setLayerBoneMask(long modelHandle, int layer, String rootBoneName);

    boolean setLayerBoneExclude(long modelHandle, int layer, String rootBoneName);

    long getModelMemoryUsage(long modelHandle);

    void setFirstPersonMode(long modelHandle, boolean enabled);

    void getEyeBonePosition(long modelHandle, float[] output);

    void applyVrTrackingInput(long modelHandle, float[] trackingData);

    default void applyVrTrackingInput(long modelHandle, float[] trackingData, float modelUnitsPerWorldUnit) {
        applyVrTrackingInput(modelHandle, trackingData);
    }

    void setVrEnabled(long modelHandle, boolean enabled);

    void setVrIkParams(long modelHandle, float armIkStrength);

    default void setVrArmLengthScale(long modelHandle, float scale) {
    }

    default void setVrLocomotion(long modelHandle, long sampleId, float velocityXModel,
            float velocityZModel, float turnRateRadians, boolean allowed, boolean crouching) {
    }

    default void setVrMovement(long modelHandle, long sampleId, float velocityXModel,
            float velocityYModel, float velocityZModel, float turnRateRadians, int mode, boolean crouching) {
        setVrLocomotion(modelHandle, sampleId, velocityXModel, velocityZModel,
                turnRateRadians, mode == 1, crouching);
    }

    default void setVrMovementOptions(long modelHandle, boolean flightEnabled, boolean swimmingEnabled,
            float flightMaxTilt) {
    }

    default void setDesktopPose(long modelHandle, long sampleId, boolean enabled, int mode, float[] state) {
    }

    default float[] getVrCalibrationDimensions(long modelHandle) {
        return new float[9];
    }

    default void setVrFingerTracking(long modelHandle, float[] jointAngles, int validHands) {
    }

    default void setVrThumbCalibration(long modelHandle, float leftTwistRadians, float rightTwistRadians) {
    }

    int getMaterialCount(long modelHandle);

    void setMaterialVisible(long modelHandle, int materialIndex, boolean visible);

    void setAllMaterialsVisible(long modelHandle, boolean visible);

    void deleteModel(long modelHandle);
}
