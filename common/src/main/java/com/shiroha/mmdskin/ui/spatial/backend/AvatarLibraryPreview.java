package com.shiroha.mmdskin.ui.spatial.backend;

import com.mojang.blaze3d.ProjectionType;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import com.shiroha.mmdskin.config.UIConstants;
import com.shiroha.mmdskin.renderer.integration.player.InventoryEntityRenderScope;
import com.shiroha.mmdskin.renderer.integration.player.InventoryRenderHelper;
import com.shiroha.mmdskin.ui.spatial.lumen.model.MenuBackend.PreviewTexture;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.PlayerModel;
import net.minecraft.client.model.geom.ModelLayers;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.state.PlayerRenderState;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.resources.PlayerSkin;
import net.minecraft.world.entity.player.PlayerModelPart;
import org.apache.logging.log4j.LogManager;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import static org.lwjgl.opengl.GL11.GL_LINEAR;

/** One selected avatar, rendered before NanoVG once per logical frame for desktop or both VR eyes. */
final class AvatarLibraryPreview implements AutoCloseable {
    private static final int WIDTH = 248, HEIGHT = 360;
    private final SpatialPreviewModel preview = new SpatialPreviewModel();
    private static final AvatarPreviewBounds SKIN_BOUNDS = new AvatarPreviewBounds(
            new Vector3f(0, -.5f, 0), new Vector3f(.55f, 1.04f, .28f));
    private final MenuRenderTarget target = new MenuRenderTarget(WIDTH * 2, HEIGHT * 2, GL_LINEAR);
    private String selected = "", status = "";
    private PreviewTexture image;
    private PlayerModel skinModel;
    private PlayerRenderState skinState;
    private boolean slim, failed;

    PreviewTexture image(String name) { return selected.equals(name) ? image : null; }
    String status() { return status; }

    void render(String name, float yaw) {
        if (!name.equals(selected)) {
            if (name.isEmpty() || name.equals(UIConstants.DEFAULT_MODEL_NAME)) preview.close();
            selected = name;
            image = null;
            failed = false;
        }
        if (name.isEmpty()) {
            if (target.texture() != null) target.close();
            return;
        }
        var mc = Minecraft.getInstance();
        if (failed || mc.player == null) return;
        try {
            boolean vanilla = name.equals(UIConstants.DEFAULT_MODEL_NAME);
            var model = vanilla ? null : preview.poll(name);
            if (!vanilla && model == null) {
                image = null;
                status = preview.status();
                return;
            }
            image = target.render(buffers -> {
                RenderSystem.setProjectionMatrix(new Matrix4f().setOrtho(0, WIDTH, 0, HEIGHT, -8192, 8192), ProjectionType.ORTHOGRAPHIC);
                RenderSystem.getModelViewStack().identity();
                var pose = new PoseStack();
                pose.mulPose((vanilla ? SKIN_BOUNDS : preview.bounds()).orbit(yaw, WIDTH, HEIGHT));
                if (vanilla) drawSkin(mc, pose, buffers);
                else {
                    try (var ignored = InventoryEntityRenderScope.enter(mc.player)) {
                        InventoryRenderHelper.renderWorkbench(mc.player, model.model,
                                mc.getDeltaTracker().getGameTimeDeltaPartialTick(false), pose, LightTexture.FULL_BRIGHT);
                    }
                }
                buffers.endBatch();
                return target.texture();
            });
            status = "";
        } catch (RuntimeException | LinkageError failure) {
            image = null;
            failed = true;
            status = "模型预览暂不可用";
            preview.close();
            target.close();
            LogManager.getLogger().warn("Unable to preview library avatar {}", name, failure);
        }
    }

    private void drawSkin(Minecraft mc, PoseStack pose, MultiBufferSource.BufferSource buffers) {
        var skin = mc.player.getSkin();
        boolean narrow = skin.model() == PlayerSkin.Model.SLIM;
        if (skinModel == null || slim != narrow) {
            slim = narrow;
            skinModel = new PlayerModel(mc.getEntityModels().bakeLayer(slim ? ModelLayers.PLAYER_SLIM : ModelLayers.PLAYER), slim);
            skinState = new PlayerRenderState();
        }
        var state = skinState;
        state.ageInTicks = mc.player.tickCount + mc.getDeltaTracker().getGameTimeDeltaPartialTick(false);
        state.showHat = mc.options.isModelPartEnabled(PlayerModelPart.HAT);
        state.showJacket = mc.options.isModelPartEnabled(PlayerModelPart.JACKET);
        state.showLeftSleeve = mc.options.isModelPartEnabled(PlayerModelPart.LEFT_SLEEVE);
        state.showRightSleeve = mc.options.isModelPartEnabled(PlayerModelPart.RIGHT_SLEEVE);
        state.showLeftPants = mc.options.isModelPartEnabled(PlayerModelPart.LEFT_PANTS_LEG);
        state.showRightPants = mc.options.isModelPartEnabled(PlayerModelPart.RIGHT_PANTS_LEG);
        skinModel.setupAnim(state);
        pose.scale(1, -1, -1);
        skinModel.renderToBuffer(pose, buffers.getBuffer(skinModel.renderType(skin.texture())), LightTexture.FULL_BRIGHT, OverlayTexture.NO_OVERLAY);
    }

    @Override public void close() {
        preview.close();
        target.close();
        selected = "";
        status = "";
        failed = false;
        image = null;
        skinModel = null;
        skinState = null;
    }
}
