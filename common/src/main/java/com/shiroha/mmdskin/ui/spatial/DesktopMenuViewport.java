package com.shiroha.mmdskin.ui.spatial;

import com.shiroha.mmdskin.ui.spatial.lumen.ui.SurfaceSpec;
import org.joml.Matrix4f;

/** The same GUI-coordinate rectangle drives both desktop drawing and pointer hit testing. */
public record DesktopMenuViewport(float left, float top, float width, float height, float scale,
                                  int screenWidth, int screenHeight, SurfaceSpec surface) {
    public static DesktopMenuViewport fit(int screenWidth, int screenHeight, SurfaceSpec surface) {
        return fit(screenWidth, screenHeight, surface, 1);
    }

    public static DesktopMenuViewport fit(int screenWidth, int screenHeight, SurfaceSpec surface, float animationScale) {
        int w = Math.max(1, screenWidth), h = Math.max(1, screenHeight);
        float scale = fittedScale(w, h, surface) * animationScale;
        return centered(w, h, surface, surface.width() * scale, surface.height() * scale);
    }

    static DesktopMenuViewport transitioning(int screenWidth, int screenHeight, SurfaceSpec surface,
                                              float detailAmount, float openingScale) {
        int w = Math.max(1, screenWidth), h = Math.max(1, screenHeight);
        var wrist = SurfaceSpec.wrist();
        var detail = SurfaceSpec.detail();
        float small = fittedScale(w, h, wrist), large = fittedScale(w, h, detail);
        float width = Math.fma(detail.width() * large - wrist.width() * small, detailAmount, wrist.width() * small);
        float height = Math.fma(detail.height() * large - wrist.height() * small, detailAmount, wrist.height() * small);
        return centered(w, h, surface, width * openingScale, height * openingScale);
    }

    private static float fittedScale(int w, int h, SurfaceSpec surface) {
        float fraction = surface.anchor() == SurfaceSpec.Anchor.RIGHT_HAND ? .7f : .8f;
        return fraction * Math.min(w * .94f / surface.width(), h * .92f / surface.height());
    }

    private static DesktopMenuViewport centered(int w, int h, SurfaceSpec surface, float width, float height) {
        return new DesktopMenuViewport((w - width) / 2, (h - height) / 2, width, height,
                width / surface.width(), w, h, surface);
    }

    // The two axes have different scales while the aspect ratio is changing.
    public float logicalX(double x) { return surface.x() + ((float)x - left) / scale; }
    public float logicalY(double y) { return surface.y() + ((float)y - top) * surface.height() / height; }

    public Matrix4f projection() {
        return new Matrix4f().translation((left + width / 2) * 2 / screenWidth - 1,
                1 - (top + height / 2) * 2 / screenHeight, 0)
                .scale(width * 2 / screenWidth, height * 2 / screenHeight, 1);
    }
}
