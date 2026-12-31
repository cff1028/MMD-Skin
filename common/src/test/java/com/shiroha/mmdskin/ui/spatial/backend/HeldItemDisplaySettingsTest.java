package com.shiroha.mmdskin.ui.spatial.backend;

import com.google.gson.JsonParser;
import com.shiroha.mmdskin.config.ConfigData;
import com.shiroha.mmdskin.config.HeldItemUiHideMode;
import com.shiroha.mmdskin.ui.spatial.lumen.model.Setting;
import com.shiroha.mmdskin.ui.spatial.lumen.model.SettingsCatalog;
import com.shiroha.mmdskin.ui.spatial.lumen.model.SettingsSections;
import com.shiroha.mmdskin.ui.spatial.lumen.model.SettingsTree;
import org.junit.jupiter.api.Test;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import static org.junit.jupiter.api.Assertions.*;

class HeldItemDisplaySettingsTest {
    @Test void displayOptionsAreGlobalPersistentSettingsOutsideTheItemRuleEditor() throws Exception {
        ConfigData defaults = new ConfigData();
        Setting headFade = SettingsCatalog.find("mmd.heldItemHeadFadeEnabled");
        assertEquals(Setting.Kind.TOGGLE, headFade.kind());
        List<Setting> rows = List.of(SettingsCatalog.find("mmd.heldItemUiHideMode"), SettingsCatalog.find("mmd.heldItemFadeDurationMs"), headFade);
        SettingsTree tree = new SettingsTree(rows);
        for (Setting setting : rows) {
            String field = setting.id().substring("mmd.".length());
            assertEquals(ConfigData.class.getName() + "#" + field, setting.source());
            Object initial = ConfigData.class.getField(field).get(defaults);
            if (initial instanceof Number number) assertEquals(number.doubleValue(), ((Number)setting.defaultValue()).doubleValue());
            else if (initial instanceof Enum<?> choice) assertEquals(choice.name(), setting.defaultValue());
            else assertEquals(initial, setting.defaultValue());
            assertEquals(List.of("MMD Skin", "手持物品配置", "显示与隐藏"), tree.pathFor(setting.id()));
            assertEquals(setting.section(), SettingsSections.mmd("mmd.", field));
            assertEquals(setting.id(), GameMenuBackend.canonicalSettingId(setting.id()));
            assertTrue(GameMenuBackend.canResetBinding(new SettingBinding(setting, () -> setting.defaultValue(), ignored -> {},
                    () -> "", () -> true, () -> {})));
        }
        assertEquals(Arrays.stream(HeldItemUiHideMode.values()).map(Enum::name).toList(), rows.getFirst().options());
    }

    @Test void allHeadFadeTooltipsFormatTheOpacityForDisplay() throws Exception {
        for (String language : List.of("en_us", "zh_cn", "ja_jp")) {
            try (var input = getClass().getResourceAsStream("/assets/mmdskin/lang/" + language + ".json")) {
                assertNotNull(input);
                var strings = JsonParser.parseReader(new InputStreamReader(input, StandardCharsets.UTF_8)).getAsJsonObject();
                String tooltip = strings.get("gui.mmdskin.mod_settings.held_item_head_fade_enabled.tooltip").getAsString();
                assertTrue(String.format(Locale.ROOT, tooltip).contains("50%"));
            }
        }
    }

    @Test void durationSliderAllowsInstantChangesAndPreservesMillisecondPrecision() {
        Setting duration = SettingsCatalog.find("mmd.heldItemFadeDurationMs");
        assertEquals(0, duration.min());
        assertEquals(2000, duration.max());
        assertEquals(1, duration.step());
        assertEquals(0.0, duration.normalize(-1));
        assertEquals(137.0, duration.normalize(137));
        assertEquals(2000.0, duration.normalize(3000));
    }
}
