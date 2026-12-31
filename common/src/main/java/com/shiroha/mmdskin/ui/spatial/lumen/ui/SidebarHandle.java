package com.shiroha.mmdskin.ui.spatial.lumen.ui;

import com.shiroha.mmdskin.ui.spatial.lumen.render.Canvas;
import org.lwjgl.system.MemoryStack;

import static org.lwjgl.nanovg.NanoVG.*;

final class SidebarHandle {
    static final float SIZE = 44, HIT_SIZE = 48;
    private static final float CORNER_RADIUS = 12;

    private SidebarHandle() {}

    static float offset(float drawerWidth, float size) {
        return Math.max(0, drawerWidth - size);
    }

    static float cornerProgress(float drawerWidth) {
        float t = Math.clamp(drawerWidth / SIZE, 0, 1);
        return t * t * (3 - 2 * t);
    }

    static void draw(Canvas c, float panelLeft, float top, float drawerWidth, float openness,
                     int fill, int border, int ink) {
        float x = panelLeft + offset(drawerWidth, SIZE);
        float bottomLeft = CORNER_RADIUS * cornerProgress(drawerWidth);
        float bottomRight = CORNER_RADIUS - bottomLeft;
        float clipLeft = Math.max(panelLeft + 1, x);
        c.save();
        c.clip(clipLeft, top + .5f, x + SIZE - clipLeft, SIZE - .5f);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            // Extend the top behind the fixed header so its shared border is drawn once.
            nvgBeginPath(c.vg);
            nvgRoundedRectVarying(c.vg, x, top - 2, SIZE, SIZE + 2, 0, 0, bottomRight, bottomLeft);
            nvgFillColor(c.vg, Canvas.color(stack, fill));
            nvgFill(c.vg);
            nvgBeginPath(c.vg);
            nvgRoundedRectVarying(c.vg, x + .5f, top - 2, SIZE - 1, SIZE + 1.5f,
                    0, 0, Math.max(0, bottomRight - .5f), Math.max(0, bottomLeft - .5f));
            nvgStrokeColor(c.vg, Canvas.color(stack, border));
            nvgStrokeWidth(c.vg, 1);
            nvgStroke(c.vg);
        }
        Art.sidebarToggleIcon(c, x + 12, top + 12, 20, openness, ink);
        c.restore();
    }
}
