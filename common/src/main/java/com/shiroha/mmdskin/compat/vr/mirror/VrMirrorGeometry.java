package com.shiroha.mmdskin.compat.vr.mirror;

import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.AABB;
import net.minecraft.client.renderer.culling.Frustum;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

public final class VrMirrorGeometry {
    public static final float WIDTH = 1.3f;
    public static final float HEIGHT = 2.2f;
    /** Visible reflection sits in front of the frame's logical/grab plane. */
    public static final double SURFACE_OFFSET = .002;
    private final Vec3 center;
    private final Quaternionf rotation;
    private final Vec3 right, up, normal;

    public VrMirrorGeometry(Vec3 center, Quaternionf rotation) {
        this.center = center;
        this.rotation = new Quaternionf(rotation).normalize();
        right = rotate(new Vec3(1, 0, 0), this.rotation);
        up = rotate(new Vec3(0, 1, 0), this.rotation);
        normal = rotate(new Vec3(0, 0, 1), this.rotation);
    }

    public Vec3 center() { return center; }
    public Quaternionf rotation() { return new Quaternionf(rotation); }
    public Vec3 right() { return right; }
    public Vec3 up() { return up; }
    public Vec3 normal() { return normal; }

    public Vec3 point(double x, double y) {
        return center.add(right.x * x + up.x * y, right.y * x + up.y * y, right.z * x + up.z * y);
    }

    /** Conservative bounds include the frame and its side controls. */
    public AABB bounds() {
        Vec3 right = right().scale(WIDTH / 2);
        Vec3 up = up().scale(HEIGHT / 2);
        Vec3 extent = new Vec3(Math.abs(right.x) + Math.abs(up.x),
                Math.abs(right.y) + Math.abs(up.y), Math.abs(right.z) + Math.abs(up.z));
        return new AABB(center.subtract(extent), center.add(extent))
                .inflate(.08 + VrMirrorControls.BUTTON_WIDTH + .03);
    }

    public boolean isVisibleFrom(Vec3 eye, Matrix4f view, Matrix4f projection) {
        if (eye.distanceToSqr(center) > 48 * 48) return false;
        Frustum frustum = new Frustum(view, projection);
        frustum.prepare(eye.x, eye.y, eye.z);
        return frustum.isVisible(bounds());
    }

    double eyeDistance(Vec3 eye) {
        return (eye.x - center.x) * normal.x + (eye.y - center.y) * normal.y + (eye.z - center.z) * normal.z;
    }

    static boolean canReflect(double distance) { return distance > .035 && distance <= 48; }

    /** Support point of the expanded section box on either side of the reflecting plane. */
    boolean frontOfPlane(AABB box, boolean wholeBox) {
        double x = (normal.x >= 0) != wholeBox ? box.maxX : box.minX;
        double y = (normal.y >= 0) != wholeBox ? box.maxY : box.minY;
        double z = (normal.z >= 0) != wholeBox ? box.maxZ : box.minZ;
        return normal.x * (x - center.x) + normal.y * (y - center.y) + normal.z * (z - center.z) >= SURFACE_OFFSET;
    }

    /** Returns ray distance, or -1 for back faces, parallel rays and misses. */
    public double hitDistance(Vec3 origin, Vec3 direction, double reach) {
        Vec3 hit = rayHitLocal(origin, direction, reach);
        return hit != null && Math.abs(hit.x) <= WIDTH / 2.0
                && Math.abs(hit.y) <= HEIGHT / 2.0 ? hit.z : -1;
    }

    /** Local X and Y lie on the plane. Z records ray distance before rectangle clipping. */
    public Vec3 rayHitLocal(Vec3 origin, Vec3 direction, double reach) {
        Vec3 n = normal();
        double denominator = direction.dot(n);
        if (!Double.isFinite(denominator) || denominator >= -1.0e-6) return null;
        double distance = center.subtract(origin).dot(n) / denominator;
        if (!Double.isFinite(distance) || distance < 0 || distance > reach) return null;
        Vec3 local = origin.add(direction.scale(distance)).subtract(center);
        return new Vec3(local.dot(right()), local.dot(up()), distance);
    }

