package com.shiroha.mmdskin.bonesync;

import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class PoseSyncTest {
    private static final String MODEL = "角色/铃";
    private static final long STEP = RemotePoseCache.BLEND_NANOS;

    @Test
    void leftAndRightFingersKeepTheirOwnSlotsAndCalibration() {
        for (int mask = 0; mask <= 3; mask++) {
            PoseFrame.Vr sent = vr(37, 1, mask, .5f);
            PoseFrame.Vr seen = (PoseFrame.Vr) PoseFrameCodec.decode(PoseFrameCodec.encode(sent));
            assertArrayEquals(sent.tracking(), seen.tracking());
            assertEquals(sent.bodyYawDeg(), seen.bodyYawDeg());
            assertEquals(sent.unitsPerWorld(), seen.unitsPerWorld());
            assertEquals(sent.armLengthScale(), seen.armLengthScale());
            assertEquals(sent.ikStrength(), seen.ikStrength());
            assertEquals(sent.leftThumbAxis(), seen.leftThumbAxis());
            assertEquals(sent.rightThumbAxis(), seen.rightThumbAxis());
            assertEquals(sent.mode(), seen.mode());
            assertEquals(sent.turnRate(), seen.turnRate());
            assertEquals(mask, seen.validHands());
            for (int i = 0; i < 40; i++) {
                assertEquals((mask & (1 << (i / 20))) != 0 ? sent.fingers()[i] : 0, seen.fingers()[i]);
            }
        }
    }

    @Test
    void desktopKeepsArmOwnershipFlightOptionsAndUnknownWaterSurface() {
        PoseFrame.Desktop sent = desktop();
        PoseFrame.Desktop seen = (PoseFrame.Desktop) PoseFrameCodec.decode(PoseFrameCodec.encode(sent));
        assertEquals(MODEL, seen.modelName());
        assertArrayEquals(sent.input(), seen.input());
        assertTrue(seen.flightEnabled());
        assertFalse(seen.swimmingEnabled());
        assertEquals(sent.maxTilt(), seen.maxTilt());
        seen.input()[7] = 42; // The render clock may edit a packet copy.
        assertTrue(Float.isNaN(seen.input()[7]));
    }

    @Test
    void smoothsShortArcYawAndQuaternionsAndReleasesOneHandImmediately() {
        RemotePoseCache cache = new RemotePoseCache();
        UUID id = UUID.randomUUID();
        cache.receive(id, PoseFrameCodec.encode(vr(179, 1, 3, 0)), 0);
        cache.receive(id, PoseFrameCodec.encode(vr(-179, -1, 2, 1)), STEP);
        PoseFrame.Vr seen = (PoseFrame.Vr) cache.get(id, MODEL, STEP + STEP / 2);
        assertEquals(180, seen.bodyYawDeg(), 1e-5);
        assertEquals(1, Math.abs(seen.tracking()[6]), 1e-5);
        assertEquals(2, seen.validHands());
        assertEquals(0, seen.fingers()[2]);
        assertEquals(.5f + .30f, seen.fingers()[30], 1e-5);
    }

    @Test
    void modelChangesStopTimeoutDisconnectAndAnotherPlayerDoNotLeakPose() {
        RemotePoseCache cache = new RemotePoseCache();
        UUID a = UUID.randomUUID(), b = UUID.randomUUID();
        byte[] vr = PoseFrameCodec.encode(vr(20, 1, 3, 0));
        byte[] desktop = PoseFrameCodec.encode(desktop());
        cache.receive(a, vr, 0);
        cache.receive(b, desktop, 0);
        assertNull(cache.get(a, "other", 0));
        cache.receive(a, desktop, STEP);
        assertInstanceOf(PoseFrame.Desktop.class, cache.get(a, MODEL, STEP));
        cache.receive(a, PoseFrameCodec.stopPacket(), STEP + 1);
        assertNull(cache.get(a, MODEL, STEP + 1));
        assertNotNull(cache.get(b, MODEL, STEP + 1));
        assertNull(cache.get(b, MODEL, RemotePoseCache.TIMEOUT_NANOS));
        cache.expire(RemotePoseCache.TIMEOUT_NANOS);
        cache.receive(a, vr, 2 * RemotePoseCache.TIMEOUT_NANOS);
        cache.remove(a);
        assertNull(cache.get(a, MODEL, 2 * RemotePoseCache.TIMEOUT_NANOS));
        cache.receive(b, vr, 3 * RemotePoseCache.TIMEOUT_NANOS);
        cache.clear();
        assertNull(cache.get(b, MODEL, 3 * RemotePoseCache.TIMEOUT_NANOS));
    }

    @Test
    void malformedOrUnknownPacketsCannotReplaceOrRefreshALivePose() {
        RemotePoseCache cache = new RemotePoseCache();
        UUID id = UUID.randomUUID();
        byte[] good = PoseFrameCodec.encode(desktop());
        cache.receive(id, good, 0);
        byte[] unknown = good.clone();
        unknown[0]++;
        byte[] nonFinite = good.clone();
        ByteBuffer.wrap(nonFinite).putFloat(good.length - Float.BYTES, Float.POSITIVE_INFINITY);
        for (byte[] bad : new byte[][]{unknown, nonFinite, Arrays.copyOf(good, good.length - 1),
                Arrays.copyOf(good, good.length + 1), {}, {1, 0, 0}}) {
            assertNull(PoseFrameCodec.decode(bad));
            cache.receive(id, bad, STEP);
            assertNotNull(cache.get(id, MODEL, STEP));
        }
        assertNull(cache.get(id, MODEL, RemotePoseCache.TIMEOUT_NANOS));
    }

    private static PoseFrame.Vr vr(float yaw, float quaternionSign, int mask, float curl) {
        float[] points = new float[21], fingers = new float[40];
        points[1] = 1.7f;
        points[7] = .5f;
        points[14] = -.3f;
        points[6] = points[13] = points[20] = quaternionSign;
        for (int i = 0; i < fingers.length; i++) fingers[i] = curl + i * .01f;
        return new PoseFrame.Vr(MODEL, yaw, points, 11, 1.5f, .8f, fingers, mask, (float) Math.PI, -(float) Math.PI,
                1, 2, 3, -.7f, 1, true, true, false, .25f);
    }

    private static PoseFrame.Desktop desktop() {
        float[] input = {1, 2, 3, .2f, .4f, .6f, 11f, Float.NaN, 0, 1, .016f, 1, 0, 0};
        return new PoseFrame.Desktop(MODEL, -42, 2, input, true, false, .25f);
    }
}
