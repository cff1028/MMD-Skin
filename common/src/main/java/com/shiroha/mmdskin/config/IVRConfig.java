package com.shiroha.mmdskin.config;

public interface IVRConfig {
    default boolean isVREnabled() { return false; }
    default boolean isDesktopVRPoseEnabled() { return false; }

    default float getVRArmIKStrength() { return 1.0f; }
    default boolean isVRFlightAnimationEnabled() { return true; }
    default boolean isVRSwimmingAnimationEnabled() { return true; }
    default float getVRFlightMaxTilt() { return ConfigData.DEFAULT_VR_FLIGHT_MAX_TILT; }
    default boolean isVRModelAboveUi() { return false; }
    default boolean isVRKeyboardEnabled() { return false; }
    default VrKeyboardMode getVRKeyboardMode() { return VrKeyboardMode.AUTO; }
    default boolean isVRKeyboardImeEnabled() { return true; }
    default boolean isVRKeyboardDragSmoothing() { return false; }
    default int getVRKeyboardDragPositionMs() { return 120; }
    default int getVRKeyboardDragRotationMs() { return 160; }
}
