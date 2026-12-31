package com.shiroha.mmdskin.compat.vr.mirror;

/** Outer game-render clock, independent of additional reflected world passes. */
public final class DesktopMirrorFrame {
    private static long frame;
    private DesktopMirrorFrame() {}
    public static void begin() { frame++; }
    public static long current() { return frame; }

    /** Each native model consumes at most one pose update, whichever world/mirror pass comes first. */
    public static final class Pose {
        private long previous = Long.MIN_VALUE;
        public boolean consume(long current) {
            if (previous == current) return false;
            previous = current; return true;
        }
    }
}
