package com.shiroha.mmdskin.ui.spatial.lumen.ui;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class DisclosureMotionTest {
    @Test void reversingKeepsThePresentedGeometryAndRetracesIt() {
        var drawer = new DisclosureMotion(false);
        drawer.set(true, false);
        drawer.advance(.04f, .2f, false);
        float early = drawer.value();
        drawer.advance(.06f, .2f, false);
        float middle = drawer.between(216, 428);
        drawer.set(false, false);
        assertEquals(middle, drawer.between(216, 428));
        drawer.advance(.06f, .2f, false);
        assertEquals(.5f, drawer.previous(), .0001f);
        assertEquals(early, drawer.value(), .0001f);
        drawer.advance(.2f, .2f, false);
        assertEquals(216, drawer.between(216, 428));
        assertFalse(drawer.moving());
    }

    @Test void frameRateAndZeroTimeRepaintsDoNotChangeTheDestination() {
        for (int fps : new int[]{30, 72, 90, 120}) {
            var fold = new DisclosureMotion(false);
            fold.set(true, false);
            for (int i = 0; i < fps; i++) {
                fold.advance(1f / fps, .2f, false);
                float progress = fold.value();
                fold.advance(0, .2f, false);
                assertEquals(progress, fold.value());
            }
            assertEquals(1, fold.value());
            fold.set(false, false);
            fold.advance(.02f, .2f, false);
            fold.advance(0, .2f, true);
            assertEquals(0, fold.value());
            assertFalse(fold.moving());
        }
    }

    @Test void anchorsFollowChangesAboveAndWithinTheViewportOnlyOnce() {
        // Two different disclosures resize in opposite directions in the same frame.
        for (float[] sample : new float[][]{{0,0}, {50,25}, {124,74}, {158,133}, {300,350}}) {
            var flow = new DisclosureMotion.Flow(sample[0]);
            flow.resize(100, 50);
            flow.fixed(24);
            flow.resize(136, 236);
            flow.fixed(80);
            assertTrue(flow.changed);
            assertEquals(390, flow.height);
            assertEquals(sample[1], flow.offset, .001f);
        }
    }
}
