package com.shiroha.mmdskin.config;

public abstract class AbstractMmdSkinConfig implements ConfigManager.IConfigProvider {
    protected ConfigData data;

    protected AbstractMmdSkinConfig(ConfigData data) {
        this.data = data;
    }

    @Override public boolean isOpenGLLightingEnabled() { return data.openGLEnableLighting; }
    @Override public int getModelPoolMaxCount() { return data.modelPoolMaxCount; }
    @Override public boolean isMMDShaderEnabled() { return data.mmdShaderEnabled; }
    @Override public boolean isVrmMaterialsEnabled() { return data.vrmMaterialsEnabled; }
    @Override public boolean isExperimentalAvatarLightingEnabled() { return data.experimentalAvatarLightingEnabled; }
    @Override public boolean isGpuSkinningEnabled() { return data.gpuSkinningEnabled; }
    @Override public boolean isGpuMorphEnabled() { return data.gpuMorphEnabled; }
    @Override public int getMaxBones() { return data.maxBones; }
    @Override public boolean isPerformanceProfilingEnabled() { return data.performanceProfilingEnabled; }
    @Override public int getPerformanceLogIntervalSeconds() { return data.performanceLogIntervalSeconds; }
    @Override public int getMaxVisibleModelsPerFrame() { return data.maxVisibleModelsPerFrame; }
    @Override public float getAnimationLodMediumDistance() { return data.animationLodMediumDistance; }
    @Override public float getAnimationLodFarDistance() { return data.animationLodFarDistance; }
    @Override public int getAnimationLodMediumUpdateInterval() { return data.animationLodMediumUpdateInterval; }
    @Override public int getAnimationLodFarUpdateInterval() { return data.animationLodFarUpdateInterval; }

    @Override public boolean isToonRenderingEnabled() { return data.toonRenderingEnabled; }
    @Override public int getToonLevels() { return data.toonLevels; }
    @Override public boolean isToonOutlineEnabled() { return data.toonOutlineEnabled; }
    @Override public float getToonOutlineWidth() { return data.toonOutlineWidth; }
    @Override public float getToonRimPower() { return data.toonRimPower; }
    @Override public float getToonRimIntensity() { return data.toonRimIntensity; }
    @Override public float getToonShadowR() { return data.toonShadowR; }
    @Override public float getToonShadowG() { return data.toonShadowG; }
    @Override public float getToonShadowB() { return data.toonShadowB; }
    @Override public float getToonSpecularPower() { return data.toonSpecularPower; }
    @Override public float getToonSpecularIntensity() { return data.toonSpecularIntensity; }
    @Override public float getToonOutlineR() { return data.toonOutlineR; }
    @Override public float getToonOutlineG() { return data.toonOutlineG; }
    @Override public float getToonOutlineB() { return data.toonOutlineB; }

    @Override public boolean isPhysicsEnabled() { return data.physicsEnabled; }
    @Override public float getPhysicsGravityY() { return data.physicsGravityY; }
    @Override public float getPhysicsFps() { return data.physicsFps; }
    @Override public int getPhysicsMaxSubstepCount() { return data.physicsMaxSubstepCount; }
    @Override public float getPhysicsInertiaStrength() { return data.physicsInertiaStrength; }
    @Override public float getPhysicsMaxLinearVelocity() { return data.physicsMaxLinearVelocity; }
    @Override public float getPhysicsMaxAngularVelocity() { return data.physicsMaxAngularVelocity; }
    @Override public boolean isPhysicsJointsEnabled() { return data.physicsJointsEnabled; }
    @Override public boolean isPhysicsKinematicFilter() { return data.physicsKinematicFilter; }
    @Override public boolean isPhysicsDebugLog() { return data.physicsDebugLog; }
    @Override public int getMaxPhysicsModelsPerFrame() { return data.maxPhysicsModelsPerFrame; }
    @Override public float getPhysicsLodMaxDistance() { return data.physicsLodMaxDistance; }

    @Override public boolean isFirstPersonModelEnabled() { return data.firstPersonModelEnabled; }
    @Override public boolean isDesktopMirrorDirectInteraction() { return data.desktopMirrorDirectInteraction; }
    @Override public float getFirstPersonCameraForwardOffset() { return data.firstPersonCameraForwardOffset; }
    @Override public float getFirstPersonCameraVerticalOffset() { return data.firstPersonCameraVerticalOffset; }
    @Override public HeldItemUiHideMode getHeldItemUiHideMode() { return data.heldItemUiHideMode == null ? HeldItemUiHideMode.MENU_UI : data.heldItemUiHideMode; }
    @Override public int getHeldItemFadeDurationMs() { return ConfigData.normalizeHeldItemFadeDurationMs(data.heldItemFadeDurationMs); }
    @Override public boolean isHeldItemHeadFadeEnabled() { return data.heldItemHeadFadeEnabled; }
    @Override public boolean isDebugHudEnabled() { return data.debugHudEnabled; }
    @Override public int getTextureCacheBudgetMB() { return data.textureCacheBudgetMB; }
    @Override public String getMobModelReplacement(String entityTypeId) {
        return data.mobModelReplacements.getOrDefault(entityTypeId, "");
    }

    @Override public boolean isVREnabled() { return data.vrEnabled; }
    @Override public boolean isDesktopVRPoseEnabled() { return data.desktopVrPoseEnabled; }
    @Override public float getVRArmIKStrength() { return data.vrArmIKStrength; }
    @Override public boolean isVRFlightAnimationEnabled() { return data.vrFlightAnimationEnabled; }
    @Override public boolean isVRSwimmingAnimationEnabled() { return data.vrSwimmingAnimationEnabled; }
    @Override public float getVRFlightMaxTilt() { return ConfigData.normalizeVrFlightMaxTilt(data.vrFlightMaxTilt); }
    @Override public boolean isVRModelAboveUi() { return data.vrModelAboveUi; }
    @Override public boolean isVRKeyboardEnabled() { return data.vrKeyboardEnabled; }
    @Override public VrKeyboardMode getVRKeyboardMode() { return data.vrKeyboardMode == null ? VrKeyboardMode.AUTO : data.vrKeyboardMode; }
    @Override public boolean isVRKeyboardImeEnabled() { return data.vrKeyboardImeEnabled; }
    @Override public boolean isVRKeyboardDragSmoothing() { return data.vrKeyboardDragSmoothing; }
    @Override public int getVRKeyboardDragPositionMs() { return data.vrKeyboardDragPositionMs; }
    @Override public int getVRKeyboardDragRotationMs() { return data.vrKeyboardDragRotationMs; }
}
