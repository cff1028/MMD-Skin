package com.shiroha.mmdskin.ui.spatial.lumen.ui;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SidebarHandleTest {
    @Test void theCornersExchangeSidesWhileTheHandleIsParked() {
        float size = SidebarHandle.SIZE;
        assertEquals(0, SidebarHandle.cornerProgress(0));
        assertEquals(.5f, SidebarHandle.cornerProgress(size / 2));
        float previous = 0;
        for (float width = 1; width <= size; width++) {
            assertEquals(0, SidebarHandle.offset(width, size));
            float current = SidebarHandle.cornerProgress(width);
            assertTrue(current > previous);
            previous = current;
        }
        assertEquals(1, previous);
        assertEquals(1, SidebarHandle.cornerProgress(224));
        assertEquals(.125f, SidebarHandle.offset(size + .125f, size));
    }

    @Test void theVisibleButtonAndItsRayTargetStayTogetherInBothDirections() {
        var drawer = new DisclosureMotion(false);
        for (boolean open : new boolean[]{true, false}) {
            drawer.set(open, false);
            for (int frame = 0; frame < 60; frame++) {
                drawer.advance(.004f, .22f, false);
                float width = drawer.between(0, 224);
                float x = SidebarHandle.offset(width, SidebarHandle.SIZE);
                float hitX = SidebarHandle.offset(width, SidebarHandle.HIT_SIZE);
                assertEquals(Math.max(SidebarHandle.SIZE, width), x + SidebarHandle.SIZE, .0001f);
                assertTrue(hitX <= x && hitX + SidebarHandle.HIT_SIZE >= x + SidebarHandle.SIZE - .0001f);
                if (x > 0) assertEquals(1, SidebarHandle.cornerProgress(width));
            }
        }
    }
}
