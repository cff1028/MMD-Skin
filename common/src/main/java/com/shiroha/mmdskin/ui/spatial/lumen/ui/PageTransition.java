package com.shiroha.mmdskin.ui.spatial.lumen.ui;

import java.util.ArrayList;
import java.util.List;

/** Offsets are fractions of the distance from the centre of the page to one edge. */
final class PageTransition {
    static final float ENTER_SECONDS = .280f, EXIT_SECONDS = .160f;
    private final List<Layer> visible = new ArrayList<>();
    private Layer selected;

    PageTransition(int initial) { snapTo(initial); }

    void snapTo(int index) {
        if (selected != null && selected.index == index && !moving()) return;
        visible.clear();
        selected = new Layer(index, 0, 1);
        visible.add(selected);
    }

    void select(int index) {
        if (selected.index == index) return;
        int direction = Integer.compare(index, selected.index);
        Layer returning = null;
        for (var iterator = visible.iterator(); iterator.hasNext();) {
            Layer layer = iterator.next();
            if (layer.index == index) returning = layer;
            else if (layer.opacity == 0) iterator.remove();
            else layer.aim(layer.offset, 0, EXIT_SECONDS);
        }
        if (returning == null) {
            returning = new Layer(index, direction * .2f, 0);
            visible.add(returning);
        }
        selected = returning;
        selected.aim(0, 1, ENTER_SECONDS);
    }

    void advance(float seconds) {
        if (!moving() || !Float.isFinite(seconds) || seconds <= 0) return;
        for (var iterator = visible.iterator(); iterator.hasNext();) {
            Layer layer = iterator.next();
            layer.advance(seconds);
            if (layer != selected && layer.opacity == 0) iterator.remove();
        }
    }

    boolean moving() { return visible.size() > 1 || selected.duration > 0; }
    Layer selected() { return selected; }
    List<Layer> layers() { return visible; }

    static final class Layer {
        final int index;
        float offset, opacity;
        private float startX, startAlpha, endX, endAlpha, elapsed, duration;

        private Layer(int index, float offset, float opacity) {
            this.index = index;
            this.offset = this.endX = offset;
            this.opacity = this.endAlpha = opacity;
        }

        private void aim(float x, float alpha, float seconds) {
            if (endX == x && endAlpha == alpha) return;
            startX = offset;
            startAlpha = opacity;
            endX = x;
            endAlpha = alpha;
            elapsed = 0;
            duration = offset == x && opacity == alpha ? 0 : seconds;
        }

        private void advance(float seconds) {
            if (duration == 0) return;
            elapsed += seconds;
            if (elapsed >= duration) {
                offset = endX;
                opacity = endAlpha;
                duration = 0;
                return;
            }
            float t = elapsed / duration;
            float smooth = t * t * (3 - 2 * t);
            float easeOut = 1 - (1 - t) * (1 - t) * (1 - t);
            offset = startX + (endX - startX) * easeOut;
            // Let the arriving content become legible before the shorter exit has finished.
            opacity = startAlpha + (endAlpha - startAlpha) * (endAlpha == 1 ? 1 - (1 - t) * (1 - t) : smooth);
        }
    }
}
