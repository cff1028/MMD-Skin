package com.shiroha.mmdskin.renderer.runtime.model.opengl;

import com.shiroha.mmdskin.NativeFunc;
import com.shiroha.mmdskin.asset.catalog.ModelInfo;
import com.shiroha.mmdskin.renderer.runtime.animation.MMDAnimManager;
import com.shiroha.mmdskin.renderer.runtime.model.MMDModelManager;
import com.shiroha.mmdskin.renderer.runtime.model.shared.VrmMaterial;
import com.shiroha.mmdskin.renderer.runtime.model.shared.VrmPreviewPipeline;
import com.shiroha.mmdskin.renderer.runtime.model.shared.VrmModelRenderer;
import org.apache.logging.log4j.LogManager;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import java.util.function.LongFunction;

/** Animated, independently skinned preview. Only an accepted result ever allocates GL resources. */
public final class PreparedPreviewModel {
    private static final VrmPreviewPipeline PIPELINE = new VrmPreviewPipeline();
    private static boolean shadersWarmed;
    private static volatile boolean vrmShaderAvailable;
    private final MMDModelOpenGL mesh = new MMDModelOpenGL();
    private final ModelUploadPlan uploads = new ModelUploadPlan();
    private final PreviewTextures textures = new PreviewTextures();
    private MMDModelManager.Model model;

    public static void warmShaders() {
        if (shadersWarmed) return;
        shadersWarmed = true;
        try {
            vrmShaderAvailable = PIPELINE.warm();
        } catch (RuntimeException | LinkageError failed) {
            PIPELINE.close();
            LogManager.getLogger().warn("Preparing VRM menu material pipeline", failed);
        }
        try {
            MMDModelOpenGLRenderer.initializeToonShaderIfNeeded();
            if (!MMDModelOpenGL.isShaderInited && MMDModelOpenGL.isMMDShaderEnabled) MMDModelOpenGL.InitShader();
        } catch (RuntimeException | LinkageError failed) {
            LogManager.getLogger().warn("Preparing menu preview shaders", failed);
        }
    }

    public static void releaseShader() {
        PIPELINE.close();
        shadersWarmed = false;
        vrmShaderAvailable = false;
    }

    public record Measured<B>(PreparedPreviewModel data, B bounds) {}

    public static <B> Measured<B> prepare(ModelInfo info, BooleanSupplier cancelled, LongFunction<B> measure) {
        var preview = new PreparedPreviewModel();
        try {
            B bounds = preview.prepareAssets(info, cancelled, measure);
            return new Measured<>(preview, bounds);
        } catch (RuntimeException | Error failure) {
            preview.releaseData();
            throw failure;
        }
    }

    private <B> B prepareAssets(ModelInfo info, BooleanSupplier cancelled, LongFunction<B> measure) {
        NativeFunc nf = NativeFunc.GetInst();
        String path = info.getModelFilePath(), dir = info.getFolderPath();
        long handle = info.isVRM() ? nf.LoadModelVRM(path, dir, 3) :
                info.isPMD() ? nf.LoadModelPMD(path, dir, 3) : nf.LoadModelPMX(path, dir, 3);
        if (handle == 0) throw new IllegalArgumentException("Could not load preview " + path);
        mesh.applyBaseState(handle, dir, null);
        if (cancelled.getAsBoolean()) throw new CancellationException();
        model = MMDModelManager.createPreviewWrapper(info.getFolderName(), mesh);
        model.loadModelProperties(false);
        // Frame the same rest geometry as the inventory renderer, before applying the idle pose.
        B bounds = measure.apply(handle);
        // Warm the initial pose and CPU skinning buffers on the private handle before it is published.
        nf.UpdateModel(handle, 0);
        uploads.once(PreparedPreviewModel::warmShaders);
        MMDModelOpenGLFactory.prepareGeometry(mesh, uploads);
        if (cancelled.getAsBoolean()) throw new CancellationException();
        if (info.isVRM()) prepareVrm(nf, handle);
        else for (var material : mesh.mats) textures.request(material.texturePath, false, false);
        if (Files.isRegularFile(Path.of(mesh.lightMapMaterial.texturePath)))
            textures.request(mesh.lightMapMaterial.texturePath, false, false);
        textures.prepare(nf, uploads, cancelled);
        if (!info.isVRM()) uploads.add(new ModelUploadPlan.Step() {
            private int next;
            public boolean advance(int maxBytes) {
                int end = Math.min(mesh.mats.length, next + 64);
                while (next < end) {
                    var material = mesh.mats[next++];
                    material.tex = textures.texture(material.texturePath, false);
                    material.hasAlpha = textures.hasAlpha(material.texturePath);
                }
                return next == mesh.mats.length;
            }
        });
        uploads.once(() -> {
            var light = mesh.lightMapMaterial;
            light.tex = textures.texture(light.texturePath, false);
            light.hasAlpha = textures.hasAlpha(light.texturePath);
            MMDModelOpenGLFactory.ensureLightMap(mesh);
        });
        return bounds;
    }

    private void prepareVrm(NativeFunc nf, long handle) {
        var parsed = new VrmMaterial[mesh.mats.length];
        var source = new String[parsed.length];
        for (int i = 0; i < parsed.length; i++) {
            source[i] = nf.GetVrmMaterialJson(handle, i);
            var material = parsed[i] = VrmMaterial.fromJson(source[i]);
            if (material == null) continue;
            if (!vrmShaderAvailable) textures.request(material.textures[0].path, false, false);
            for (int slot = 0; slot < material.textures.length; slot++)
                textures.request(material.textures[slot].path, VrmModelRenderer.isSrgbSlot(slot), true);
        }
        uploads.once(() -> mesh.vrmMaterialRenderer().usePreparedPreview(textures, source, parsed, PIPELINE));
    }

    public boolean uploadNextFrame() { return uploads.advanceFrame(); }
    public MMDModelManager.Model model() { return model; }

    /** Render thread, also valid halfway through uploading. */
    public void releaseGraphics() {
        mesh.releasePreviewGraphics();
        textures.releaseGraphics();
    }

    /** Worker thread, after the render thread relinquishes ownership or before any upload. */
    public void releaseData() {
        textures.releasePixels();
        MMDAnimManager.DeleteModel(mesh);
        if (model != null) model.entityData.dispose();
        mesh.releasePreviewData();
    }
}
