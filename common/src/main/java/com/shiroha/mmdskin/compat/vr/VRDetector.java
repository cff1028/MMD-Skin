package com.shiroha.mmdskin.compat.vr;

public final class VRDetector {
    private static volatile Boolean available;

    private VRDetector() {
    }

    public static boolean isAvailable() {
        if (available == null) {
            synchronized (VRDetector.class) {
                if (available == null) {
                    available = detect();
                }
            }
        }
        return available;
    }

    private static boolean detect() {
        return VivecraftReflectionBridge.isAvailable();
    }
}
