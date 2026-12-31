package com.shiroha.mmdskin.config;

public interface IRenderConfig {
    boolean isOpenGLLightingEnabled();

    int getModelPoolMaxCount();

    boolean isMMDShaderEnabled();

    default boolean isVrmMaterialsEnabled() { return true; }

    default boolean isExperimentalAvatarLightingEnabled() { return false; }

    default boolean isGpuSkinningEnabled() { return false; }

    default boolean isGpuMorphEnabled() { return false; }

    default int getMaxBones() { return 2048; }

    default boolean isPerformanceProfilingEnabled() { return false; }

    default int getPerformanceLogIntervalSeconds() { return 5; }

    default int getMaxVisibleModelsPerFrame() { return 10; }

    default float getAnimationLodMediumDistance() { return 24.0f; }

    default float getAnimationLodFarDistance() { return 48.0f; }

    default int getAnimationLodMediumUpdateInterval() { return 2; }

    default int getAnimationLodFarUpdateInterval() { return 4; }

    default boolean isFirstPersonModelEnabled() { return false; }

    default boolean isDesktopMirrorDirectInteraction() { return false; }

    default float getFirstPersonCameraForwardOffset() { return 0.0f; }

    default float getFirstPersonCameraVerticalOffset() { return 0.0f; }

    default HeldItemUiHideMode getHeldItemUiHideMode() { return HeldItemUiHideMode.MENU_UI; }

    default int getHeldItemFadeDurationMs() { return ConfigData.DEFAULT_HELD_ITEM_FADE_DURATION_MS; }
    default boolean isHeldItemHeadFadeEnabled() { return false; }

    default boolean isDebugHudEnabled() { return false; }

    default int getTextureCacheBudgetMB() { return 256; }
}
