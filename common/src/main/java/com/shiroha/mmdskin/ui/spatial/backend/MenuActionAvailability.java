package com.shiroha.mmdskin.ui.spatial.backend;

/** Saved preferences remain editable; only actions requiring live VR hardware are guarded. */
final class MenuActionAvailability {
    private MenuActionAvailability() {}
    static boolean enabled(String id, boolean vrAvailable) {
        if (vrAvailable) return true;
        return switch (id) {
            case "calibration.start", "workbench.capture", "vr.recenter",
                 "native.vr_calibration", "native.controller_debug", "native.vive.controls",
                 "vive.RESET_ORIGIN", "vive.CALIBRATE_HEIGHT", "vive.FBT_CALIBRATION" -> false;
            default -> true;
        };
    }
}
