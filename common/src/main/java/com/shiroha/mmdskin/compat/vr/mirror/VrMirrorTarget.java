package com.shiroha.mmdskin.compat.vr.mirror;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.shiroha.mmdskin.compat.vr.VrGlCompat;
import org.lwjgl.opengl.GL11;

/** Allocate with resize only after the owner can release a partially created framebuffer. */
public final class VrMirrorTarget extends RenderTarget {
    private final float[] clearColor = new float[4];
    private VrMirrorTarget outline;

    public VrMirrorTarget() { super(true); }

    /** The two eyes can request different sizes every frame. Keep the outline with its eye. */
    public RenderTarget outlineTarget() {
        if (outline == null) {
            outline = new VrMirrorTarget();
            outline.setClearColor(0, 0, 0, 0);
            try {
                outline.resize(width, height);
            } catch (RuntimeException | LinkageError failure) {
                try { outline.destroyBuffers(); }
                catch (RuntimeException | LinkageError cleanup) { failure.addSuppressed(cleanup); }
                outline = null;
                throw failure;
            }
        }
        return outline;
    }

    boolean ownsFramebuffer(int id) {
        return id > 0 && (id == frameBufferId || outline != null && id == outline.frameBufferId);
    }

    // RenderTarget.resize calls this before allocating its replacement attachments.
    @Override public void destroyBuffers() {
        try {
            if (outline != null) outline.destroyBuffers();
        } finally {
            outline = null;
            super.destroyBuffers();
        }
    }

    @Override public void setClearColor(float red, float green, float blue, float alpha) {
        super.setClearColor(red, green, blue, alpha);
        clearColor[0] = red;
        clearColor[1] = green;
        clearColor[2] = blue;
        clearColor[3] = alpha;
    }

    /** Preserve Vivecraft's active eye viewport and use whichever depth-clear entry point exists. */
    @Override public void clear() {
        bindWrite(false);
        RenderSystem.clearColor(clearColor[0], clearColor[1], clearColor[2], clearColor[3]);
        VrGlCompat.clearDepth(1);
        RenderSystem.clear(GL11.GL_COLOR_BUFFER_BIT | GL11.GL_DEPTH_BUFFER_BIT);
        unbindWrite();
    }
}
