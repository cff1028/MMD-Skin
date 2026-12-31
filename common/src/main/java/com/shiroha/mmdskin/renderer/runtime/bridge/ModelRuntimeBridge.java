package com.shiroha.mmdskin.renderer.runtime.bridge;

import net.minecraft.world.entity.player.Player;

import java.nio.ByteBuffer;

public interface ModelRuntimeBridge {

    boolean setLayerBoneMask(long modelHandle, int layer, String rootBoneName);

    boolean setLayerBoneExclude(long modelHandle, int layer, String rootBoneName);

    long getModelMemoryUsage(long modelHandle);

    void populateHandMatrix(long modelHandle, long handMatrixHandle, boolean mainHand);

    boolean populateHandGripMatrix(long modelHandle, long handMatrixHandle, boolean right, float x, float y, float z);

    boolean copyMatrixToBuffer(long matrixHandle, ByteBuffer targetBuffer);

    void preRenderFirstPerson(long modelHandle, float combinedScale, boolean isLocalPlayer);

    void postRenderFirstPerson(long modelHandle, Player player, float tickDelta);

    boolean isAndroid();

    int getMaterialCount(long modelHandle);

    void setMaterialVisible(long modelHandle, int materialIndex, boolean visible);

    void deleteModel(long modelHandle);
}
