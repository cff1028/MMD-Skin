package com.shiroha.mmdskin.config;

public record VrCalibrationData(float modelScale, float eyeOffsetX, float eyeOffsetY, float eyeOffsetZ,
                                float armIkStrength, float armLengthScale) {
    public VrCalibrationData {
        modelScale = bounded(modelScale, .5f, 2, 1);
        eyeOffsetX = bounded(eyeOffsetX, -.5f, .5f, 0);
        eyeOffsetY = bounded(eyeOffsetY, -.5f, .5f, 0);
        eyeOffsetZ = bounded(eyeOffsetZ, -.5f, .5f, 0);
        armIkStrength = bounded(armIkStrength, 0, 1, 1);
        armLengthScale = bounded(armLengthScale, .25f, 4, 1);
    }
    public static VrCalibrationData defaults() { return new VrCalibrationData(1,0,0,0,1,1); }
    public static VrCalibrationData from(ModelConfigData data) {
        return new VrCalibrationData(data.modelScale,data.vrEyeOffsetX,data.vrEyeOffsetY,data.vrEyeOffsetZ,
                data.vrArmIkStrength,data.vrArmLengthScale);
    }
    public void apply(ModelConfigData data) {
        data.modelScale=modelScale; data.vrEyeOffsetX=eyeOffsetX; data.vrEyeOffsetY=eyeOffsetY; data.vrEyeOffsetZ=eyeOffsetZ;
        data.vrArmIkStrength=armIkStrength; data.vrArmLengthScale=armLengthScale;
    }
    static float bounded(float value,float min,float max,float fallback) {
        return Float.isFinite(value)?Math.clamp(value,min,max):fallback;
    }
}
