package com.shiroha.mmdskin.compat.vr;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class VrMovementModeTest {
    @Test void blockedStatesAlwaysDisableProceduralMotion() {
        assertEquals(VrMovementMode.DISABLED, VrMovementMode.select(true, false, true, true, true, true));
    }

    @Test void flyingIncludesStationaryHoverAndOverridesTheGroundFlag() {
        assertEquals(VrMovementMode.FLIGHT, VrMovementMode.select(false, false, true, false, false, false));
        assertEquals(VrMovementMode.FLIGHT, VrMovementMode.select(false, true, true, false, false, false));
        assertEquals(VrMovementMode.GLIDE, VrMovementMode.select(false, false, true, true, false, false));
    }

    @Test void waterDistinguishesSwimmingTreadingAndShallowWading() {
        assertEquals(VrMovementMode.SWIM, VrMovementMode.select(false, true, false, false, true, true));
        assertEquals(VrMovementMode.WATER, VrMovementMode.select(false, false, false, false, false, true));
        assertEquals(VrMovementMode.GROUND, VrMovementMode.select(false, true, false, false, false, true));
    }

    @Test void noCombinationOfWaterGroundOrFlightCanSubstituteForTheSwimmingFlag() {
        for (boolean grounded : new boolean[]{false, true}) {
            for (boolean flying : new boolean[]{false, true}) {
                for (boolean gliding : new boolean[]{false, true}) {
                    for (boolean inWater : new boolean[]{false, true}) {
                        assertNotEquals(VrMovementMode.SWIM,
                                VrMovementMode.select(false, grounded, flying, gliding, false, inWater));
                    }
                }
            }
        }
    }

    @Test void authoritativeSwimmingFlagSurvivesRemoteFluidDetectionTimingDifferences() {
        assertEquals(VrMovementMode.SWIM, VrMovementMode.select(false, false, false, false, true, false));
        // A visual crawl pose without the gameplay flag remains ordinary grounded movement.
        assertEquals(VrMovementMode.GROUND, VrMovementMode.select(false, true, false, false, false, false));
    }

    @Test void floatingRetainsExistingWaterPriorityAndIsAValidNativeMode() {
        assertEquals(VrMovementMode.WATER, VrMovementMode.select(false, false, true, false, false, true));
        assertEquals(VrMovementMode.WATER, VrMovementMode.select(false, false, false, true, false, true));
        assertEquals(VrMovementMode.DISABLED, VrMovementMode.select(true, false, false, false, false, true));
        assertTrue(VrMovementMode.isValid(VrMovementMode.WATER));
        assertFalse(VrMovementMode.isValid(VrMovementMode.WATER + 1));
        assertFalse(VrMovementMode.isValid(-1));
    }

    @Test void ordinaryJumpingAndFallingUseAirborneUntilLanding() {
        assertEquals(VrMovementMode.AIRBORNE, VrMovementMode.select(false, false, false, false, false, false));
        assertEquals(VrMovementMode.GROUND, VrMovementMode.select(false, true, false, false, false, false));
    }
}
