package com.shiroha.mmdskin.compat.vr;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class DesktopWaterSurfaceTest {
    @Test void flowingWaterUsesItsActualPartialHeight() {
        var height = DesktopWaterSurface.sample((x, y, z) -> y == 64 ? .625 : Double.NaN,
                .5, 64.1, .5, .6, 1.8, -64, 319);
        assertEquals(64.625, height);
    }

    @Test void submergedBodyFindsTheTopOfTheConnectedColumn() {
        var height = DesktopWaterSurface.sample((x, y, z) -> y >= 50 && y < 70 ? 1 : y == 70 ? .875 : Double.NaN,
                .5, 54, .5, .6, .6, -64, 319);
        assertEquals(70.875, height, "The current block ceiling is not the water surface");
    }

    @Test void dryFeetAndUnrelatedWaterAboveOrBelowDoNotInventSurfaceContact() {
        assertTrue(Double.isNaN(DesktopWaterSurface.sample((x, y, z) -> y == 60 || y == 68 ? 1 : Double.NaN,
                .5, 64, .5, .6, 1.8, -64, 319)));
        assertTrue(Double.isNaN(DesktopWaterSurface.sample((x, y, z) -> Double.NaN,
                .5, 64, .5, .6, 1.8, -64, 319)));
    }

    @Test void partiallyContactedFlowingEdgeUsesTheLowerWaterPlane() {
        var height = DesktopWaterSurface.sample((x, y, z) -> y == 64 ? x == 0 ? .875 : .5 : Double.NaN,
                .95, 64.1, .5, .6, 1.8, -64, 319);
        assertEquals(64.5, height);
    }
}
