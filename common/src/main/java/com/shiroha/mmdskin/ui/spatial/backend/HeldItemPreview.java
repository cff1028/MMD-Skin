package com.shiroha.mmdskin.ui.spatial.backend;

import com.mojang.blaze3d.ProjectionType;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import com.shiroha.mmdskin.renderer.integration.player.HandItemPreview;
import com.shiroha.mmdskin.renderer.integration.player.InventoryEntityRenderScope;
import com.shiroha.mmdskin.renderer.integration.player.InventoryRenderHelper;
import com.shiroha.mmdskin.renderer.integration.player.ItemRenderHelper;
import com.shiroha.mmdskin.renderer.runtime.model.MMDModelManager;
import com.shiroha.mmdskin.ui.spatial.lumen.model.MenuBackend.PreviewTexture;
import com.shiroha.mmdskin.ui.spatial.lumen.model.WorkbenchCamera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.world.item.ItemStack;
import org.apache.logging.log4j.LogManager;
import org.joml.Matrix4f;

import static org.lwjgl.opengl.GL11.GL_LINEAR;

/** Desktop workbench only. Its model has its own idle animation, bones and first-person mask. */
final class HeldItemPreview implements AutoCloseable {
    private final SpatialPreviewModel preview = new SpatialPreviewModel();
    private static final String[] NECK_OR_HEAD = {"首", "neck", "Neck", "頭", "head", "Head", "あたま"};
    private final MenuRenderTarget target = new MenuRenderTarget(WorkbenchCamera.WIDTH * 2, WorkbenchCamera.HEIGHT * 2, GL_LINEAR);
    private long boundsHandle;
    private PreviewTexture image;
    private String status = "";
    private HandItemPreview failedSample;
    private boolean modelFailed;
    private String shownModel = "";

    PreviewTexture image(String model) { return shownModel.equals(model) ? image : null; }
    String status() { return status; }

    void render(String name, HandItemPreview sample, WorkbenchCamera camera) {
        var mc = Minecraft.getInstance();
        var player = mc.player;
        image = null;
        if (player == null) return;
        shownModel = name;
        var model = preview.poll(name);
        if (model == null) {
            status = preview.status();
            return;
        }
        long handle = model.model.getModelHandle();
        if (boundsHandle != handle) {
            // Keep the private instance's neck and head at rest even with a custom idle VMD.
            for (String bone : NECK_OR_HEAD) if (model.model.setLayerBoneExclude(0, bone)) break;
            boundsHandle = handle;
            failedSample = null;
            modelFailed = false;
        }
        if (modelFailed) return;
        boolean skipSample = failedSample != null && sample != null && sample.arm() == failedSample.arm()
                && ItemStack.isSameItemSameComponents(sample.stack(), failedSample.stack())
                && sample.transform().equals(failedSample.transform());
        HandItemPreview visible = skipSample ? null : sample;
        try {
            image = target.render(buffers -> {
                draw(player, model, visible, camera, buffers);
                return target.texture();
            });
            if (!skipSample) failedSample = null;
            status = skipSample ? "此物品暂时无法预览，可更换样品" : "";
        } catch (RuntimeException | LinkageError failure) {
            // A custom item can fail midway through a batch. Start with fresh buffers and keep
            // showing the avatar alone on the next frame if the item renderer was responsible.
            target.close();
            failedSample = visible;
            modelFailed = visible == null;
            status = modelFailed ? "模型预览暂不可用" : "此物品暂时无法预览，可更换样品";
            LogManager.getLogger().warn("Unable to draw desktop preview of {} with {}", name, visible, failure);
        }
    }

    private void draw(LocalPlayer player, MMDModelManager.Model model, HandItemPreview sample, WorkbenchCamera camera,
                      MultiBufferSource.BufferSource buffers) {
        float clipDepth = 8192;
        RenderSystem.setProjectionMatrix(new Matrix4f().setOrtho(0, WorkbenchCamera.WIDTH, 0,
                WorkbenchCamera.HEIGHT, -clipDepth, clipDepth), ProjectionType.ORTHOGRAPHIC);
        RenderSystem.getModelViewStack().identity();
        var pose = new PoseStack();
        pose.mulPose(preview.bounds().view(camera));
        float partialTick = Minecraft.getInstance().getDeltaTracker().getGameTimeDeltaPartialTick(false);
        try (var ignored = InventoryEntityRenderScope.enter(player)) {
            InventoryRenderHelper.renderWorkbench(player, model.model, partialTick, pose, LightTexture.FULL_BRIGHT);
            ItemRenderHelper.renderWorkbenchItem(player, model, pose, buffers, LightTexture.FULL_BRIGHT, sample);
            buffers.endBatch();
        }
    }

    @Override public void close() {
        preview.close();
        target.close();
        image = null;
        boundsHandle = 0;
        modelFailed = false;
        failedSample = null;
        shownModel = "";
    }
}
