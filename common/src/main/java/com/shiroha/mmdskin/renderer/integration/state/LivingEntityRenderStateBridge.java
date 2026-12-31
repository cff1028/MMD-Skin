package com.shiroha.mmdskin.renderer.integration.state;

import net.minecraft.world.entity.LivingEntity;

public interface LivingEntityRenderStateBridge {
    LivingEntity mmdskin$getLivingEntity();

    float mmdskin$getTickDelta();

    void mmdskin$setLivingEntityContext(LivingEntity entity, float tickDelta);
}
