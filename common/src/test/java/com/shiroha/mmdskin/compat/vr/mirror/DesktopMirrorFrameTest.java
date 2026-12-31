package com.shiroha.mmdskin.compat.vr.mirror;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class DesktopMirrorFrameTest {
    @Test void highPreparationThenReflectedAndMainDrawShareOneNativePose() {
        var pose=new DesktopMirrorFrame.Pose();
        assertTrue(pose.consume(100));
        assertFalse(pose.consume(100));assertFalse(pose.consume(100));
        assertTrue(pose.consume(101));assertFalse(pose.consume(101));
    }
    @Test void lowAfterWorldDoesNotAdvanceAgainAndModelsHaveIndependentState() {
        var first=new DesktopMirrorFrame.Pose();var second=new DesktopMirrorFrame.Pose();
        assertTrue(first.consume(20));assertFalse(first.consume(20));
        assertTrue(second.consume(20));assertFalse(second.consume(20));
        assertTrue(first.consume(21));
    }
    @Test void outerRenderClockDoesNotAdvanceMerelyForReadingAnotherPass() {
        long before=DesktopMirrorFrame.current();DesktopMirrorFrame.begin();
        long current=DesktopMirrorFrame.current();assertEquals(before+1,current);
        assertEquals(current,DesktopMirrorFrame.current());
    }
}
