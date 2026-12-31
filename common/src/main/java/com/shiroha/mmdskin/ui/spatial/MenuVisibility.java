package com.shiroha.mmdskin.ui.spatial;

final class MenuVisibility {
    static final double DURATION = .240;
    private static final float CLOSED_SCALE = .88f, PEAK_SCALE = 1.016f, PEAK_TIME = .68f;
    private double progress;
    private boolean opening;

    void setOpen(boolean open, boolean reducedMotion) {
        opening = open;
        if (reducedMotion) progress = open ? 1 : 0;
    }

    void advance(double seconds, boolean reducedMotion) {
        if (reducedMotion) progress = opening ? 1 : 0;
        else if (Double.isFinite(seconds) && seconds > 0) {
            double step = seconds / DURATION;
            progress = Math.clamp(progress + (opening ? step : -step), 0, 1);
        }
    }

    boolean closing() { return !opening; }
    boolean closed() { return !opening && progress == 0; }
    float opacity() { return smooth((float)progress); }

    float scale() {
        float t = (float)progress;
        if (t < PEAK_TIME)
            return CLOSED_SCALE + (PEAK_SCALE - CLOSED_SCALE) * smooth(t / PEAK_TIME);
        return PEAK_SCALE + (1 - PEAK_SCALE) * smooth((t - PEAK_TIME) / (1 - PEAK_TIME));
    }

    private static float smooth(float t) { return t * t * (3 - 2 * t); }
}
