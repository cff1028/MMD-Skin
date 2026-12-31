package com.shiroha.mmdskin.ui.spatial.backend;

import com.shiroha.mmdskin.NativeFunc;
import com.shiroha.mmdskin.ui.spatial.lumen.model.WorkbenchCamera;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.BitSet;

/** Measured once per native model instance. Orbit around the body even when the edited grip moves. */
record AvatarPreviewBounds(Vector3f center, Vector3f halfSize) {
    static AvatarPreviewBounds measure(long model) {
        NativeFunc api = NativeFunc.GetInst();
        int vertices = Math.toIntExact(api.GetVertexCount(model));
        long positions = api.GetOriginalPositions(model);
        if (positions == 0) positions = api.GetPoss(model);
        if (positions == 0 && vertices > 0) {
            // The CPU renderer may not have skinned this independent instance for the first time yet.
            api.UpdateModel(model, 0);
            positions = api.GetPoss(model);
        }
        if (positions == 0 || vertices <= 0) throw new IllegalStateException("Missing preview mesh");
        var drawn = new BitSet(vertices);
        int stride = Math.toIntExact(api.GetIndexElementSize(model));
        int count = Math.toIntExact(api.GetIndexCount(model));
        long address = api.GetIndices(model);
        if (address == 0 || (stride != 1 && stride != 2 && stride != 4)) throw new IllegalArgumentException("Invalid preview indices");
        var indices = MemoryUtil.memByteBuffer(address, Math.multiplyExact(count, stride)).order(ByteOrder.nativeOrder());
        int parts = Math.toIntExact(api.GetSubMeshCount(model));
        for (int part = 0; part < parts; part++) {
            int material = api.GetSubMeshMaterialID(model, part);
            if (!api.IsSubMeshVisible(model, part) || api.GetMaterialAlpha(model, material) <= 0) continue;
            int start = api.GetSubMeshBeginIndex(model, part), end = Math.addExact(start, api.GetSubMeshVertexCount(model, part));
            for (int i = start; i < end; i++) {
                int index = switch (stride) {
                    case 1 -> Byte.toUnsignedInt(indices.get(i));
                    case 2 -> Short.toUnsignedInt(indices.getShort(i * 2));
                    default -> indices.getInt(i * 4);
                };
                if (index < 0 || index >= vertices) throw new IllegalArgumentException("Invalid preview vertex");
                drawn.set(index);
            }
        }
        // A fully hidden avatar can still provide hand bones and a frame for the sample.
        if (drawn.isEmpty()) drawn.set(0, vertices);
        return measure(MemoryUtil.memFloatBuffer(positions, Math.multiplyExact(vertices, 3)), drawn);
    }

    static AvatarPreviewBounds measure(FloatBuffer vertices, BitSet drawn) {
        Vector3f min = new Vector3f(Float.POSITIVE_INFINITY), max = new Vector3f(Float.NEGATIVE_INFINITY);
        Vector3f p = new Vector3f();
        for (int vertex = drawn.nextSetBit(0); vertex >= 0; vertex = drawn.nextSetBit(vertex + 1)) {
            int i = vertex * 3;
            p.set(vertices.get(i), vertices.get(i + 1), vertices.get(i + 2));
            if (p.isFinite()) { min.min(p); max.max(p); }
        }
        Vector3f half = new Vector3f(max).sub(min).mul(.5f);
        if (!half.isFinite() || half.lengthSquared() == 0) throw new IllegalArgumentException("Empty preview mesh");
        return new AvatarPreviewBounds(min.add(half), half);
    }

    Matrix4f view(WorkbenchCamera camera) {
        var rotation = new Matrix4f().rotationX((float)Math.toRadians(camera.pitch()))
                .rotateY((float)Math.toRadians(camera.yaw()));
        // Half extents of the rotated box in the screen axes, including wide/sidelong avatars.
        float x = Math.abs(rotation.m00()) * halfSize.x + Math.abs(rotation.m10()) * halfSize.y + Math.abs(rotation.m20()) * halfSize.z;
        float y = Math.abs(rotation.m01()) * halfSize.x + Math.abs(rotation.m11()) * halfSize.y + Math.abs(rotation.m21()) * halfSize.z;
        float scale = .90f * camera.zoom() * Math.min(WorkbenchCamera.WIDTH / (2 * Math.max(.001f, x)),
                WorkbenchCamera.HEIGHT / (2 * Math.max(.001f, y)));
        return new Matrix4f().translation(WorkbenchCamera.WIDTH * .5f + camera.panX(),
                        WorkbenchCamera.HEIGHT * .5f - camera.panY(), 0)
                .scale(scale).mul(rotation).translate(-center.x, -center.y, -center.z);
    }

    /** A turntable keeps the same magnification through 360 degrees, including wide avatars. */
    Matrix4f orbit(float yaw, int width, int height) {
        float pitch = (float)Math.toRadians(6);
        float radius = (float)Math.hypot(halfSize.x, halfSize.z);
        float vertical = halfSize.y * (float)Math.cos(pitch) + radius * (float)Math.sin(pitch);
        float scale = .91f * Math.min(width / (2 * Math.max(.001f, radius)), height / (2 * Math.max(.001f, vertical)));
        return new Matrix4f().translation(width * .5f, height * .5f, 0).scale(scale)
                .rotateX(pitch).rotateY((float)Math.toRadians(yaw)).translate(-center.x, -center.y, -center.z);
    }
}
