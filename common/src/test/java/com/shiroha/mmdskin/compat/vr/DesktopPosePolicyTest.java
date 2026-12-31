package com.shiroha.mmdskin.compat.vr;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class DesktopPosePolicyTest {
    @Test void onlyLocalDesktopWorldAnimationCanOwnTheProceduralBody() {
        assertTrue(eligible(new boolean[10]));
        for (int reason = 0; reason < 10; reason++) {
            boolean[] blocked = new boolean[10]; blocked[reason] = true;
            assertFalse(eligible(blocked), "Exclusion " + reason);
        }
        assertFalse(DesktopPosePolicy.eligible(false, true, false, false, true, false,
                false, false, false, false, false, false));
        assertFalse(DesktopPosePolicy.eligible(true, false, false, false, true, false,
                false, false, false, false, false, false));
    }

    @Test void wadingDoesNotPretendToSwimAndCreativeFlightCanHover() {
        assertEquals(VrMovementMode.WATER, DesktopPosePolicy.movementMode(true, false, false, false, true));
        assertEquals(VrMovementMode.WATER, DesktopPosePolicy.movementMode(false, false, false, false, true));
        assertEquals(VrMovementMode.SWIM, DesktopPosePolicy.movementMode(false, false, false, true, true));
        assertEquals(VrMovementMode.FLIGHT, DesktopPosePolicy.movementMode(false, true, false, false, false));
        assertEquals(VrMovementMode.GLIDE, DesktopPosePolicy.movementMode(false, false, true, false, false));
        assertEquals(VrMovementMode.AIRBORNE, DesktopPosePolicy.movementMode(false, false, false, false, false));
    }

    private static boolean eligible(boolean[] blocked) {
        return DesktopPosePolicy.eligible(true, true, blocked[0], blocked[1], !blocked[2], blocked[3],
                blocked[4], blocked[5], blocked[6], blocked[7], blocked[8], blocked[9]);
    }
}
