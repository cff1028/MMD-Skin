package com.shiroha.mmdskin.ui.spatial;

/** One menu opening per physical press, including presses while another screen owns input. */
final class DesktopMenuKeyState {
    private boolean held;

    boolean update(boolean clicked, boolean physicallyDown) {
        boolean opening = clicked && !held;
        held = physicallyDown;
        return opening;
    }
}
