package com.shiroha.mmdskin.compat.vr.mirror;

/** Captured presses remain consumed until release, even when the interaction gate disappears. */
final class DesktopMirrorInputState {
    private boolean leftOwned, rightOwned, dragging, hovered;

    void update(boolean eligible, boolean hit, boolean leftDown, boolean rightDown) {
        if (!leftDown) { leftOwned = false; dragging = false; }
        if (!rightDown) rightOwned = false;
        hovered = eligible && hit;
        if (!eligible) dragging = false;
    }
    boolean press(int button, boolean surface) {
        if (!hovered) return false;
        if (button == 0) { leftOwned = true; dragging = surface; return true; }
        if (button == 1) { rightOwned = true; return true; }
        return false;
    }
    boolean release(int button) {
        if (button == 0) { boolean owned = leftOwned; leftOwned = dragging = false; return owned; }
        if (button == 1) { boolean owned = rightOwned; rightOwned = false; return owned; }
        return false;
    }
    void cancel() { hovered = dragging = false; }
    void reset() { cancel(); leftOwned = rightOwned = false; }
    boolean hovered() { return hovered; }
    boolean dragging() { return dragging; }
    boolean blocksAttack() { return hovered || leftOwned; }
    boolean blocksUse() { return hovered || rightOwned || dragging; }
}
