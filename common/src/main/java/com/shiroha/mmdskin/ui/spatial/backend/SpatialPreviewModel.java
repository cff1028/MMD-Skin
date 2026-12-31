package com.shiroha.mmdskin.ui.spatial.backend;

import com.shiroha.mmdskin.asset.catalog.ModelInfo;
import com.shiroha.mmdskin.renderer.runtime.model.MMDModelManager;
import com.shiroha.mmdskin.renderer.runtime.model.opengl.PreparedPreviewModel;
import com.shiroha.mmdskin.renderer.runtime.model.opengl.PreparedPreviewModel.Measured;
import org.apache.logging.log4j.LogManager;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

final class SpatialPreviewModel implements AutoCloseable {
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "MMD-SpatialPreview");
        thread.setDaemon(true);
        thread.setPriority(Thread.NORM_PRIORITY - 1);
        return thread;
    });
    private String selected = "";
    private PendingPreview<Measured<AvatarPreviewBounds>> pending;
    private Measured<AvatarPreviewBounds> active;
    private boolean ready, failed;

    MMDModelManager.Model poll(String name) {
        if (!selected.equals(name)) {
            close();
            if (name == null || name.isEmpty()) return null;
            selected = name;
            pending = new PendingPreview<>(WORKER, cancelled -> {
                ModelInfo info = ModelInfo.findByFolderName(name);
                if (info == null) throw new IllegalArgumentException("Missing preview model " + name);
                return PreparedPreviewModel.prepare(info, cancelled, AvatarPreviewBounds::measure);
            }, loaded -> loaded.data().releaseData());
        }
        if (failed || selected.isEmpty()) return null;
        try {
            if (active == null) {
                active = pending.takeReady();
                if (active == null) return null;
                pending = null;
            }
            if (!ready) {
                ready = active.data().uploadNextFrame();
                if (!ready) return null;
            }
            var model = active.data().model();
            MMDModelManager.applyMaterialVisibility(model);
            return model;
        } catch (RuntimeException | LinkageError failure) {
            release();
            failed = true;
            LogManager.getLogger().warn("Unable to prepare menu preview for {}", name, failure);
            return null;
        }
    }

    String status() { return failed ? "模型预览暂不可用" : "正在载入模型…"; }
    AvatarPreviewBounds bounds() { return active.bounds(); }

    private void release() {
        if (pending != null) { pending.cancel(); pending = null; }
        if (active != null) {
            var data = active.data();
            active = null;
            try { data.releaseGraphics(); }
            finally { WORKER.execute(data::releaseData); }
        }
        ready = false;
    }

    @Override public void close() {
        release();
        selected = "";
        failed = false;
    }
}
