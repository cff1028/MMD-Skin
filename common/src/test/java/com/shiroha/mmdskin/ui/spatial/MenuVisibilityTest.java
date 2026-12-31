package com.shiroha.mmdskin.ui.spatial;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class MenuVisibilityTest {
    @Test void opensAndClosesOnTheSameCurveWithOneSmallRebound() {
        var visibility = new MenuVisibility();
        float[] scales = new float[101], alphas = new float[101];
        double step = MenuVisibility.DURATION / 100.0;
        visibility.setOpen(true, false);
        for (int i = 0; i <= 100; i++) {
            if (i > 0) visibility.advance(step, false);
            scales[i] = visibility.scale();
            alphas[i] = visibility.opacity();
            if (i > 0) {
                assertTrue(alphas[i] >= alphas[i-1]);
                if (i <= 68) assertTrue(scales[i] >= scales[i-1]);
                else assertTrue(scales[i] <= scales[i-1]);
            }
        }
        assertEquals(.88f, scales[0]);
        assertEquals(1.016f, scales[68], .00001f);
        assertEquals(1, scales[100], .00001f);
        assertEquals(0, alphas[0]);
        assertEquals(1, alphas[100], .00001f);
        visibility.setOpen(false, false);
        for (int i = 99; i >= 0; i--) {
            visibility.advance(step, false);
            assertEquals(scales[i], visibility.scale(), .00001f);
            assertEquals(alphas[i], visibility.opacity(), .00001f);
        }
        assertTrue(visibility.closed());
    }

    @Test void rapidReversalRetainsCurrentPoseAndFadeAndDoesNotRestartTheClock() {
        var visibility = new MenuVisibility();
        visibility.setOpen(true, false);
        visibility.advance(.09, false);
        float scale = visibility.scale(), alpha = visibility.opacity();
        visibility.setOpen(false, false);
        assertEquals(scale, visibility.scale());
        assertEquals(alpha, visibility.opacity());
        visibility.advance(.035, false);
        visibility.setOpen(true, false);
        visibility.advance(.035, false);
        assertEquals(scale, visibility.scale(), .00001f);
        assertEquals(alpha, visibility.opacity(), .00001f);
        visibility.setOpen(false, false);
        visibility.advance(.091, false);
        assertTrue(visibility.closed());
    }

    @Test void reducedMotionAndLongFramesReachAnExactEndpoint() {
        var visibility = new MenuVisibility();
        visibility.setOpen(true, true);
        assertEquals(1, visibility.opacity());
        assertEquals(1, visibility.scale());
        visibility.setOpen(false, false);
        visibility.advance(.02, false);
        visibility.advance(0, true);
        assertTrue(visibility.closed());
        visibility.setOpen(true, false);
        visibility.advance(Double.NaN, false);
        assertEquals(0, visibility.opacity());
        visibility.advance(2, false);
        assertEquals(1, visibility.opacity());
    }
}
