package com.shiroha.mmdskin.bonesync;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

/** Versioned payload inside the existing BONE_SYNC envelope on both loaders. */
final class PoseFrameCodec {
    private static final byte VERSION = 1, STOP = 0, VR = 1, DESKTOP = 2;
    private static final int MAX_NAME_BYTES = 1024;
    // version, kind, name length, flags, movement mode, yaw and tilt
    private static final int HEADER_BYTES = 14;
    private static final int VR_FLOATS = 30;
    private static final int MAX_BYTES = HEADER_BYTES + MAX_NAME_BYTES + (VR_FLOATS + 40) * Float.BYTES;

    private PoseFrameCodec() {}

    static byte[] stopPacket() { return new byte[]{VERSION, STOP}; }

    static boolean isStop(byte[] data) {
        return data != null && data.length == 2 && data[0] == VERSION && data[1] == STOP;
    }

    static byte[] encode(PoseFrame frame) {
        if (frame.modelName() == null || !valid(frame)) return null;
        byte[] name = frame.modelName().getBytes(StandardCharsets.UTF_8);
        if (name.length == 0 || name.length > MAX_NAME_BYTES) return null;
        int flags = (frame.flightEnabled() ? 1 : 0) | (frame.swimmingEnabled() ? 2 : 0);
        int floats = 14;
        byte kind = DESKTOP;
        if (frame instanceof PoseFrame.Vr vr) {
            flags |= (vr.crouching() ? 4 : 0) | (vr.validHands() << 3);
            kind = VR;
            floats = VR_FLOATS + Integer.bitCount(vr.validHands()) * 20;
        }
        ByteBuffer out = ByteBuffer.allocate(HEADER_BYTES + name.length + floats * Float.BYTES);
        out.put(VERSION).put(kind).putShort((short) name.length).put(name);
        out.put((byte) flags).put((byte) frame.mode()).putFloat(frame.bodyYawDeg()).putFloat(frame.maxTilt());
        if (frame instanceof PoseFrame.Vr vr) {
            putFloats(out, vr.tracking(), 0, 21);
            out.putFloat(vr.unitsPerWorld()).putFloat(vr.armLengthScale()).putFloat(vr.ikStrength());
            out.putFloat(vr.leftThumbAxis()).putFloat(vr.rightThumbAxis());
            out.putFloat(vr.velocityX()).putFloat(vr.velocityY()).putFloat(vr.velocityZ()).putFloat(vr.turnRate());
            float[] fingers = vr.fingers();
            if ((vr.validHands() & 1) != 0) putFloats(out, fingers, 0, 20);
            if ((vr.validHands() & 2) != 0) putFloats(out, fingers, 20, 20);
        } else {
            putFloats(out, ((PoseFrame.Desktop) frame).input(), 0, 14);
        }
        return out.array();
    }

    static PoseFrame decode(byte[] data) {
        if (data == null || data.length < HEADER_BYTES || data.length > MAX_BYTES) return null;
        ByteBuffer in = ByteBuffer.wrap(data);
        if (in.get() != VERSION) return null;
        byte kind = in.get();
        int nameLength = Short.toUnsignedInt(in.getShort());
        if (nameLength == 0 || nameLength > MAX_NAME_BYTES || data.length < HEADER_BYTES + nameLength) return null;
        String name = new String(data, in.position(), nameLength, StandardCharsets.UTF_8);
        in.position(in.position() + nameLength);
        int flags = Byte.toUnsignedInt(in.get()), mode = in.get();
        boolean flight = (flags & 1) != 0, swim = (flags & 2) != 0;
        float yaw = in.getFloat(), tilt = in.getFloat();
        PoseFrame frame;
        if (kind == DESKTOP && (flags & ~3) == 0) {
            if (in.remaining() != 14 * Float.BYTES) return null;
            frame = new PoseFrame.Desktop(name, yaw, mode, readFloats(in, 14), flight, swim, tilt);
        } else if (kind == VR && (flags & ~31) == 0) {
            int validHands = flags >> 3;
            if (in.remaining() != (VR_FLOATS + Integer.bitCount(validHands) * 20) * Float.BYTES) return null;
            float[] tracking = readFloats(in, 21);
            float scale = in.getFloat(), reach = in.getFloat(), ik = in.getFloat();
            float leftAxis = in.getFloat(), rightAxis = in.getFloat();
            float vx = in.getFloat(), vy = in.getFloat(), vz = in.getFloat(), turn = in.getFloat();
            float[] fingers = new float[40];
            for (int i = 0; i < fingers.length; i++) {
                if ((validHands & (1 << (i / 20))) != 0) fingers[i] = in.getFloat();
            }
            frame = new PoseFrame.Vr(name, yaw, tracking, scale, reach, ik, fingers, validHands,
                    leftAxis, rightAxis, vx, vy, vz, turn, mode, (flags & 4) != 0, flight, swim, tilt);
        } else {
            return null;
        }
        return valid(frame) ? frame : null;
    }

    private static void putFloats(ByteBuffer out, float[] values, int start, int count) {
        for (int i = start; i < start + count; i++) out.putFloat(values[i]);
    }

    private static float[] readFloats(ByteBuffer in, int count) {
        float[] values = new float[count];
        for (int i = 0; i < count; i++) values[i] = in.getFloat();
        return values;
    }

    private static boolean valid(PoseFrame frame) {
        if (!bounded(frame.bodyYawDeg()) || !unit(frame.maxTilt()) || frame.mode() < 0 || frame.mode() > 6) return false;
        if (frame instanceof PoseFrame.Desktop desktop) {
            float[] input = desktop.input();
            if (input.length != 14 || input[6] <= 0) return false;
            for (int i = 0; i < input.length; i++) {
                if (i == 7 && Float.isNaN(input[i])) continue;
                if (!bounded(input[i])) return false;
            }
            return unit(input[8]) && unit(input[9]) && unit(input[10]) && unit(input[11]) && unit(input[12]);
        }
        PoseFrame.Vr vr = (PoseFrame.Vr) frame;
        float[] points = vr.tracking(), fingers = vr.fingers();
        if (points.length != 21 || fingers.length != 40 || (vr.validHands() & ~3) != 0) return false;
        for (float value : points) if (!bounded(value)) return false;
        for (float value : fingers) if (!(Math.abs(value) <= (float) Math.PI)) return false;
        boolean right = validRotation(points, 7), left = validRotation(points, 14);
        return validRotation(points, 0) && (right || left) && (right || absent(points, 7)) && (left || absent(points, 14))
                && vr.unitsPerWorld() > 0 && vr.unitsPerWorld() <= 1e6f
                && vr.armLengthScale() >= .25f && vr.armLengthScale() <= 4 && unit(vr.ikStrength())
                && Math.abs(vr.leftThumbAxis()) <= (float) Math.PI && Math.abs(vr.rightThumbAxis()) <= (float) Math.PI
                && bounded(vr.velocityX()) && bounded(vr.velocityY()) && bounded(vr.velocityZ()) && bounded(vr.turnRate());
    }

    static boolean validRotation(float[] points, int offset) {
        float norm = 0;
        for (int i = offset + 3; i < offset + 7; i++) norm += points[i] * points[i];
        return norm > .99f && norm < 1.01f;
    }

    private static boolean absent(float[] points, int offset) {
        for (int i = offset; i < offset + 7; i++) if (points[i] != 0) return false;
        return true;
    }

    private static boolean bounded(float value) { return Math.abs(value) <= 1e9f; }
    private static boolean unit(float value) { return value >= 0 && value <= 1; }
}
