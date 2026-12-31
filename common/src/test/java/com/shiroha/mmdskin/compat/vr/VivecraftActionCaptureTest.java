package com.shiroha.mmdskin.compat.vr;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class VivecraftActionCaptureTest {
    public enum Hand { RIGHT, LEFT }
    public static class Action {
        final boolean[] enabled = {false, true};
        boolean handed = true;
        public boolean isHanded() { return handed; }
        public boolean isEnabledRaw() { return enabled[0] || handed && enabled[1]; }
        public boolean isEnabledRaw(Hand hand) { return enabled[hand.ordinal()]; }
        public void setEnabled(boolean value) { enabled[0] = value; if (handed) enabled[1] = value; }
        public void setEnabled(Hand hand, boolean value) { enabled[hand.ordinal()] = value; }
    }

    @Test void restoresDifferentInitialHandStatesInsteadOfEnablingBoth() throws Exception {
        var action = new Action();
        var capture = new VivecraftActionCapture(action);
        capture.disable();
        assertArrayEquals(new boolean[]{false, false}, action.enabled);
        capture.restore();
        assertArrayEquals(new boolean[]{false, true}, action.enabled);
    }

    @Test void closingUnderHeldInputWaitsForRealReleaseThenRestoresBothHands() throws Exception {
        var action = new Action();
        var capture = new VivecraftActionCapture(action);
        assertFalse(capture.shouldRelease(true, true, true, false));
        capture.disable();
        assertFalse(capture.shouldRelease(false, true, true, false));
        assertFalse(capture.shouldRelease(false, true, false, false), "Inactive action set is not evidence of releasing the grip");
        assertTrue(capture.shouldRelease(false, true, false, true));
        capture.restore();
        assertArrayEquals(new boolean[]{false, true}, action.enabled);
    }

    @Test void stoppedSessionAndNeverPressedCaptureCanReleaseWithoutSticking() throws Exception {
        var action = new Action();
        var capture = new VivecraftActionCapture(action);
        assertTrue(capture.shouldRelease(false, true, false, false));
        assertFalse(capture.shouldRelease(true, true, true, false));
        assertTrue(capture.shouldRelease(false, false, true, false));
    }

    @Test void ordinaryDisabledBindingRemainsDisabledAfterCapture() throws Exception {
        var action = new Action(); action.handed = false;
        var capture = new VivecraftActionCapture(action);
        capture.disable(); capture.restore();
        assertFalse(action.enabled[0]);
    }
}
