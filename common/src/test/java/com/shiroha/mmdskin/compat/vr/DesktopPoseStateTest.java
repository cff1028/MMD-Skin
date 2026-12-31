package com.shiroha.mmdskin.compat.vr;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class DesktopPoseStateTest {
    @Test void mirrorOrDuplicateDrawCannotAdvanceOrResampleTheSameFrame() {
        var state = new DesktopPoseState();
        state.sample(1, 1_000_000_000L, 0, 0, 0, 0, .1f, VrMovementMode.GROUND, false, false);
        var first = state.sample(2, 1_020_000_000L, 0, 0, .08, 0, .1f, VrMovementMode.GROUND, false, false);
        var duplicate = state.sample(2, 1_025_000_000L, 100, 0, 100, 2, .2f, VrMovementMode.SWIM, false, false);
        assertSame(first, duplicate);
        assertTrue(first.z() > 0);
        assertEquals(.02f, first.dt(), 1e-6);
    }

    @Test void pauseAndResumeDoNotTurnStoredDisplacementIntoNewMotion() {
        var state = new DesktopPoseState();
        state.sample(1, 1_000_000_000L, 0, 0, 0, 0, .1f, VrMovementMode.GROUND, false, false);
        assertTrue(state.sample(2, 1_020_000_000L, 0, 0, .08, 0, .1f, VrMovementMode.GROUND, false, false).z() > 0);
        var paused = state.sample(2, 1_040_000_000L, 0, 0, .08, 0, .1f, VrMovementMode.GROUND, false, true);
        assertEquals(0, paused.dt()); assertEquals(0, paused.z());
        var resumed = state.sample(3, 8_000_000_000L, 0, 0, .08, 0, .1f, VrMovementMode.GROUND, false, false);
        assertEquals(0, resumed.dt()); assertEquals(0, resumed.z());
        assertEquals(0, state.sample(4, 8_020_000_000L, 0, 0, .08, 0, .1f, VrMovementMode.GROUND, false, false).z());
    }

    @Test void wrappedYawAndModelScaleAgreeWithTheRenderedBodyBasis() {
        var state = new DesktopPoseState();
        state.sample(1, 1_000_000_000L, 0, 0, 0, (float) Math.toRadians(179), .1f, VrMovementMode.GROUND, false, false);
        var turn = state.sample(2, 1_050_000_000L, 0, 0, 0, (float) Math.toRadians(-179), .1f, VrMovementMode.GROUND, false, false);
        assertEquals(-Math.toRadians(2) / .05, turn.turn(), 1e-5);
        var small = run(.1f); var large = run(.2f);
        assertTrue(small.x() > 35); assertEquals(0, small.z(), 1e-4);
        assertEquals(small.x() / 2, large.x(), 1e-4);
    }

    private static DesktopPoseState.Sample run(float scale) {
        var state = new DesktopPoseState();
        DesktopPoseState.Sample sample = null;
        for (int i = 0; i < 100; i++) sample = state.sample(i, i * 20_000_000L,
                0, 0, i * .08, (float) (Math.PI / 2), scale, VrMovementMode.GROUND, false, false);
        return sample;
    }
}
