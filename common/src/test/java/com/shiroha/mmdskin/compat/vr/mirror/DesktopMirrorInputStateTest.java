package com.shiroha.mmdskin.compat.vr.mirror;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class DesktopMirrorInputStateTest {
    @Test void absentGateOrMissNeverConsumesOrdinaryActions() {
        for (boolean gate : new boolean[]{false,true}) for (boolean hit : new boolean[]{false,true}) {
            if (gate && hit) continue;
            var state=new DesktopMirrorInputState();
            state.update(gate,hit,true,true);
            assertFalse(state.hovered());
            assertFalse(state.press(0,true));assertFalse(state.press(1,true));
            assertFalse(state.blocksAttack());assertFalse(state.blocksUse());
        }
    }
    @Test void rayHoverDoesNotStartDraggingFromAnAlreadyHeldWorldAttack() {
        var state=new DesktopMirrorInputState();
        state.update(false,false,true,false);
        state.update(true,true,true,false);
        assertTrue(state.hovered());assertFalse(state.dragging());
        state.update(true,false,true,false);
        assertFalse(state.blocksAttack());assertFalse(state.blocksUse());
    }
    @Test void surfacePressDragsUntilReleaseAndConsumesBothEdges() {
        var state=new DesktopMirrorInputState();state.update(true,true,true,false);
        assertTrue(state.press(0,true));assertTrue(state.dragging());
        state.update(true,false,true,false); // A grab remains owned when the cursor leaves its original hit.
        assertTrue(state.dragging());assertTrue(state.blocksAttack());assertTrue(state.blocksUse());
        assertTrue(state.release(0));state.update(true,false,false,false);
        assertFalse(state.dragging());assertFalse(state.blocksAttack());assertFalse(state.blocksUse());
    }
    @Test void releasingGateCancelsDragWithoutTurningHeldMouseIntoMining() {
        var state=new DesktopMirrorInputState();state.update(true,true,true,false);state.press(0,true);
        state.update(false,false,true,false);
        assertFalse(state.hovered());assertFalse(state.dragging());assertTrue(state.blocksAttack());
        assertFalse(state.blocksUse());assertFalse(state.press(1,false));
        state.update(true,true,true,false); // Holding the old click cannot resume the cancelled drag.
        assertFalse(state.dragging());assertTrue(state.release(0));
        state.update(false,false,false,false);assertFalse(state.blocksAttack());
    }
    @Test void focusOrScreenCancellationKeepsOnlyTheOwnedPressUntilPhysicalRelease() {
        var state=new DesktopMirrorInputState();state.update(true,true,true,false);state.press(0,true);
        state.cancel();assertFalse(state.dragging());assertFalse(state.hovered());assertTrue(state.blocksAttack());
        state.update(false,false,true,false);assertTrue(state.blocksAttack());
        state.update(false,false,false,false);assertFalse(state.blocksAttack());
    }
    @Test void clickingOffOrQualityControlNeverBeginsADragOrLeaksItsPress() {
        var state=new DesktopMirrorInputState();state.update(true,true,true,false);
        assertTrue(state.press(0,false));assertFalse(state.dragging());
        state.cancel();state.update(false,false,true,false); // OFF removes the mirror during mouse-down.
        assertTrue(state.blocksAttack());assertTrue(state.release(0));
        assertFalse(state.blocksAttack());
    }
    @Test void rightClickIsConsumedOnlyWhileOverAnInteractiveMirrorOrUntilItsRelease() {
        var state=new DesktopMirrorInputState();state.update(true,true,false,true);
        assertTrue(state.press(1,false));assertFalse(state.dragging());
        state.update(false,false,false,true);assertTrue(state.blocksUse());assertFalse(state.blocksAttack());
        assertTrue(state.release(1));assertFalse(state.blocksUse());
    }
    @Test void enteringRealVrReleasesAllDesktopOwnership() {
        var state=new DesktopMirrorInputState();state.update(true,true,true,true);state.press(0,true);state.press(1,false);
        state.reset();assertFalse(state.blocksAttack());assertFalse(state.blocksUse());
        assertFalse(state.release(0));assertFalse(state.release(1));assertFalse(state.dragging());
    }
}
