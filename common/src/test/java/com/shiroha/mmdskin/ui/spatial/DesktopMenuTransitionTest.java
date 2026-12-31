package com.shiroha.mmdskin.ui.spatial;

import com.shiroha.mmdskin.ui.spatial.lumen.ui.SurfaceSpec;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class DesktopMenuTransitionTest {
    @Test void contentsCrossfadeAndBothDirectionsHaveOneSmallRebound() {
        var motion = new DesktopMenuTransition();
        for (var destination : new SurfaceSpec[]{SurfaceSpec.wrist(), SurfaceSpec.detail()}) {
            boolean expanding = destination.equals(SurfaceSpec.detail());
            motion.select(destination, false);
            assertEquals(expanding ? 0 : 1, motion.detailAmount());
            assertEquals(0, motion.contentMix());
            motion.advance(.0735, false);
            assertEquals(.5f, motion.contentMix(), .00001f);
            assertTrue(motion.detailAmount() > 0 && motion.detailAmount() < 1);
            motion.advance(.070, false);
            assertEquals(expanding ? 1.03f : -.03f, motion.detailAmount(), .00001f);
            assertTrue(motion.contentMix() < 1);
            motion.advance(.0035, false);
            assertEquals(1, motion.contentMix());
            motion.advance(.059, false);
            assertTrue(expanding ? motion.detailAmount() > 1 : motion.detailAmount() < 0);
            motion.advance(.004, false);
            assertEquals(expanding ? 1 : 0, motion.detailAmount());
        }
    }

    @Test void reversalKeepsTheCurrentSizeAndVelocityEvenOnConsecutiveFrames() {
        var motion = new DesktopMenuTransition();
        motion.select(SurfaceSpec.wrist(), false);
        motion.advance(.084, false);
        float previous = motion.detailAmount();
        motion.advance(.0001, false);
        float current = motion.detailAmount();
        motion.select(SurfaceSpec.detail(), false);
        assertEquals(current, motion.detailAmount());
        motion.advance(.0001, false);
        assertEquals(current - previous, motion.detailAmount() - current, .00001);
        for (int i = 0; i < 40; i++) {
            current = motion.detailAmount();
            motion.select(i % 2 == 0 ? SurfaceSpec.wrist() : SurfaceSpec.detail(), false);
            assertEquals(current, motion.detailAmount());
            motion.advance(.017, false);
            assertTrue(motion.detailAmount() > -.1 && motion.detailAmount() < 1.1);
        }
        motion.advance(2, false);
        assertEquals(1, motion.detailAmount());
        assertEquals(1, motion.contentMix());
    }

    @Test void reducedMotionAndFreshSessionsDiscardEarlierMotion() {
        var motion = new DesktopMenuTransition();
        motion.select(SurfaceSpec.wrist(), false);
        motion.advance(.07, false);
        float current = motion.detailAmount();
        motion.advance(Double.NaN, false);
        assertEquals(current, motion.detailAmount());
        motion.advance(0, true);
        assertEquals(0, motion.detailAmount());
        assertEquals(1, motion.contentMix());
        motion.select(SurfaceSpec.detail(), true);
        assertEquals(1, motion.detailAmount());
        assertEquals(1, motion.contentMix());
    }
}
