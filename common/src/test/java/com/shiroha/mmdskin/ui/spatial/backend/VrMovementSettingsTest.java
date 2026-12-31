package com.shiroha.mmdskin.ui.spatial.backend;

import com.shiroha.mmdskin.config.ConfigData;
import com.shiroha.mmdskin.ui.spatial.lumen.model.Setting;
import com.shiroha.mmdskin.ui.spatial.lumen.model.SettingsCatalog;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class VrMovementSettingsTest {
    @Test void catalogOptionsResolveToActualPersistentGlobalFields() throws Exception {
        ConfigData defaults = new ConfigData();
        for (String id : new String[]{"vr.flightAnimation", "vr.swimmingAnimation", "vr.flightMaxTilt"}) {
            Setting setting = SettingsCatalog.find(id);
            String canonical = GameMenuBackend.canonicalSettingId(id);
            assertTrue(canonical.startsWith("mmd."));
            var field = ConfigData.class.getField(canonical.substring("mmd.".length()));
            assertEquals(ConfigData.class.getName() + "#" + field.getName(), setting.source());
            if (setting.kind() == Setting.Kind.TOGGLE) {
                assertEquals(field.get(defaults), setting.defaultValue());
            } else {
                assertEquals(field.getFloat(defaults), ((Number)setting.defaultValue()).doubleValue(), 1e-7);
            }
            assertEquals(canonical, GameMenuBackend.canonicalSettingId(canonical));
        }
    }

    @Test void tiltSliderKeepsTheFullOriginalRangeWithOnePercentSteps() {
        Setting setting = SettingsCatalog.find("vr.flightMaxTilt");
        assertEquals(0, setting.min());
        assertEquals(1, setting.max());
        assertEquals(.01, setting.step());
        assertEquals(.25, setting.defaultValue());
        assertEquals(0.0, setting.normalize(-1));
        assertEquals(1.0, setting.normalize(2));
        assertEquals(.13, setting.normalize(.134));
        assertThrows(IllegalArgumentException.class, () -> setting.normalize(Double.NaN));
    }
}
