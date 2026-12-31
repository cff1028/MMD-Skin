package com.shiroha.mmdskin.renderer.integration.entity;

import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.world.entity.Entity;

final class MmdEntityRenderState extends EntityRenderState {
    Entity entity;
    float entityYaw;
    float tickDelta;
}
