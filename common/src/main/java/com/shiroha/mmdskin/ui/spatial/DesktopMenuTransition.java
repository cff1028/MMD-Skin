package com.shiroha.mmdskin.ui.spatial;

import com.shiroha.mmdskin.ui.spatial.lumen.ui.SurfaceSpec;

final class DesktopMenuTransition {
    private static final double DURATION = .210, PEAK_TIME = .1435, FADE_TIME = .147;
    private double elapsed = DURATION;
    private double size = 1, start = 1, target = 1, velocity, initialVelocity;

    void select(SurfaceSpec surface, boolean immediate) {
        target = surface.anchor() == SurfaceSpec.Anchor.RIGHT_HAND ? 0 : 1;
        if (immediate) {
            settle();
        } else {
            start = size;
            initialVelocity = velocity;
            elapsed = 0;
        }
    }

    void advance(double seconds, boolean reducedMotion) {
        if (reducedMotion) { settle(); return; }
        if (elapsed >= DURATION || !Double.isFinite(seconds) || seconds <= 0) return;
        elapsed += seconds;
        if (elapsed >= DURATION) { settle(); return; }
        double peak = target + (target - start) * .03;
        if (elapsed < PEAK_TIME) {
            // Cubic Hermite interpolation carries the on-screen velocity through a reversal.
            double t = elapsed / PEAK_TIME, rest = 1 - t;
            size = start + (peak - start) * smooth(t) + initialVelocity * PEAK_TIME * t * rest * rest;
            velocity = (peak - start) * 6 * t * rest / PEAK_TIME + initialVelocity * rest * (1 - 3 * t);
        } else {
            double tail = DURATION - PEAK_TIME, t = (elapsed - PEAK_TIME) / tail;
            size = peak + (target - peak) * smooth(t);
            velocity = (target - peak) * 6 * t * (1 - t) / tail;
        }
    }

    float detailAmount() { return (float)size; }
    float contentMix() { return (float)smooth(Math.min(1, elapsed / FADE_TIME)); }

    private void settle() {
        start = size = target;
        velocity = initialVelocity = 0;
        elapsed = DURATION;
    }

    private static double smooth(double t) { return t * t * (3 - 2 * t); }
}
