package com.shiroha.mmdskin.ui.spatial.lumen.ui;

/** Reversible progress shared by the visible geometry and its input regions. */
final class DisclosureMotion {
    private boolean open;
    private float phase, previous;

    DisclosureMotion(boolean open) { set(open, true); }

    void set(boolean open, boolean immediate) {
        this.open = open;
        if (immediate) {
            phase = open ? 1 : 0;
            previous = phase;
        }
    }

    void advance(float seconds, float duration, boolean immediate) {
        previous = value();
        if (immediate) phase = open ? 1 : 0;
        else if (seconds > 0 && Float.isFinite(seconds))
            phase = Math.clamp(phase + (open ? seconds : -seconds) / duration, 0, 1);
    }

    boolean open() { return open; }
    boolean moving() { return phase != (open ? 1 : 0); }
    float value() { return phase * phase * (3 - 2 * phase); }
    float previous() { return previous; }
    float between(float closed, float expanded) { return closed + (expanded - closed) * value(); }

    /** Maps a scroll anchor through sections whose heights change in this frame. */
    static final class Flow {
        private final float anchor;
        private float oldHeight;
        float height, offset;
        boolean changed;

        Flow(float scroll) { anchor = offset = scroll; }
        void fixed(float height) { resize(height, height); }
        void resize(float before, float after) {
            if (before != after) {
                changed = true;
                if (anchor > oldHeight) {
                    float fraction = before == 0 ? 1 : Math.min(1, (anchor - oldHeight) / before);
                    offset += (after - before) * fraction;
                }
            }
            oldHeight += before;
            height += after;
        }
    }
}
