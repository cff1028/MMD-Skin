package com.shiroha.mmdskin.compat.vr;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class VrLocomotionStateTest {
    private static final float SCALE = .1f;

    @Test void followsActualSpeedAndBodyRelativeDirectionAtDifferentRefreshRates() {
        var sixty = straightRun(60, 4, 0);
        var ninety = straightRun(90, 4, 0);
        assertEquals(sixty.velocityZ(), ninety.velocityZ(), .05f);
        assertEquals(39.1f, sixty.velocityZ(), .1f);
        var backward = straightRun(90, -2, 0);
        assertTrue(backward.velocityZ() < 0);
        var sideways = straightRun(90, 4, (float) (Math.PI / 2));
        assertEquals(sixty.velocityZ(), sideways.velocityX(), .05f);
        assertEquals(0, sideways.velocityZ(), .001f);
    }

    @Test void samplesBothEyesOnlyOnceAndLeavesTurnDirectionInModelSpace() {
        var state = new VrLocomotionState();
        state.sample(1, 1_000_000_000L, 0, 0, 0, 0, SCALE, true, false);
        var first = state.sample(2, 1_020_000_000L, 0, .08, 0, 1, SCALE, true, false);
        var second = state.sample(2, 1_029_000_000L, 20, 20, 3, 9, SCALE, false, true);
        assertSame(first, second);
        assertEquals(-1, first.turnRate());
    }

    @Test void ignoresHeadsetJitterAndSettlesAfterStopping() {
        var state = new VrLocomotionState();
        VrLocomotionState.Motion value = null;
        for (int i = 0; i < 180; i++) value = state.sample(i, i * 10_000_000L, (i % 2) * .0001, 0,
                0, 0, SCALE, true, false);
        assertEquals(0, value.velocityX());
        for (int i = 180; i < 280; i++) state.sample(i, i * 10_000_000L, 0, (i - 180) * .04,
                0, 0, SCALE, true, false);
        for (int i = 280; i < 450; i++) value = state.sample(i, i * 10_000_000L, 0, 3.96,
                0, 0, SCALE, true, false);
        assertEquals(0, value.velocityZ());
    }

    @Test void suppressesTeleportsTrackingGapsAndNonWalkingStates() {
        var state = new VrLocomotionState();
        state.sample(1, 1_000_000_000L, 0, 0, 0, 0, SCALE, true, false);
        assertFalse(state.sample(2, 1_010_000_000L, 100, 100, 0, 4, SCALE, true, false).allowed());
        assertFalse(state.sample(3, 1_020_000_000L, 100, 100.05, 0, 4, SCALE, false, false).allowed());
        var landing = state.sample(4, 1_030_000_000L, 100, 101, 0, 0, SCALE, true, true);
        assertEquals(0, landing.velocityZ());
        assertTrue(landing.crouching());
        assertFalse(state.sample(5, 4_000_000_000L, 105, 105, 0, 0, SCALE, true, false).allowed());
        assertFalse(state.sample(6, 4_010_000_000L, Double.NaN, 105, 0, 0, SCALE, true, false).allowed());
    }

    @Test void samplesFlightInThreeDimensionsAtDifferentRefreshRatesAndBodyHeadings() {
        var sixty = movementRun(60, 0, 3, 4, 0, VrMovementMode.FLIGHT);
        var ninety = movementRun(90, 0, 3, 4, 0, VrMovementMode.FLIGHT);
        assertEquals(VrMovementMode.FLIGHT, sixty.mode());
        assertEquals(sixty.velocityY(), ninety.velocityY(), .05f);
        assertEquals(sixty.velocityZ(), ninety.velocityZ(), .05f);
        assertEquals(29.46f, sixty.velocityY(), .05f);
        assertEquals(39.28f, sixty.velocityZ(), .05f);
        var sideways = movementRun(90, 0, 3, 4, (float) (Math.PI / 2), VrMovementMode.FLIGHT);
        assertEquals(sixty.velocityZ(), sideways.velocityX(), .05f);
        assertEquals(sixty.velocityY(), sideways.velocityY(), .05f);
        assertEquals(0, sideways.velocityZ(), .001f);
    }

    @Test void distinguishesVerticalAscentFallAndHoverWithoutRejectingTerminalSpeed() {
        var rising = movementRun(90, 0, 6, 0, 0, VrMovementMode.AIRBORNE);
        var falling = movementRun(90, 0, -78, 0, 0, VrMovementMode.AIRBORNE);
        var hover = movementRun(90, 0, 0, 0, 0, VrMovementMode.FLIGHT);
        assertTrue(rising.velocityY() > 50);
        assertEquals(VrMovementMode.AIRBORNE, falling.mode());
        assertEquals(-779.1f, falling.velocityY(), .1f);
        assertEquals(VrMovementMode.FLIGHT, hover.mode());
        assertEquals(0, hover.velocityY());
        assertEquals(0, hover.velocityZ());
    }

    @Test void airborneMotionIgnoresRoomScaleHeadTravelAndUsesActualEntityDisplacement() {
        var state = new VrLocomotionState();
        VrLocomotionState.Motion result = null;
        for (int i = 0; i < 180; i++) {
            result = state.sampleMovement(i, i * 10_000_000L, i * .04, i * -.02,
                    10, 70, 20, 0, 0, SCALE, VrMovementMode.WATER, false);
        }
        // Moving the headset while hovering/treading (or pushing a wall) is not player travel.
        assertEquals(VrMovementMode.WATER, result.mode());
        assertEquals(0, result.velocityX());
        assertEquals(0, result.velocityY());
        assertEquals(0, result.velocityZ());
        for (int i = 180; i < 380; i++) {
            result = state.sampleMovement(i, i * 10_000_000L, 0, 0,
                    10, 70 + (i - 180) * -.03, 20 + (i - 180) * -.02,
                    0, 0, SCALE, VrMovementMode.WATER, false);
        }
        assertTrue(result.velocityY() < -20);
        assertTrue(result.velocityZ() < -10);
        assertEquals(VrMovementMode.WATER, result.mode(), "Water travel does not imply the swimming gameplay flag");
    }

    @Test void switchingBetweenFloatingAndActualSwimmingPreservesVelocityAndStereoSample() {
        for (int hz : new int[]{60, 90}) {
            var switching = new VrLocomotionState();
            var reference = new VrLocomotionState();
            for (int i = 0; i <= hz * 3; i++) {
                double seconds = (double) i / hz;
                long now = (long) (seconds * 1.0e9);
                int mode = i >= hz && i < hz * 2 ? VrMovementMode.SWIM : VrMovementMode.WATER;
                var actual = switching.sampleMovement(i, now, 0, 0, seconds, -seconds, seconds * 2,
                        .5f, .2f, SCALE, mode, false);
                var constant = reference.sampleMovement(i, now, 0, 0, seconds, -seconds, seconds * 2,
                        .5f, .2f, SCALE, VrMovementMode.SWIM, false);
                assertEquals(constant.velocityX(), actual.velocityX(), 1e-6);
                assertEquals(constant.velocityY(), actual.velocityY(), 1e-6);
                assertEquals(constant.velocityZ(), actual.velocityZ(), 1e-6);
                if (i > 0) assertEquals(mode, actual.mode());
                var otherEye = switching.sampleMovement(i, now + 1_000_000L, 8, 8, 8, 8, 8,
                        1, 1, SCALE, VrMovementMode.FLIGHT, true);
                assertSame(actual, otherEye);
            }
        }
    }

    @Test void swimmingFlagAndWaterStateRemainDistinctAtBothZeroAndHighSpeed() {
        for (int mode : new int[]{VrMovementMode.SWIM, VrMovementMode.WATER}) {
            var still = movementRun(90, 0, 0, 0, 0, mode);
            var moving = movementRun(90, 0, 0, 8, 0, mode);
            assertEquals(mode, still.mode());
            assertEquals(mode, moving.mode());
            assertEquals(0, still.velocityZ());
            assertTrue(moving.velocityZ() > 70);
        }
    }

    @Test void groundDoesNotTurnVerticalEntityStepsIntoLegLiftVelocity() {
        var state = new VrLocomotionState();
        VrLocomotionState.Motion result = null;
        for (int i = 0; i < 180; i++) {
            result = state.sampleMovement(i, i * 10_000_000L, 0, i * .04,
                    0, i * .01, i * .04, 0, 0, SCALE, VrMovementMode.GROUND, false);
        }
        assertEquals(VrMovementMode.GROUND, result.mode());
        assertEquals(0, result.velocityY());
        assertEquals(39.1f, result.velocityZ(), .05f);
    }

    @Test void changingMovementSourcesDoesNotMixHeadAndEntityOffsets() {
        var state = new VrLocomotionState();
        for (int i = 0; i < 100; i++) {
            state.sampleMovement(i, i * 10_000_000L, 100 + i * .04, 200,
                    3, 4, 5, 0, 0, SCALE, VrMovementMode.GROUND, false);
        }
        var flight = state.sampleMovement(100, 1_000_000_000L, 104, 200,
                3, 4, 5, 0, 0, SCALE, VrMovementMode.FLIGHT, false);
        assertEquals(VrMovementMode.FLIGHT, flight.mode());
        assertEquals(0, flight.velocityX());
        assertEquals(0, flight.velocityY());
        assertEquals(0, flight.velocityZ());
        var landing = state.sampleMovement(101, 1_010_000_000L, 104.04, 200,
                3, 4, 5, 0, 0, SCALE, VrMovementMode.GROUND, false);
        assertEquals(VrMovementMode.GROUND, landing.mode());
        assertEquals(0, landing.velocityX());
    }

    @Test void cachesAllMovementComponentsAcrossStereoPassesAndRejectsTeleport() {
        var state = new VrLocomotionState();
        state.sampleMovement(1, 1_000_000_000L, 0, 0, 0, 10, 0,
                0, 0, SCALE, VrMovementMode.GLIDE, false);
        var first = state.sampleMovement(2, 1_010_000_000L, 0, 0, .1, 9.8, .1,
                0, 1, SCALE, VrMovementMode.GLIDE, false);
        var otherEye = state.sampleMovement(2, 1_019_000_000L, 100, 100, 100, 100, 100,
                3, 9, SCALE, VrMovementMode.GROUND, true);
        assertSame(first, otherEye);
        assertTrue(first.velocityY() < 0);
        assertEquals(-1, first.turnRate());
        assertFalse(state.sampleMovement(3, 1_020_000_000L, 0, 0, 100, 10, 100,
                0, 0, SCALE, VrMovementMode.GLIDE, false).allowed());
        assertFalse(state.sampleMovement(4, 1_030_000_000L, 0, 0, 100, Double.NaN, 100,
                0, 0, SCALE, VrMovementMode.GLIDE, false).allowed());
    }

    @Test void resetAndTrackingGapsCannotRetainAirVelocity() {
        var state = new VrLocomotionState();
        state.sampleMovement(1, 1_000_000_000L, 0, 0, 0, 10, 0,
                0, 0, SCALE, VrMovementMode.FLIGHT, false);
        state.sampleMovement(2, 1_010_000_000L, 0, 0, 0, 10.1, 0,
                0, 0, SCALE, VrMovementMode.FLIGHT, false);
        var gap = state.sampleMovement(3, 2_000_000_000L, 0, 0, 0, 12, 0,
                0, 0, SCALE, VrMovementMode.FLIGHT, false);
        assertFalse(gap.allowed());
        assertEquals(0, gap.velocityY());
        state.reset();
        var paused = state.sampleMovement(3, 2_010_000_000L, 0, 0, 0, 12, 0,
                0, 0, SCALE, VrMovementMode.DISABLED, false);
        assertFalse(paused.allowed());
        assertEquals(0, paused.velocityY());
    }

    private static VrLocomotionState.Motion movementRun(int hz, float vx, float vy, float vz, float yaw, int mode) {
        var state = new VrLocomotionState();
        VrLocomotionState.Motion result = null;
        for (int i = 0; i <= hz * 2; i++) {
            double t = (double) i / hz;
            result = state.sampleMovement(i, (long) (t * 1.0e9), 0, 0,
                    vx * t, vy * t, vz * t, yaw, 0, SCALE, mode, false);
        }
        return result;
    }

    private static VrLocomotionState.Motion straightRun(int hz, float speed, float yaw) {
        var state = new VrLocomotionState();
        VrLocomotionState.Motion result = null;
        for (int i = 0; i <= hz * 2; i++) result = state.sample(i, (long) (i * 1.0e9 / hz), 0,
                i * (double) speed / hz, yaw, 0, SCALE, true, false);
        return result;
    }
}
