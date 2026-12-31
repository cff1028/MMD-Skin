package com.shiroha.mmdskin.ui.spatial.lumen.model;

/** Pan is measured in logical panel pixels so dragging follows the desktop cursor at every zoom. */
public record WorkbenchCamera(float yaw, float pitch, float zoom, float panX, float panY) {
    public static final int WIDTH = 298, HEIGHT = 206;
}
