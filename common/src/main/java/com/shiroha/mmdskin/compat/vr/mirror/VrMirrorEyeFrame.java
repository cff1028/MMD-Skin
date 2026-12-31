package com.shiroha.mmdskin.compat.vr.mirror;

import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;

/**
 * A planar reflection in eye-pixel space. Changing the angle of the glass changes the camera and the
 * visible pixels, never the size of a desktop shader pack's history.
 */
record VrMirrorEyeFrame(VrMirrorGeometry mirror, VrMirrorGeometry.ReflectedView view, VrMirrorCapture.Size size,
                        VrMirrorGeometry.Uv bounds, Vector4f plane, Vector3f uvOrigin,
                        Vector3f uvRight, Vector3f uvUp) {
    static VrMirrorEyeFrame create(VrMirrorGeometry mirror, Vec3 eye, Matrix4f view, Matrix4f lens,
                                   VrMirrorCapture capture, float far, int limit) {
        Matrix4f m = new Matrix4f(lens).mul(view);
        // Factor the complete eye transform, including view bob, hurt tilt and headset lens shift.
        Vector3f forward = new Vector3f(m.m03(), m.m13(), m.m23());
        float scale = forward.length();
        if (!(scale > 1e-6f)) return null;
        forward.div(scale);
        Vector3f right = new Vector3f(m.m00(), m.m10(), m.m20()).div(scale);
        Vector3f up = new Vector3f(m.m01(), m.m11(), m.m21()).div(scale);
        float shiftX = right.dot(forward), shiftY = up.dot(forward);
        float focalY = up.fma(-shiftY, forward).length();
        if (!(focalY > 0)) return null;
        up.div(focalY);
        right.fma(-shiftX, forward);
        float skew = right.dot(up);
        float focalX = right.fma(-skew, up).length();
        if (!(focalX > 0)) return null;
        Vector4f center = m.invert(new Matrix4f()).transform(new Vector4f(0, 0, 1, 0));
        if (!center.isFinite() || Math.abs(center.w) < 1e-6f) return null;
        Vec3 viewer = eye.add(center.x / center.w, center.y / center.w, center.z / center.w);
        Vec3 n = mirror.normal();
        double distance = mirror.eyeDistance(viewer) - VrMirrorGeometry.SURFACE_OFFSET;
        if (distance <= 0) return null;
        Vec3 virtualEye = viewer.subtract(n.scale(2 * distance));
        Vector3f normal = n.toVector3f();
        up.reflect(normal);
        forward.reflect(normal);
        Matrix4f rotation = new Matrix4f().lookAlong(forward, up);

        // A shifted stereo lens needs a symmetric guard band for packs using only the
        // projection diagonal. Quantize the calibration, never the eye pose or the rays.
        float guardX = guard(Math.abs(shiftX) + Math.abs(skew / focalY) * (1 + Math.abs(shiftY)));
        float guardY = guard(Math.abs(shiftY));
        int w = extent(capture.eyeWidth(), guardX, limit), h = extent(capture.eyeHeight(), guardY, limit);
        Matrix4f projection = new Matrix4f().setPerspective((float)(2 * Math.atan(guardY / focalY)),
                (guardX * focalY) / (guardY * focalX), .02f, Math.max(64, far));
        var reflected = new VrMirrorGeometry.ReflectedView(virtualEye, rotation, projection);
        Vector3f viewNormal = rotation.transformDirection(new Vector3f(normal));
        Vector4f plane = new Vector4f(viewNormal, -(float)distance);
        Matrix4f vp = new Matrix4f(projection).mul(rotation);
        var patch = capture.region();
        Vec3 base = mirror.point(patch.right(), patch.bottom()).subtract(virtualEye)
                .add(n.scale(VrMirrorGeometry.SURFACE_OFFSET));
        Vector3f o = tex(vp, base, 1), u = tex(vp, mirror.right().scale(-patch.width()), 0);
        Vector3f v = tex(vp, mirror.up().scale(patch.height()), 0);
        return new VrMirrorEyeFrame(mirror, reflected, new VrMirrorCapture.Size(w, h), bounds(o, u, v), plane, o, u, v);
    }

    private static VrMirrorGeometry.Uv bounds(Vector3f o, Vector3f u, Vector3f v) {
        float left = 1, bottom = 1, right = 0, top = 0;
        for (int x = 0; x < 2; x++) for (int y = 0; y < 2; y++) {
            float q = o.z + x * u.z + y * v.z;
            if (q <= 0) return VrMirrorGeometry.Uv.FULL;
            float s = (o.x + x * u.x + y * v.x) / q, t = (o.y + x * u.y + y * v.y) / q;
            left = Math.min(left, s); right = Math.max(right, s);
            bottom = Math.min(bottom, t); top = Math.max(top, t);
        }
        return new VrMirrorGeometry.Uv(left, bottom, right, top);
    }

    private static float guard(float margin) {
        return 1 + (float)Math.ceil(Math.max(0, margin - 1e-5) * 16) / 16;
    }

    private static int extent(int pixels, float guard, int limit) {
        return Math.clamp((int)Math.ceil(pixels * (double)guard), 1, limit);
    }

    private static Vector3f tex(Matrix4f m, Vec3 p, float w) {
        Vector4f c = m.transform(new Vector4f((float)p.x, (float)p.y, (float)p.z, w));
        return new Vector3f((c.x + c.w) * .5f, (c.y + c.w) * .5f, c.w);
    }

    /**
     * Use reciprocal clip W to avoid precision loss at the far plane and preserve custom depth writes.
     */
    Vector4f windowPlane() {
        float x = plane.x / view.projection().m00(), y = plane.y / view.projection().m11();
        return new Vector4f(2 * x / size.width(), 2 * y / size.height(), plane.w, -x - y - plane.z);
    }
}
