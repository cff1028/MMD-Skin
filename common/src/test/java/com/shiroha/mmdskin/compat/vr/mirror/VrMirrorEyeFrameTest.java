package com.shiroha.mmdskin.compat.vr.mirror;

import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.joml.Vector4f;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class VrMirrorEyeFrameTest {
    @Test void shadedFallbackClipsAtTheGlassAndSamplesItsFourCorners() {
        var mirror = new VrMirrorGeometry(new Vec3(0, 1, -2), new Quaternionf().rotationZ(.3f));
        var patch = new VrMirrorGeometry.Region(-.51f, -.93f, .38f, .71f);
        var fallback = mirror.reflectedView(new Vec3(1.8, 1.65, -.3), 256, patch).planeFrame();
        var p = fallback.view().projection();
        assertEquals(0f, p.m20());
        assertEquals(0f, p.m21());
        var vp = new Matrix4f(p).mul(fallback.view().rotation());
        for (float x : new float[]{patch.left(), patch.right()}) for (float y : new float[]{patch.bottom(), patch.top()}) {
            var ray = mirror.point(x, y).subtract(fallback.view().eye()).toVector3f();
            var ndc = vp.transformProject(ray);
            assertEquals(x == patch.left() ? fallback.uv().right() : fallback.uv().left(), (ndc.x + 1) / 2, 1e-5);
            assertEquals(y == patch.top() ? fallback.uv().top() : fallback.uv().bottom(), (ndc.y + 1) / 2, 1e-5);
            assertEquals(-1f, ndc.z, 1e-5);
        }
    }

    @Test void terrainCullingKeepsBoxesCrossingAnAngledMirrorAndSkipsBoxesEntirelyBehind() {
        var mirror = new VrMirrorGeometry(new Vec3(12000, 40, -3000), new Quaternionf().rotationXYZ(.4f, -.7f, 1.2f));
        for (double dist : new double[]{-200, -1, 0, 1, 200}) {
            var c = mirror.center().add(mirror.normal().scale(dist));
            var box = new net.minecraft.world.phys.AABB(c, c).inflate(.4, 1.6, 3.2);
            boolean any = false, all = true;
            for (double x : new double[]{box.minX, box.maxX}) for (double y : new double[]{box.minY,box.maxY})
                for (double z : new double[]{box.minZ,box.maxZ}) {
                    boolean front = mirror.eyeDistance(new Vec3(x, y, z)) >= VrMirrorGeometry.SURFACE_OFFSET;
                    any |= front; all &= front;
                }
            assertEquals(any, mirror.frontOfPlane(box, false));
            assertEquals(all, mirror.frontOfPlane(box, true));
        }
    }

    @Test void eachVisibleEyePixelKeepsItsRayAndItsHistoryThroughAnObliqueSweep() {
        var mirror = new VrMirrorGeometry(new Vec3(30003, 99, -20000), new Quaternionf().rotationXYZ(.23f, -.42f, .19f));
        for (float shift : new float[]{-.18f, 0, .18f}) {
            var lens = new Matrix4f().perspective(1.15f, 1.6f, .05f, 256).m20(shift).m21(shift * .37f);
            VrMirrorCapture.Size first = null;
            for (int i = 0; i < 360; i++) {
                double t = i * Math.PI / 90;
                Vec3 eye = mirror.center().add(mirror.normal().scale(.07 + .85 * (1 + Math.cos(t))))
                        .add(mirror.right().scale(2.5 * Math.sin(t))).add(mirror.up().scale(.15));
                var view = new Matrix4f().lookAlong(mirror.center().subtract(eye).toVector3f(), mirror.up().toVector3f());
                Matrix4f movingLens = new Matrix4f(lens).rotateZ(.07f).translate(.003f, -.001f, 0);
                var capture = VrMirrorCapture.plan(mirror, eye, view, movingLens, 2560, 1600, 16384);
                assertNotNull(capture);
                var frame = VrMirrorEyeFrame.create(mirror, eye, view, movingLens, capture, 256, 16384);
                assertNotNull(frame);
                if (first == null) first = frame.size();
                assertEquals(first, frame.size());
                if (shift == 0) assertEquals(new VrMirrorCapture.Size(2560, 1600), frame.size());
                assertEquals(0, frame.view().projection().m20());
                assertEquals(0, frame.view().projection().m21());
                var r = capture.region();
                for (float u : new float[]{.2f, .7f}) {
                    float v = .48f;
                    Vec3 p = mirror.point(r.right() - u * r.width(), r.bottom() + v * r.height())
                            .add(mirror.normal().scale(VrMirrorGeometry.SURFACE_OFFSET));
                    Vector3f scene = new Matrix4f(movingLens).mul(view).transformProject(p.subtract(eye).toVector3f());
                    Vector3f mapped = new Vector3f(frame.uvOrigin()).fma(u, frame.uvRight()).fma(v, frame.uvUp());
                    // The guard band adds pixels beyond an asymmetric lens. Inside it the two
                    // images still differ by precisely one texel per display pixel (and a flip).
                    assertEquals(-(scene.x + shift) * 1280, (mapped.x / mapped.z - .5) * first.width(), .04);
                    assertEquals((scene.y + shift * .37f) * 800, (mapped.y / mapped.z - .5) * first.height(), .04);
                }
                for (float offset : new float[]{-.01f, .01f, .4f}) {
                    Vec3 p = mirror.center().add(mirror.normal().scale(VrMirrorGeometry.SURFACE_OFFSET + offset));
                    var clip = new Matrix4f(frame.view().projection()).mul(frame.view().rotation())
                            .transform(new Vector4f(p.subtract(frame.view().eye()).toVector3f(), 1));
                    var window = new Vector4f((clip.x / clip.w + 1) * first.width() / 2,
                            (clip.y / clip.w + 1) * first.height() / 2, 1 / clip.w, 1);
                    assertEquals(offset > 0, frame.windowPlane().dot(window) >= 0);
                }
            }
        }
    }
}
