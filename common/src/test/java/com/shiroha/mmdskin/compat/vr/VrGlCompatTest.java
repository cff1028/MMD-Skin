package com.shiroha.mmdskin.compat.vr;

import org.junit.jupiter.api.Test;
import org.lwjgl.opengl.GL11;

import static org.junit.jupiter.api.Assertions.*;

class VrGlCompatTest {
    @Test
    void floatOnlyRendererRestoresANonDefaultDepthRangeWithoutCallingDesktopEntries() {
        var functions = new VrGlCompat.DepthFunctions(false, true, false, true, false, true);
        var driver = new Driver(false);
        driver.near = .125;
        driver.far = .875;
        var saved = VrGlCompat.captureDepthRange(functions, driver);
        VrGlCompat.setDepthRange(functions, driver, 0, .02);
        assertEquals((double) .02f, driver.far);
        VrGlCompat.setDepthRange(functions, driver, saved.near(), saved.far());
        assertEquals(.125, driver.near);
        assertEquals(.875, driver.far);
        assertEquals(1, driver.floatQueries);
        assertEquals(2, driver.floatRanges);
        assertEquals(0, driver.doubleCalls);
    }

    @Test
    void rendererWithDesktopEntriesRetainsFullPrecisionEvenWhenFloatAlternativesExist() {
        var functions = new VrGlCompat.DepthFunctions(true, true, true, true, true, true);
        var driver = new Driver(true);
        driver.near = .123456789123;
        driver.far = .876543210987;
        var saved = VrGlCompat.captureDepthRange(functions, driver);
        VrGlCompat.setDepthRange(functions, driver, 0, 1);
        VrGlCompat.setDepthRange(functions, driver, saved.near(), saved.far());
        assertEquals(.123456789123, driver.near);
        assertEquals(.876543210987, driver.far);
        assertEquals(0, driver.floatQueries + driver.floatRanges);
        assertEquals(3, driver.doubleCalls);
    }

    @Test
    void queryAndSetterCapabilitiesAreIndependent() {
        var functions = new VrGlCompat.DepthFunctions(false, true, true, false, true, false);
        var driver = new Driver(true);
        driver.near = .25;
        driver.far = .75;
        var saved = VrGlCompat.captureDepthRange(functions, driver);
        VrGlCompat.setDepthRange(functions, driver, saved.near(), saved.far());
        assertEquals(1, driver.floatQueries);
        assertEquals(1, driver.doubleCalls);
        assertTrue(functions.canQuery() && functions.canSetRange());
    }

    @Test
    void clearDepthUsesAvailableFloatEntryWithoutDesktopRuntime() {
        var functions = new VrGlCompat.DepthFunctions(false, true, false, true, false, true);
        var driver = new Driver(false);
        VrGlCompat.clearDepth(functions, driver, .75);
        assertEquals(.75, driver.clear);
        assertEquals(1, driver.floatClears);
        assertEquals(0, driver.doubleCalls);
    }

    @Test
    void missingFunctionsFailBeforeCallingAnyDriverEntry() {
        var functions = new VrGlCompat.DepthFunctions(false, false, false, false, false, false);
        var driver = new Driver(false);
        assertThrows(UnsupportedOperationException.class, () -> VrGlCompat.captureDepthRange(functions, driver));
        assertThrows(UnsupportedOperationException.class, () -> VrGlCompat.setDepthRange(functions, driver, 0, 1));
        assertThrows(UnsupportedOperationException.class, () -> VrGlCompat.clearDepth(functions, driver, 1));
        assertEquals(0, driver.doubleCalls + driver.floatQueries + driver.floatRanges + driver.floatClears);
        assertFalse(functions.canQuery() || functions.canSetRange() || functions.canClear());
    }

    private static final class Driver implements VrGlCompat.DepthAccess {
        final boolean desktop;
        double near, far = 1, clear = 1;
        int doubleCalls, floatQueries, floatRanges, floatClears;
        Driver(boolean desktop) { this.desktop = desktop; }
        private void desktopCall() {
            if (!desktop) fail("Attempted an unavailable desktop GL entry point");
            doubleCalls++;
        }
        public void queryDouble(int name, double[] values) {
            desktopCall();
            assertEquals(GL11.GL_DEPTH_RANGE, name);
            values[0] = near; values[1] = far;
        }
        public void queryFloat(int name, float[] values) {
            floatQueries++;
            assertEquals(GL11.GL_DEPTH_RANGE, name);
            values[0] = (float) near; values[1] = (float) far;
        }
        public void rangeDouble(double near, double far) { desktopCall(); this.near = near; this.far = far; }
        public void rangeFloat(float near, float far) { floatRanges++; this.near = near; this.far = far; }
        public void clearDouble(double depth) { desktopCall(); clear = depth; }
        public void clearFloat(float depth) { floatClears++; clear = depth; }
    }
}
