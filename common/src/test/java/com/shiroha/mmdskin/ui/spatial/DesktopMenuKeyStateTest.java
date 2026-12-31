package com.shiroha.mmdskin.ui.spatial;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class DesktopMenuKeyStateTest {
    @Test void heldKeyAndAutomaticRepeatsCannotReopenUntilRelease() {
        var key = new DesktopMenuKeyState();
        assertTrue(key.update(true, true));
        assertFalse(key.update(false, true)); // Screen clears the game key state, physical key stays down.
        assertFalse(key.update(true, true)); // Auto-repeat after closing the menu.
        assertFalse(key.update(false, false));
        assertTrue(key.update(true, true));
    }

    @Test void aPressInAnotherScreenCannotLeakWhenThatScreenCloses() {
        var key = new DesktopMenuKeyState();
        assertFalse(key.update(false, true)); // Native child consumed the original press.
        assertFalse(key.update(true, true)); // Repeat reaches gameplay after leaving the child.
        assertFalse(key.update(false, false));
        assertTrue(key.update(true, false)); // Full press and release between two client ticks.
        assertFalse(key.update(false, false));
    }
}
