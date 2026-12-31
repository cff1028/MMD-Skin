package com.shiroha.mmdskin.ui.spatial.backend;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class MenuActionAvailabilityTest {
    @Test void desktopBlocksTrackedActionsButKeepsSavedPreferencesAndEditors() {
        for(String id:new String[]{"calibration.start","workbench.capture","vr.recenter",
                "native.vr_calibration","native.controller_debug","native.vive.controls","vive.RESET_ORIGIN","vive.CALIBRATE_HEIGHT","vive.FBT_CALIBRATION"}) {
            assertFalse(MenuActionAvailability.enabled(id,false),id);
            assertTrue(MenuActionAvailability.enabled(id,true),id);
        }
        for(String id:new String[]{"mirror.mode","workbench.value","workbench.save-calibration","workbench.save-item",
                "native.controls","native.vive.all","mmd.vrEnabled","model.vrFingerTrackingEnabled","vive.WORLD_SCALE"})
            assertTrue(MenuActionAvailability.enabled(id,false),id);
    }
}
