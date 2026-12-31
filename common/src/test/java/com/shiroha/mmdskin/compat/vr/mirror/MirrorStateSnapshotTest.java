package com.shiroha.mmdskin.compat.vr.mirror;

import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector3d;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class MirrorStateSnapshotTest {
    private static class Captured {
        private Matrix4fc view = new Matrix4f().translation(1, 2, 3);
        private Vector3d fog = new Vector3d(.1, .2, .3);
        private float tick = .5f;
        private int entity = 42;
        private final Object immutable = new Object();
    }
    private static class Immediate {
        private static boolean rendering, extended;
        private static int untouched = 9;
    }
    private static class Shadow {
        private static Matrix4f projection;
        private static boolean active;
    }
    @Test void shadowCaptureRestoresMainMatricesAndFirstFrameNullValues() throws Exception {
        for (var previous : new Matrix4f[]{null, new Matrix4f().translation(1, 2, 3)}) {
            Shadow.projection = previous;
            Shadow.active = false;
            try (var ignored = MirrorStateSnapshot.statics(Shadow.class)) {
                Shadow.projection = new Matrix4f().rotationY(.4f);
                Shadow.active = true;
            }
            assertFalse(Shadow.active);
            assertEquals(previous, Shadow.projection);
        }
    }
    @Test void exceptionalSceneRestoresMatricesMutableVectorsAndUniformValues() throws Exception {
        Captured state = new Captured();
        Object immutable = state.immutable;
        assertThrows(IllegalStateException.class, () -> {
            try (MirrorStateSnapshot ignored = MirrorStateSnapshot.instance(state)) {
                ((Matrix4f) state.view).identity(); state.fog.zero(); state.tick = 1; state.entity = 13;
                throw new IllegalStateException("simulated reflected render failure");
            }
        });
        assertEquals(new Matrix4f().translation(1, 2, 3), state.view);
        assertEquals(new Vector3d(.1, .2, .3), state.fog);
        assertEquals(.5f, state.tick); assertEquals(42, state.entity); assertSame(immutable, state.immutable);
    }
    @Test void staticSnapshotRestoresOnlyMutableBooleanRoutingFlags() throws Exception {
        Immediate.rendering = false; Immediate.extended = true;
        try (MirrorStateSnapshot ignored = MirrorStateSnapshot.staticBooleans(Immediate.class)) {
            Immediate.rendering = true; Immediate.extended = false; Immediate.untouched = 11;
        }
        assertFalse(Immediate.rendering); assertTrue(Immediate.extended); assertEquals(11, Immediate.untouched);
    }
    @Test void fieldTypeSnapshotPreservesUnrelatedLevelRendererStateAndClosesOnce() throws Exception {
        Captured state = new Captured();
        var snapshot = MirrorStateSnapshot.fieldsOfType(state, Matrix4fc.class);
        state.view = new Matrix4f(); state.entity = 100;
        snapshot.close();
        assertEquals(new Matrix4f().translation(1, 2, 3), state.view); assertEquals(100, state.entity);
        state.view = new Matrix4f().scaling(2);
        snapshot.close();
        assertEquals(new Matrix4f().scaling(2), state.view);
    }
}
