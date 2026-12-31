package com.shiroha.mmdskin.compat.vr.mirror;

import org.junit.jupiter.api.Test;
import static com.shiroha.mmdskin.compat.vr.mirror.VrMirrorController.Mode.*;
import static org.junit.jupiter.api.Assertions.*;

class VrMirrorFallbackTest {
    @Test
    void capableContextRetainsRequestedSceneQuality() {
        var fallback = new VrMirrorFallback();
        fallback.useContext(new Object());
        assertEquals(HIGH, fallback.effectiveMode(HIGH));
        assertEquals(LOW, fallback.effectiveMode(LOW));
        assertEquals(OFF, fallback.effectiveMode(OFF));
    }

    @Test
    void sceneFailureKeepsAvatarMirrorAndOnlyNotifiesOnce() {
        var fallback = new VrMirrorFallback();
        Object context = new Object();
        fallback.useContext(context);
        assertTrue(fallback.sceneFailed());
        assertFalse(fallback.sceneFailed());
        assertEquals(LOW, fallback.effectiveMode(HIGH));
        assertEquals(OFF, fallback.effectiveMode(OFF));
        assertFalse(fallback.useContext(context));
        assertEquals(LOW, fallback.effectiveMode(HIGH));
    }

    @Test
    void replacementRendererRestoresRequestedHighMode() {
        var fallback = new VrMirrorFallback();
        assertFalse(fallback.useContext(new Object()));
        fallback.sceneFailed();
        assertTrue(fallback.useContext(new Object()));
        assertEquals(HIGH, fallback.effectiveMode(HIGH));
        assertTrue(fallback.sceneFailed(), "a new context must not inherit the previous warning suppression");
    }

    @Test
    void reopeningMirrorAllowsAnExplicitRetryInTheSameContext() {
        var fallback = new VrMirrorFallback();
        fallback.useContext(new Object());
        fallback.sceneFailed();
        fallback.reset();
        assertEquals(HIGH, fallback.effectiveMode(HIGH));
    }
}
