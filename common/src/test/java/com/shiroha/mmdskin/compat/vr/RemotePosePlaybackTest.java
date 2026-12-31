package com.shiroha.mmdskin.compat.vr;

import com.shiroha.mmdskin.bonesync.PoseFrame;
import com.shiroha.mmdskin.bridge.runtime.NativeModelPort;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class RemotePosePlaybackTest {
    private final Map<String, Object[]> calls = new HashMap<>();
    private final NativeModelPort nativeModel = (NativeModelPort) Proxy.newProxyInstance(
            NativeModelPort.class.getClassLoader(), new Class<?>[]{NativeModelPort.class}, (proxy, method, args) -> {
                assertEquals(90L, args[0]);
                calls.put(method.getName(), args);
                return null;
            });

    @Test void vrUsesSenderCalibrationAndKeepsLeftFingerAnglesInTheirAnatomicalSlots() {
        RemotePosePlayback playback = new RemotePosePlayback();
        float[] tracking = new float[21], fingers = new float[40];
        tracking[6] = tracking[13] = tracking[20] = 1;
        tracking[7] = .25f;
        tracking[14] = -.25f;
        fingers[1] = 1.3f;
        playback.beginFrame(15);
        playback.setPose(new PoseFrame.Vr("m", -75, tracking, 12, 1.25f, .7f, fingers, 1,
                .25f, -.1f, .4f, .2f, 0, .1f, 4, true, false, true, .32f));
        playback.apply(nativeModel, 90, 1_000_000L);
        assertArrayEquals(tracking, (float[]) calls.get("applyVrTrackingInput")[1]);
        assertEquals(12f, calls.get("applyVrTrackingInput")[2]);
        assertArrayEquals(fingers, (float[]) calls.get("setVrFingerTracking")[1]);
        assertEquals(1, calls.get("setVrFingerTracking")[2]);
        assertArrayEquals(new Object[]{90L, .25f, -.1f}, calls.get("setVrThumbCalibration"));
        assertArrayEquals(new Object[]{90L, .7f}, calls.get("setVrIkParams"));
        assertArrayEquals(new Object[]{90L, 1.25f}, calls.get("setVrArmLengthScale"));
        assertArrayEquals(new Object[]{90L, 15L, .4f, .2f, 0f, .1f, 4, true}, calls.get("setVrMovement"));
        assertArrayEquals(new Object[]{90L, false, true, .32f}, calls.get("setVrMovementOptions"));
        assertFalse(playback.beginFrame(15));
    }

    @Test void desktopRetainsSenderArmOwnershipAndUsesObserverTimeWithoutEnablingVr() {
        RemotePosePlayback playback = new RemotePosePlayback();
        float[] input = {4, 2, 1, .2f, -.5f, .4f, 10, Float.NaN, 1, 0, .011f, 1, 0, 0};
        var pose = new PoseFrame.Desktop("m", 162, 3, input, true, false, .6f);
        playback.beginFrame(20);
        playback.setPose(pose);
        playback.apply(nativeModel, 90, 1_000_000_000L);
        assertTrue(playback.beginFrame(21));
        playback.setPose(pose);
        playback.apply(nativeModel, 90, 1_025_000_000L);
        float[] expected = input.clone();
        expected[10] = .025f;
        assertArrayEquals(expected, (float[]) calls.get("setDesktopPose")[4], 1e-6f);
        assertEquals(.011f, pose.input()[10]);
        assertEquals(3, calls.get("setDesktopPose")[3]);
        assertEquals(Set.of("setVrMovementOptions", "setDesktopPose"), calls.keySet());
        playback.setPose(null);
        calls.clear();
        playback.apply(nativeModel, 90, 1_050_000_000L);
        assertTrue(calls.isEmpty());
    }
}
