package com.shiroha.mmdskin.config;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Files;
import java.nio.file.Path;
import static org.junit.jupiter.api.Assertions.*;

class HeldItemDisplayConfigTest {
    @TempDir Path temporary;

    @AfterEach void clearProvider() { ConfigManager.init(null); }

    @Test void oldJsonDefaultsToMenuOnlyAndOneHundredMilliseconds() throws Exception {
        Files.writeString(temporary.resolve("config.json"), "{\"vrEnabled\":true,\"modelPoolMaxCount\":37}");
        ConfigData loaded = ConfigData.load(temporary);
        assertEquals(HeldItemUiHideMode.MENU_UI, loaded.heldItemUiHideMode);
        assertEquals(100, loaded.heldItemFadeDurationMs);
        assertFalse(loaded.heldItemHeadFadeEnabled);
        assertTrue(loaded.vrEnabled);
        assertEquals(37, loaded.modelPoolMaxCount);
    }

    @Test void gameplayHeadFadeIsOptInAndPersists() {
        ConfigData source = new ConfigData();
        assertFalse(source.heldItemHeadFadeEnabled);
        source.heldItemHeadFadeEnabled = true;
        ConfigData draft = new ConfigData();
        source.copyTo(draft);
        draft.save(temporary);
        assertTrue(ConfigData.load(temporary).heldItemHeadFadeEnabled);
        draft.heldItemHeadFadeEnabled = false;
        draft.save(temporary);
        assertFalse(ConfigData.load(temporary).heldItemHeadFadeEnabled);
    }

    @Test void nullOrUnrecognizedModeRecoversWithoutDiscardingOtherPreferences() throws Exception {
        for (String mode : new String[]{"null", "\"FUTURE_MODE\""}) {
            Files.writeString(temporary.resolve("config.json"), "{\"heldItemUiHideMode\":" + mode
                    + ",\"heldItemFadeDurationMs\":137,\"modelPoolMaxCount\":37}");
            ConfigData loaded = ConfigData.load(temporary);
            assertEquals(HeldItemUiHideMode.MENU_UI, loaded.heldItemUiHideMode);
            assertEquals(137, loaded.heldItemFadeDurationMs);
            assertEquals(37, loaded.modelPoolMaxCount);
        }
    }

    @Test void allModesAndImmediateFadeSurviveEditingCopyAndDiskRoundTrip() {
        for (HeldItemUiHideMode mode : HeldItemUiHideMode.values()) {
            for (int duration : new int[]{0, 137, 2000}) {
                ConfigData source = new ConfigData();
                source.heldItemUiHideMode = mode;
                source.heldItemFadeDurationMs = duration;
                ConfigData edited = new ConfigData();
                source.copyTo(edited);
                edited.save(temporary);
                ConfigData loaded = ConfigData.load(temporary);
                assertEquals(mode, loaded.heldItemUiHideMode);
                assertEquals(duration, loaded.heldItemFadeDurationMs);
                edited.heldItemUiHideMode = null;
                edited.heldItemFadeDurationMs = -5;
                assertEquals(mode, source.heldItemUiHideMode);
                assertEquals(duration, source.heldItemFadeDurationMs);
            }
        }
    }

    @Test void loadSaveAndCopyClampDurationAndRepairInvalidLiveMode() throws Exception {
        for (int duration : new int[]{-20, 9999}) {
            int expected = duration < 0 ? 0 : 2000;
            Files.writeString(temporary.resolve("config.json"), "{\"heldItemFadeDurationMs\":" + duration + "}");
            assertEquals(expected, ConfigData.load(temporary).heldItemFadeDurationMs);
            ConfigData live = new ConfigData();
            live.heldItemUiHideMode = null;
            live.heldItemFadeDurationMs = duration;
            ConfigData copy = new ConfigData();
            live.copyTo(copy);
            assertEquals(HeldItemUiHideMode.MENU_UI, copy.heldItemUiHideMode);
            assertEquals(expected, copy.heldItemFadeDurationMs);
            live.heldItemUiHideMode = null;
            live.heldItemFadeDurationMs = duration;
            live.save(temporary);
            ConfigData saved = ConfigData.load(temporary);
            assertEquals(HeldItemUiHideMode.MENU_UI, saved.heldItemUiHideMode);
            assertEquals(expected, saved.heldItemFadeDurationMs);
        }
    }

    @Test void runtimeBoundaryProtectsBothLiveDataAndAlternateProviders() {
        ConfigManager.init(null);
        assertEquals(HeldItemUiHideMode.MENU_UI, ConfigManager.getHeldItemUiHideMode());
        assertEquals(100, ConfigManager.getHeldItemFadeDurationMs());
        assertFalse(ConfigManager.isHeldItemHeadFadeEnabled());
        ConfigData live = new ConfigData();
        AbstractMmdSkinConfig provider = new AbstractMmdSkinConfig(live) {};
        ConfigManager.init(provider);
        live.heldItemHeadFadeEnabled = true;
        assertTrue(ConfigManager.isHeldItemHeadFadeEnabled());
        live.heldItemUiHideMode = HeldItemUiHideMode.ALL_UI;
        live.heldItemFadeDurationMs = 0;
        assertEquals(HeldItemUiHideMode.ALL_UI, ConfigManager.getHeldItemUiHideMode());
        assertEquals(0, ConfigManager.getHeldItemFadeDurationMs());
        live.heldItemUiHideMode = null;
        live.heldItemFadeDurationMs = Integer.MIN_VALUE;
        assertEquals(HeldItemUiHideMode.MENU_UI, provider.getHeldItemUiHideMode());
        assertEquals(0, provider.getHeldItemFadeDurationMs());
        ConfigManager.init(new AbstractMmdSkinConfig(live) {
            @Override public HeldItemUiHideMode getHeldItemUiHideMode() { return null; }
            @Override public int getHeldItemFadeDurationMs() { return Integer.MAX_VALUE; }
        });
        assertEquals(HeldItemUiHideMode.MENU_UI, ConfigManager.getHeldItemUiHideMode());
        assertEquals(2000, ConfigManager.getHeldItemFadeDurationMs());
    }
}
