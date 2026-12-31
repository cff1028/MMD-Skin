package com.shiroha.mmdskin.config;

import com.shiroha.mmdskin.ui.spatial.lumen.model.SettingsCatalog;
import com.shiroha.mmdskin.ui.spatial.lumen.model.SettingsSections;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class DesktopMirrorConfigTest {
    @TempDir Path directory;
    @AfterEach void clearProvider() { ConfigManager.init(null); }

    @Test void oldConfigurationsKeepTheHoldKeyGateUntilExplicitlyEnabled() throws Exception {
        Files.writeString(directory.resolve("config.json"), "{\"desktopVrPoseEnabled\":true}");
        ConfigData loaded = ConfigData.load(directory);
        assertFalse(loaded.desktopMirrorDirectInteraction);
        assertFalse(ConfigManager.isDesktopMirrorDirectInteraction());
        ConfigManager.init(new AbstractMmdSkinConfig(loaded) {});
        assertFalse(ConfigManager.isDesktopMirrorDirectInteraction());
        loaded.desktopMirrorDirectInteraction = true;
        assertTrue(ConfigManager.isDesktopMirrorDirectInteraction());
        loaded.save(directory);
        assertTrue(ConfigData.load(directory).desktopMirrorDirectInteraction);
    }

    @Test void mirrorPreferenceHasItsOwnPageAndDoesNotRequireDesktopPose() {
        ConfigData source = new ConfigData();
        source.desktopMirrorDirectInteraction = true;
        ConfigData copy = new ConfigData();
        source.copyTo(copy);
        assertTrue(copy.desktopMirrorDirectInteraction);
        assertFalse(copy.desktopVrPoseEnabled);
        assertFalse(copy.vrEnabled);
        var setting = SettingsCatalog.find("mmd.desktopMirrorDirectInteraction");
        assertEquals(false, setting.defaultValue());
        assertEquals("渲染设置 / 镜子", setting.section());
        assertEquals(setting.section(), SettingsSections.mmd("mmd.", "desktopMirrorDirectInteraction"));
    }
}
