package com.shiroha.mmdskin.compat.vr.mirror;

import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector4f;
import java.util.ArrayList;
import java.util.List;

/** Match the visible reflection to the pixel density of the current eye. */
public record VrMirrorCapture(VrMirrorGeometry.Region region, int width, int height,
                              int eyeWidth, int eyeHeight) {
    private static final float SUPERSAMPLE = 1.2f;
    private record Point(float x, float y, Vector4f clip) {
        Point mix(Point other, float t) {
            return new Point(x + (other.x - x) * t, y + (other.y - y) * t,
                    new Vector4f(clip).lerp(other.clip, t));
        }
    }

    public static VrMirrorCapture plan(VrMirrorGeometry mirror, Vec3 eye, Matrix4f view,
                                       Matrix4f projection, int pixelsX, int pixelsY, int textureLimit) {
        if (pixelsX <= 0 || pixelsY <= 0 || !view.isFinite() || !projection.isFinite()
                || !VrMirrorGeometry.canReflect(mirror.eyeDistance(eye))) return null;
        Matrix4f matrix = new Matrix4f(projection).mul(view);
        var full = VrMirrorGeometry.Region.FULL;
        List<Point> polygon = new ArrayList<>();
        for (float[] xy : new float[][]{{full.left(), full.bottom()}, {full.right(), full.bottom()},
                {full.right(), full.top()}, {full.left(), full.top()}}) {
            Vec3 relative = mirror.point(xy[0], xy[1]).add(mirror.normal().scale(VrMirrorGeometry.SURFACE_OFFSET)).subtract(eye);
            polygon.add(new Point(xy[0], xy[1], matrix.transform(new Vector4f(
                    (float) relative.x, (float) relative.y, (float) relative.z, 1))));
        }
        // Homogeneous clipping also handles tilted mirrors crossing the near plane.
        for (int plane = 0; plane < 6; plane++) {
            if (polygon.isEmpty()) return null;
            List<Point> output = new ArrayList<>();
            Point previous = polygon.getLast();
            float before = distance(previous.clip, plane);
            for (Point current : polygon) {
                float after = distance(current.clip, plane);
                if ((before >= 0) != (after >= 0)) output.add(previous.mix(current, before / (before - after)));
                if (after >= 0) output.add(current);
                previous = current; before = after;
            }
            polygon = output;
        }
        if (polygon.size() < 3) return null;
        float left = full.right(), right = full.left(), bottom = full.top(), top = full.bottom();
        float densityX = 0, densityY = 0;
        Vector4f dx = direction(matrix, mirror.right()), dy = direction(matrix, mirror.up());
        for (Point point : polygon) {
            if (point.clip.w <= 1e-6f || !point.clip.isFinite()) return null;
            left = Math.min(left, point.x); right = Math.max(right, point.x);
            bottom = Math.min(bottom, point.y); top = Math.max(top, point.y);
            densityX = Math.max(densityX, density(point.clip, dx, pixelsX, pixelsY));
            densityY = Math.max(densityY, density(point.clip, dy, pixelsX, pixelsY));
        }
        if (right - left < 1e-5f || top - bottom < 1e-5f) return null;
        // Guard pixels keep bilinear sampling and head motion from exposing a crop edge.
        float padX = 3 / Math.max(1, densityX), padY = 3 / Math.max(1, densityY);
        var region = new VrMirrorGeometry.Region(Math.max(full.left(), left - padX), Math.max(full.bottom(), bottom - padY),
                Math.min(full.right(), right + padX), Math.min(full.top(), top + padY));
        int limit = Math.max(1, textureLimit);
        return new VrMirrorCapture(region, Math.clamp((int) Math.ceil(region.width() * densityX * SUPERSAMPLE), 1, limit),
                Math.clamp((int) Math.ceil(region.height() * densityY * SUPERSAMPLE), 1, limit),
                pixelsX, pixelsY);
    }

    private static Vector4f direction(Matrix4f matrix, Vec3 axis) {
        return matrix.transform(new Vector4f((float) axis.x, (float) axis.y, (float) axis.z, 0));
    }
    private static float density(Vector4f p, Vector4f d, int width, int height) {
        float x = (d.x * p.w - p.x * d.w) / (p.w * p.w) * width / 2;
        float y = (d.y * p.w - p.y * d.w) / (p.w * p.w) * height / 2;
        return (float) Math.hypot(x, y);
    }
    private static int bucket(double pixels, int limit) {
        int step = pixels <= 256 ? 32 : 128;
        return Math.min(limit, Math.max(1, (int) Math.ceil(Math.min(pixels, limit) / step) * step));
    }
    private static float distance(Vector4f p, int plane) {
        return switch (plane) { case 0 -> p.w + p.x; case 1 -> p.w - p.x;
            case 2 -> p.w + p.y; case 3 -> p.w - p.y; case 4 -> p.w + p.z; default -> p.w - p.z; };
    }

    public record Size(int width, int height) {}

    Size surfaceSize(int limit) {
        return new Size(bucket(width, limit), bucket(height, limit));
    }

    /** Each view grows immediately and shrinks after 1.5s of sustained lower demand. */
    public static final class Resolution {
        private Size size = new Size(0, 0);
        private long started = Long.MIN_VALUE;
        private int peakWidth, peakHeight;
        public Size update(int width, int height, long now) {
            if (width > size.width || height > size.height) {
                size = new Size(Math.max(width, size.width), Math.max(height, size.height));
                started = Long.MIN_VALUE;
            } else if (width < size.width || height < size.height) {
                if (started == Long.MIN_VALUE) { started = now; peakWidth = width; peakHeight = height; }
                peakWidth = Math.max(peakWidth, width); peakHeight = Math.max(peakHeight, height);
                if (now - started >= 1_500_000_000L) {
                    size = new Size(peakWidth, peakHeight);
                    started = Long.MIN_VALUE;
                }
            } else { started = Long.MIN_VALUE; }
            return size;
        }
        public void reset() { size = new Size(0, 0); started = Long.MIN_VALUE; }
    }
}