    public ReflectedView reflectedView(Vec3 viewer) {
        return reflectedView(viewer, 64);
    }

    public ReflectedView reflectedView(Vec3 viewer, float farDistance) {
        return reflectedView(viewer, farDistance, Region.FULL);
    }

    /** Cropping preserves the reflected eye position. */
    public record Region(float left, float bottom, float right, float top) {
        public static final Region FULL = new Region(-WIDTH / 2, -HEIGHT / 2, WIDTH / 2, HEIGHT / 2);
        public float width() { return right - left; }
        public float height() { return top - bottom; }
    }

    public ReflectedView reflectedView(Vec3 viewer, float farDistance, Region region) {
        Vec3 n = normal();
        double distance = eyeDistance(viewer);
        if (!canReflect(distance)) return null;
        Vec3 eye = viewer.subtract(n.scale(distance * 2));
        Vec3 cameraRight = right().scale(-1);
        Vec3 u = up();
        Vec3 toPlane = point((region.left + region.right) / 2, (region.bottom + region.top) / 2).subtract(eye);
        float near = (float) Math.max(0.02, distance);
        float factor = near / (float) distance;
        float cx = (float) toPlane.dot(cameraRight);
        float cy = (float) toPlane.dot(u);
        Matrix4f projection = new Matrix4f().frustum((cx - region.width() / 2) * factor,
                (cx + region.width() / 2) * factor, (cy - region.height() / 2) * factor,
                (cy + region.height() / 2) * factor, near,
                near + (Float.isFinite(farDistance) ? Math.max(64, farDistance) : 64));
        Matrix4f viewRotation = new Matrix4f().lookAt(0, 0, 0,
                (float) n.x, (float) n.y, (float) n.z, (float) u.x, (float) u.y, (float) u.z);
        return new ReflectedView(eye, viewRotation, projection);
    }

    public static Vec3 rotate(Vec3 point, Quaternionf quaternion) {
        Vector3f v = quaternion.transform(new Vector3f((float) point.x, (float) point.y, (float) point.z));
        return new Vec3(v.x, v.y, v.z);
    }

    public record ReflectedView(Vec3 eye, Matrix4f rotation, Matrix4f projection) {
        /**
         * Shader packs with nonstandard fragment coordinates can clip at the mirror using their existing
         * geometry programs. Keep their normal symmetric depth projection.
         */
        ShaderFrame planeFrame() {
            float x = projection.m20(), y = projection.m21();
            float sx = 1 + Math.abs(x), sy = 1 + Math.abs(y);
            var lens = new Matrix4f(projection).m00(projection.m00() / sx).m11(projection.m11() / sy).m20(0).m21(0);
            return new ShaderFrame(new ReflectedView(eye, rotation, lens), new Uv(
                    .5f + (x - 1) / (2 * sx), .5f + (y - 1) / (2 * sy),
                    .5f + (x + 1) / (2 * sx), .5f + (y + 1) / (2 * sy)));
        }
    }

    record ShaderFrame(ReflectedView view, Uv uv) {}

    record Uv(float left, float bottom, float right, float top) {
        static final Uv FULL = new Uv(0, 0, 1, 1);

        PixelRect pixels(int width, int height) {
            // Bilinear surface sampling plus the three-texel search in iris_scene_color.glsl.
            int x = Math.clamp((int) Math.floor(left * width) - 4, 0, width);
            int y = Math.clamp((int) Math.floor(bottom * height) - 4, 0, height);
            int endX = Math.clamp((int) Math.ceil(right * width) + 4, x, width);
            int endY = Math.clamp((int) Math.ceil(top * height) + 4, y, height);
            return new PixelRect(x, y, endX - x, endY - y);
        }
    }
    public record PixelRect(int x, int y, int width, int height) {}
}
