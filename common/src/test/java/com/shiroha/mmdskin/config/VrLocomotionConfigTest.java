package com.shiroha.mmdskin.config;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class VrLocomotionConfigTest {
    @TempDir Path temporary;

    @AfterEach void clearProvider() { ConfigManager.init(null); }

    @Test void oldConfigurationKeepsBothAnimationsAndReceivesGentleFlightTilt() throws Exception {
        Files.writeString(temporary.resolve("config.json"), "{\"vrEnabled\":true,\"vrArmIKStrength\":0.8}");
        ConfigData loaded = ConfigData.load(temporary);
        assertTrue(loaded.vrFlightAnimationEnabled);
        assertTrue(loaded.vrSwimmingAnimationEnabled);
        assertEquals(.25f, loaded.vrFlightMaxTilt);
        assertTrue(loaded.vrEnabled);
        assertEquals(.8f, loaded.vrArmIKStrength);
    }

    @Test void eachToggleAndExactTiltSurviveCopySaveAndReload() {
        ConfigData source = new ConfigData();
        source.vrFlightAnimationEnabled = false;
        source.vrSwimmingAnimationEnabled = true;
        source.vrFlightMaxTilt = .137f;
        source.vrArmIKStrength = .83f;
        ConfigData edited = new ConfigData();
        source.copyTo(edited);
        edited.save(temporary);
        ConfigData loaded = ConfigData.load(temporary);
        assertFalse(loaded.vrFlightAnimationEnabled);
        assertTrue(loaded.vrSwimmingAnimationEnabled);
        assertEquals(.137f, loaded.vrFlightMaxTilt);
        assertEquals(.83f, loaded.vrArmIKStrength);
        loaded.vrFlightAnimationEnabled = true;
        loaded.vrSwimmingAnimationEnabled = false;
        loaded.save(temporary);
        ConfigData second = ConfigData.load(temporary);
        assertTrue(second.vrFlightAnimationEnabled);
        assertFalse(second.vrSwimmingAnimationEnabled);
        assertEquals(.137f, second.vrFlightMaxTilt);
        assertFalse(source.vrFlightAnimationEnabled);
        assertTrue(source.vrSwimmingAnimationEnabled);
    }

    @Test void editedJsonClampsFiniteValuesAndRestoresDefaultForNonFiniteValues() throws Exception {
        String[] values = {"-2", "4", "\"NaN\"", "1e100", "-1e100"};
        float[] expected = {0, 1, .25f, .25f, .25f};
        for (int i = 0; i < values.length; i++) {
            Files.writeString(temporary.resolve("config.json"), "{\"vrFlightMaxTilt\":" + values[i] + "}");
            assertEquals(expected[i], ConfigData.load(temporary).vrFlightMaxTilt, values[i]);
        }
    }

    @Test void invalidLiveTiltCannotBreakSavingOrEditableCopies() {
        ConfigData source = new ConfigData();
        source.vrFlightMaxTilt = Float.NaN;
        ConfigData edited = new ConfigData();
        assertDoesNotThrow(() -> source.copyTo(edited));
        assertEquals(.25f, edited.vrFlightMaxTilt);
        edited.vrFlightMaxTilt = Float.POSITIVE_INFINITY;
        assertDoesNotThrow(() -> edited.save(temporary));
        assertEquals(.25f, ConfigData.load(temporary).vrFlightMaxTilt);
    }

    @Test void runtimeDefaultsAndLiveReadsUseTheSameBoundsAsDisk() {
        ConfigManager.init(null);
        assertTrue(ConfigManager.isVRFlightAnimationEnabled());
        assertTrue(ConfigManager.isVRSwimmingAnimationEnabled());
        assertEquals(.25f, ConfigManager.getVRFlightMaxTilt());
        IVRConfig defaults = new IVRConfig() {};
        assertTrue(defaults.isVRFlightAnimationEnabled());
        assertTrue(defaults.isVRSwimmingAnimationEnabled());
        assertEquals(.25f, defaults.getVRFlightMaxTilt());
        ConfigData live = new ConfigData();
        AbstractMmdSkinConfig provider = new AbstractMmdSkinConfig(live) {};
        ConfigManager.init(provider);
        live.vrFlightAnimationEnabled = false;
        live.vrSwimmingAnimationEnabled = false;
        assertFalse(ConfigManager.isVRFlightAnimationEnabled());
        assertFalse(ConfigManager.isVRSwimmingAnimationEnabled());
        for (float value : new float[]{-2, 4, Float.NaN, Float.NEGATIVE_INFINITY}) {
            live.vrFlightMaxTilt = value;
            float expected = value == -2 ? 0 : value == 4 ? 1 : .25f;
            assertEquals(expected, provider.getVRFlightMaxTilt());
            assertEquals(expected, ConfigManager.getVRFlightMaxTilt());
        }
        // Other providers also pass through the runtime boundary's finite-value guard.
        ConfigManager.init(new AbstractMmdSkinConfig(live) {
            @Override public float getVRFlightMaxTilt() { return Float.NaN; }
        });
        assertEquals(.25f, ConfigManager.getVRFlightMaxTilt());
    }
}
