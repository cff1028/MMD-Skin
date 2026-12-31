package com.shiroha.mmdskin.ui.spatial.backend;

import com.shiroha.mmdskin.config.ConfigData;
import com.shiroha.mmdskin.ui.spatial.lumen.model.Setting;
import com.shiroha.mmdskin.ui.spatial.lumen.model.SettingsCatalog;
import com.shiroha.mmdskin.ui.spatial.lumen.model.SettingsSections;
import com.shiroha.mmdskin.ui.spatial.lumen.model.SettingsTree;
import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class VrmMaterialSettingsTest {
    @Test void experimentalAvatarLightingIsAnOptInGlobalRenderSetting() {
        Setting setting = SettingsCatalog.find("mmd.experimentalAvatarLightingEnabled");
        assertEquals(Setting.Kind.TOGGLE, setting.kind());
        assertEquals(false, setting.defaultValue());
        assertEquals(ConfigData.class.getName() + "#experimentalAvatarLightingEnabled", setting.source());
        assertEquals("渲染设置", SettingsSections.mmd("mmd.", "experimentalAvatarLightingEnabled"));
        assertEquals(List.of("MMD Skin", "渲染设置"), new SettingsTree(List.of(setting)).pathFor(setting.id()));
    }

    @Test void vrmMaterialsAreAnEnabledGlobalRenderOptionRatherThanAVrHeadsetOption() throws Exception {
        Setting setting=SettingsCatalog.find("mmd.vrmMaterialsEnabled");
        assertEquals(Setting.Kind.TOGGLE,setting.kind());
        assertEquals(true,setting.defaultValue());
        assertEquals(ConfigData.class.getField("vrmMaterialsEnabled").get(new ConfigData()),setting.defaultValue());
        assertEquals(ConfigData.class.getName()+"#vrmMaterialsEnabled",setting.source());
        assertEquals("渲染设置",SettingsSections.mmd("mmd.","vrmMaterialsEnabled"));
        assertEquals(List.of("MMD Skin","渲染设置"),new SettingsTree(List.of(setting)).pathFor(setting.id()));
    }
}
