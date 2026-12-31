package com.shiroha.mmdskin.ui.spatial.lumen.ui;

/** Logical crop shared by drawing and pointer mapping, with the panel's width in VR. */
public record SurfaceSpec(Anchor anchor, float x, float y, float width, float height,
                          float recommendedWidthMetres, boolean blocksWorldActions) {
    public enum Anchor { RIGHT_HAND, HEAD_STABLE }
    static final int DETAIL_HEADER_HEIGHT = 54;
    // Keep the page content and bottom navigation anchored when the header changes height.
    private static final int DETAIL_TOP = 148 - DETAIL_HEADER_HEIGHT;
    private static final SurfaceSpec DETAIL = new SurfaceSpec(Anchor.HEAD_STABLE, 180, DETAIL_TOP, 1080, 792 - DETAIL_TOP, 1.25f, true);
    private static final SurfaceSpec WRIST = new SurfaceSpec(Anchor.RIGHT_HAND,220,216,448,506,.42f,true);
    public static SurfaceSpec wrist() {return WRIST;}
    public static SurfaceSpec detail() {return DETAIL;}
}
