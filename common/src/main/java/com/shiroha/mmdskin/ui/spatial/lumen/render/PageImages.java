package com.shiroha.mmdskin.ui.spatial.lumen.render;

import java.util.ArrayList;
import java.util.List;

import static org.lwjgl.nanovg.NanoVG.*;
import static org.lwjgl.nanovg.NanoVGGL3.nvglImageHandle;
import static org.lwjgl.opengl.GL33C.*;

/** Transparent snapshots of the page body. All visible pages share one stencil attachment. */
public final class PageImages implements AutoCloseable {
    private final Canvas canvas;
    private final List<Image> images = new ArrayList<>();
    private final int[] viewport = new int[4];
    private int framebuffer, stencil, width, height;

    private static final class Image {
        final int handle;
        int page = -1;
        boolean used;
        Image(int handle) { this.handle = handle; }
    }

    PageImages(Canvas canvas) { this.canvas = canvas; }

    /** Keep the last displayed composition, including any unfinished fade, without copying pixels. */
    public boolean freeze(int page, int snapshot) {
        Image source = find(page);
        if (source == null) return false;
        Image previous = find(snapshot);
        if (previous != null) previous.page = -1;
        source.page = snapshot;
        return true;
    }

    /** Called at the root of a NanoVG frame, with no enclosing transform or scissor. */
    public void capture(int page, float x, float y, float w, float h, Runnable paint) {
        long vg = canvas.vg;
        glGetIntegerv(GL_VIEWPORT, viewport);
        float ratio = (float) viewport[2] / Canvas.WIDTH;
        int targetWidth = Math.max(1, Math.round(w * ratio)), targetHeight = Math.max(1, Math.round(h * ratio));
        int previousFramebuffer = glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING);
        nvgEndFrame(vg);
        try {
            boolean resized = width != targetWidth || height != targetHeight;
            if (resized) resize(targetWidth, targetHeight);
            Image image = acquire(page);
            glBindFramebuffer(GL_DRAW_FRAMEBUFFER, framebuffer);
            glFramebufferTexture2D(GL_DRAW_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, nvglImageHandle(vg, image.handle), 0);
            if (resized && glCheckFramebufferStatus(GL_DRAW_FRAMEBUFFER) != GL_FRAMEBUFFER_COMPLETE)
                throw new IllegalStateException("Incomplete menu page framebuffer");
            glViewport(0, 0, width, height);
            glStencilMask(0xff);
            glClearColor(0, 0, 0, 0);
            glClearStencil(0);
            glClear(GL_COLOR_BUFFER_BIT | GL_STENCIL_BUFFER_BIT);
            nvgBeginFrame(vg, w, h, ratio);
            try {
                canvas.translate(-x, -y);
                paint.run();
                nvgEndFrame(vg);
            } catch (RuntimeException | Error failure) {
                nvgCancelFrame(vg);
                throw failure;
            }
        } finally {
            glBindFramebuffer(GL_DRAW_FRAMEBUFFER, previousFramebuffer);
            glViewport(viewport[0], viewport[1], viewport[2], viewport[3]);
            nvgBeginFrame(vg, Canvas.WIDTH, Canvas.HEIGHT, ratio);
        }
    }

    public void draw(int page, float x, float y, float w, float h, float opacity) {
        Image image = find(page);
        if (image == null) return;
        image.used = true;
        if (opacity > 0) {
            canvas.save();
            canvas.alpha(opacity);
            canvas.paintImage(image.handle, x, y, w, h, 0, w, h);
            canvas.restore();
        }
    }

    /**
     * Blend directly into the live capture. Both images are premultiplied, including their scroll masks.
     */
    public void crossfadeFrom(int snapshot, float x, float y, float w, float h, float progress) {
        Image image = find(snapshot);
        if (image == null || progress >= 1) return;
        image.used = true;
        canvas.save();
        nvgGlobalCompositeOperation(canvas.vg, NVG_DESTINATION_OUT);
        canvas.alpha(1 - progress);
        canvas.fill(x - 1, y - 1, w + 2, h + 2, 0, 0xFFFFFFFF);
        nvgGlobalCompositeOperation(canvas.vg, NVG_LIGHTER);
        canvas.paintImage(image.handle, x, y, w, h, 0, w, h);
        canvas.restore();
    }

    private Image find(int page) {
        for (Image image : images) {
            if (image.page == page) return image;
        }
        return null;
    }

    private Image acquire(int page) {
        Image free = null;
        for (Image image : images) {
            if (image.page == page) return image;
            if (image.page < 0) free = image;
        }
        if (free == null) {
            // A null native pixel pointer allocates the texture without uploading a CPU buffer.
            int handle = nnvgCreateImageRGBA(canvas.vg, width, height, NVG_IMAGE_FLIPY | NVG_IMAGE_PREMULTIPLIED, 0L);
            if (handle == 0) throw new IllegalStateException("Cannot allocate a menu page image");
            free = new Image(handle);
            images.add(free);
        }
        free.page = page;
        return free;
    }

    private void resize(int w, int h) {
        close();
        width = w;
        height = h;
        framebuffer = glGenFramebuffers();
        stencil = glGenRenderbuffers();
        glBindFramebuffer(GL_DRAW_FRAMEBUFFER, framebuffer);
        glBindRenderbuffer(GL_RENDERBUFFER, stencil);
        glRenderbufferStorage(GL_RENDERBUFFER, GL_STENCIL_INDEX8, w, h);
        glFramebufferRenderbuffer(GL_DRAW_FRAMEBUFFER, GL_STENCIL_ATTACHMENT, GL_RENDERBUFFER, stencil);
    }

    /** Keep one reusable image between interactions. Release extras after NanoVG has submitted them. */
    void finishFrame() {
        boolean keptSpare = false;
        for (var iterator = images.iterator(); iterator.hasNext();) {
            Image image = iterator.next();
            if (!image.used) {
                image.page = -1;
                if (keptSpare) {
                    nvgDeleteImage(canvas.vg, image.handle);
                    iterator.remove();
                }
                keptSpare = true;
            }
            image.used = false;
        }
    }

    @Override public void close() {
        if (framebuffer != 0) glDeleteFramebuffers(framebuffer);
        if (stencil != 0) glDeleteRenderbuffers(stencil);
        for (Image image : images) nvgDeleteImage(canvas.vg, image.handle);
        images.clear();
        framebuffer = stencil = width = height = 0;
    }
}
