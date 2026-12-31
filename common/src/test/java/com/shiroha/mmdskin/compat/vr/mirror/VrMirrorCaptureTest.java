package com.shiroha.mmdskin.compat.vr.mirror;

import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class VrMirrorCaptureTest {
    @Test void finalOutputCropIncludesTheBilinearAndMaterialFootprintAtEveryEdge() {
        assertEquals(new VrMirrorGeometry.PixelRect(0, 0, 640, 480), VrMirrorGeometry.Uv.FULL.pixels(640, 480));
        var uv = new VrMirrorGeometry.Uv(.25f, .5f, .75f, 1);
        assertEquals(new VrMirrorGeometry.PixelRect(156, 236, 328, 244), uv.pixels(640, 480));
    }

    @Test void oneBucketOfSustainedOverdrawIsReleasedButMomentaryHeadMotionDoesNotResize() {
        var sizing = new VrMirrorCapture.Resolution();
        var large = sizing.update(1536, 1664, 0);
        assertEquals(large, sizing.update(1408, 1536, 10));
        assertEquals(large, sizing.update(1536, 1664, 1_000_000_000L));
        assertEquals(large, sizing.update(1408, 1536, 1_010_000_000L));
        assertEquals(new VrMirrorCapture.Size(1408, 1536), sizing.update(1408, 1536, 2_520_000_000L));
    }

    private final Matrix4f projection = new Matrix4f().perspective((float) Math.PI / 2, 1, .02f, 256);
    private VrMirrorCapture plan(double distance, Vec3 eye) {
        return VrMirrorCapture.plan(new VrMirrorGeometry(new Vec3(0, 0, -distance), new Quaternionf()),
                eye, new Matrix4f(), projection, 1600, 1600, 16384);
    }
    @Test void closeMirrorUsesEyeResolutionForTheVisiblePatchInsteadOfMagnifyingTheFullTexture() {
        var far = plan(2, Vec3.ZERO); var close = plan(.12, Vec3.ZERO);
        assertNotNull(far); assertNotNull(close);
        assertEquals(VrMirrorGeometry.Region.FULL, far.region());
        assertTrue(close.region().width() < .25f && close.region().height() < .25f);
        assertTrue(close.width() >= 1600 * 1.2 && close.height() >= 1600 * 1.2);
        // Previously only ~137 pixels of the 1280px full-height image covered this view.
        assertTrue(close.height() / close.region().height() > 10 * 1280 / VrMirrorGeometry.HEIGHT);
    }
    @Test void bothEyesKeepTheirOwnCropAndOffAxisMirrorProjection() {
        var mirror = new VrMirrorGeometry(new Vec3(0, 0, -.12), new Quaternionf());
        var left = plan(.12, new Vec3(-.032, .01, 0)); var right = plan(.12, new Vec3(.032, .01, 0));
        assertTrue(left.region().left() < right.region().left());
        for (double eyeX : new double[]{-.032, .032}) {
            Vec3 eye = new Vec3(eyeX, .01, 0); var region = plan(.12, eye).region();
            var reflected = mirror.reflectedView(eye, 256, region);
            var matrix = new Matrix4f(reflected.projection()).mul(reflected.rotation());
            for (int x = 0; x < 2; x++) for (int y = 0; y < 2; y++) {
                Vec3 corner = mirror.point(x == 0 ? region.left() : region.right(), y == 0 ? region.bottom() : region.top()).subtract(reflected.eye());
                Vector3f ndc = matrix.transformProject(new Vector3f((float)corner.x, (float)corner.y, (float)corner.z));
                assertEquals(x == 0 ? 1 : -1, ndc.x, 1e-5);
                assertEquals(y == 0 ? -1 : 1, ndc.y, 1e-5);
            }
        }
    }
    @Test void tiltedNearPlaneCrossingIsClippedAndAllocationsRemainBounded() {
        var mirror = new VrMirrorGeometry(new Vec3(0, 0, -.2), new Quaternionf().rotationY(1.2f));
        for (int limit : new int[]{1024, 16384}) {
            var capture = VrMirrorCapture.plan(mirror, Vec3.ZERO, new Matrix4f(), projection, 8192, 8192, limit);
            assertNotNull(capture);
            assertTrue(capture.width() <= limit);
            assertTrue(capture.height() <= limit);
            assertTrue(mirror.reflectedView(Vec3.ZERO, 256, capture.region()).projection().isFinite());
        }
    }
    @Test void invisibleAndBackFacingMirrorsDoNotAllocate() {
        var mirror = new VrMirrorGeometry(new Vec3(0, 0, -2), new Quaternionf());
        assertNull(VrMirrorCapture.plan(mirror, Vec3.ZERO, new Matrix4f().rotationY((float)Math.PI), projection, 1600, 1600, 4096));
        assertNull(VrMirrorCapture.plan(mirror, new Vec3(0,0,-3), new Matrix4f(), projection, 1600, 1600, 4096));
        assertNull(VrMirrorCapture.plan(mirror, Vec3.ZERO, new Matrix4f(), projection, 0, 0, 4096));
    }
    @Test void resolutionReusesBothEyesAndShrinksAfterMovingAwayWithoutChurning() {
        var sizing = new VrMirrorCapture.Resolution();
        assertEquals(new VrMirrorCapture.Size(2560,2560), sizing.update(2560,2560,0));
        assertEquals(new VrMirrorCapture.Size(2560,2560), sizing.update(640,1024,10));
        assertEquals(new VrMirrorCapture.Size(2560,2560), sizing.update(768,1152,1_000_000_000L));
        assertEquals(new VrMirrorCapture.Size(768,1152), sizing.update(640,1024,1_600_000_000L));
        assertEquals(new VrMirrorCapture.Size(2560,2560), sizing.update(2560,2560,1_700_000_000L));
        sizing.update(640,1024,1_800_000_000L);
        sizing.update(2560,2560,2_000_000_000L); // Other eye still needs the large target.
        assertEquals(new VrMirrorCapture.Size(2560,2560), sizing.update(640,1024,3_400_000_000L));
        sizing.reset();
        assertEquals(new VrMirrorCapture.Size(640,1024), sizing.update(640,1024,4_000_000_000L));
    }
}
