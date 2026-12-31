package com.shiroha.mmdskin.config;

import com.shiroha.mmdskin.ui.spatial.lumen.model.SettingsCatalog;
import com.shiroha.mmdskin.ui.spatial.lumen.model.SettingsSections;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class DesktopPoseConfigTest {
    @TempDir Path directory;
    @AfterEach void clearProvider() { ConfigManager.init(null); }

    @Test void oldVrEnabledConfigurationDoesNotOptDesktopPlayersIn() throws Exception {
        Files.writeString(directory.resolve("config.json"), "{\"vrEnabled\":true}");
        ConfigData loaded = ConfigData.load(directory);
        assertTrue(loaded.vrEnabled);
        assertFalse(loaded.desktopVrPoseEnabled);
        assertFalse(new IVRConfig() {}.isDesktopVRPoseEnabled());
        assertFalse(ConfigManager.isDesktopVRPoseEnabled());
    }

    @Test void desktopPreferencePersistsIndependentlyOfVrIntegration() {
        ConfigData data = new ConfigData();
        data.desktopVrPoseEnabled = true;
        ConfigData edited = new ConfigData();
        data.copyTo(edited);
        edited.save(directory);
        ConfigData loaded = ConfigData.load(directory);
        ConfigManager.init(new AbstractMmdSkinConfig(loaded) {});
        assertTrue(ConfigManager.isDesktopVRPoseEnabled());
        assertFalse(ConfigManager.isVREnabled());
        loaded.desktopVrPoseEnabled = false;
        assertFalse(ConfigManager.isDesktopVRPoseEnabled());
        assertTrue(data.desktopVrPoseEnabled);
    }

    @Test void menuAndNativeConfigurationShareTheSameOption() {
        var setting = SettingsCatalog.find("mmd.desktopVrPoseEnabled");
        assertNotNull(setting);
        assertEquals(false, setting.defaultValue());
        assertEquals(ConfigData.class.getName() + "#desktopVrPoseEnabled", setting.source());
        assertEquals("VR 联动设置", SettingsSections.mmd("mmd.", "desktopVrPoseEnabled"));
    }
}
