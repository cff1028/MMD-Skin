package com.shiroha.mmdskin.bridge.runtime;

public interface NativeMorphPort {

    void resetAllMorphs(long modelHandle);

    void setMorphWeight(long modelHandle, int morphIndex, float weight);

    void syncGpuMorphWeights(long modelHandle);

    int applyVpdMorph(long modelHandle, String filePath);
}
