package com.shiroha.mmdskin.ui.spatial.lumen.ui;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PageTransitionTest {
    @Test void incomingDirectionIsMirroredWhileTheSourceFadesInPlace() {
        for (int destination : new int[]{0, 5}) {
            var animation = new PageTransition(2);
            int direction = Integer.compare(destination, 2);
            var old = animation.selected();
            animation.select(destination);
            var next = animation.selected();
            assertEquals(.2f * direction, next.offset);
            assertEquals(0, next.opacity);
            animation.advance(PageTransition.EXIT_SECONDS / 2);
            assertEquals(0, old.offset);
            assertEquals(.5f, old.opacity, .0001f);
            assertTrue(next.opacity > 0 && next.opacity < 1);
            assertTrue(next.offset * direction > 0 && next.offset * direction < .2f);
            animation.advance(PageTransition.EXIT_SECONDS / 2);
            assertEquals(0, old.offset);
            assertEquals(0, old.opacity);
            assertEquals(1, animation.layers().size());
            assertTrue(animation.moving());
            animation.advance(PageTransition.ENTER_SECONDS - PageTransition.EXIT_SECONDS);
            assertFalse(animation.moving());
            assertEquals(0, next.offset);
            assertEquals(1, next.opacity);
        }
    }

    @Test void reversingOrReselectingKeepsThePresentedPositionsOpacitiesAndPaintOrder() {
        var animation = new PageTransition(0);
        var home = animation.selected();
        animation.select(5);
        animation.advance(.07f);
        var settings = animation.selected();
        float homeX = home.offset, homeAlpha = home.opacity, settingsX = settings.offset, settingsAlpha = settings.opacity;
        animation.select(0);
        assertSame(home, animation.selected());
        assertSame(home, animation.layers().getFirst());
        assertEquals(homeX, home.offset);
        assertEquals(homeAlpha, home.opacity);
        assertEquals(settingsX, settings.offset);
        assertEquals(settingsAlpha, settings.opacity);
        animation.advance(.08f);
        assertEquals(homeX, home.offset);
        assertTrue(home.opacity > homeAlpha);
        assertEquals(settingsX, settings.offset);
        assertTrue(settings.opacity < settingsAlpha);
        animation.select(0);
        animation.advance(.201f);
        assertFalse(animation.moving());
        assertEquals(1, animation.layers().size());
    }

    @Test void rapidSelectionIsBoundedAndOnlyTheLastDestinationSurvives() {
        var animation = new PageTransition(0);
        for (int i = 0; i < 120; i++) {
            animation.select((i * 5) % 6);
            animation.advance(i % 3 == 0 ? 0 : .011f);
            assertEquals(animation.layers().size(), animation.layers().stream().map(l -> l.index).distinct().count());
            assertTrue(animation.layers().size() <= 6);
            for (var layer : animation.layers()) {
                assertTrue(Math.abs(layer.offset) <= .2f);
                assertTrue(layer.opacity >= 0 && layer.opacity <= 1);
            }
        }
        animation.advance(2);
        assertEquals(1, animation.layers().size());
        assertEquals((119 * 5) % 6, animation.selected().index);
        assertFalse(animation.moving());
    }

    @Test void zeroTimeRepaintAndReducedMotionDoNotLeaveStaleLayers() {
        var animation = new PageTransition(3);
        animation.select(1);
        animation.advance(0);
        animation.advance(Float.NaN);
        assertEquals(-.2f, animation.selected().offset);
        animation.select(3);
        assertFalse(animation.moving());
        animation.select(1);
        animation.advance(.03f);
        animation.snapTo(1);
        animation.advance(1);
        assertEquals(1, animation.layers().size());
        assertEquals(0, animation.selected().offset);
        assertEquals(1, animation.selected().opacity);
        assertFalse(animation.moving());
    }
}
