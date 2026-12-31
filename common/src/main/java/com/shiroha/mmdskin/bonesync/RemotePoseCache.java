package com.shiroha.mmdskin.bonesync;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** Client-thread cache. Networking and rendering both use the receiver's monotonic clock. */
final class RemotePoseCache {
    static final long BLEND_NANOS = 100_000_000L;
    static final long TIMEOUT_NANOS = 1_000_000_000L;
    private final Map<UUID, Sample> samples = new HashMap<>();

    void receive(UUID id, byte[] packet, long now) {
        if (PoseFrameCodec.isStop(packet)) {
            remove(id);
            return;
        }
        PoseFrame frame = PoseFrameCodec.decode(packet);
        if (frame == null) return;
        PoseFrame previous = get(id, frame.modelName(), now);
        if (previous != null && (previous.getClass() != frame.getClass() || previous.mode() != frame.mode())) {
            previous = null;
        }
        samples.put(id, new Sample(previous, frame, now));
    }

    PoseFrame get(UUID id, String modelName, long now) {
        Sample sample = samples.get(id);
        if (sample == null) return null;
        long age = now - sample.receivedAt;
        if (age >= TIMEOUT_NANOS || !sample.current.modelName().equals(modelName)) return null;
        if (age >= BLEND_NANOS || sample.previous == null) return sample.current;
        return interpolate(sample.previous, sample.current, Math.max(0, age) / (float) BLEND_NANOS);
    }

    void expire(long now) { samples.values().removeIf(sample -> now - sample.receivedAt >= TIMEOUT_NANOS); }
    void remove(UUID id) { samples.remove(id); }
    void clear() { samples.clear(); }

    private record Sample(PoseFrame previous, PoseFrame current, long receivedAt) {}

    private static PoseFrame interpolate(PoseFrame before, PoseFrame after, float t) {
        float yaw = before.bodyYawDeg() + t * (float) Math.IEEEremainder(after.bodyYawDeg() - before.bodyYawDeg(), 360);
        if (after instanceof PoseFrame.Desktop b) {
            float[] a = ((PoseFrame.Desktop) before).input(), input = b.input();
            // Arm ownership, grounded/crouch flags and the water sentinel change immediately.
            for (int i = 0; i <= 5; i++) input[i] = mix(a[i], input[i], t);
            if (Float.isFinite(a[7]) && Float.isFinite(input[7])) input[7] = mix(a[7], input[7], t);
            return new PoseFrame.Desktop(b.modelName(), yaw, b.mode(), input, b.flightEnabled(), b.swimmingEnabled(), b.maxTilt());
        }
        PoseFrame.Vr a = (PoseFrame.Vr) before, b = (PoseFrame.Vr) after;
        float[] start = a.tracking(), points = b.tracking();
        for (int p = 0; p < 21; p += 7) {
            if (!PoseFrameCodec.validRotation(start, p) || !PoseFrameCodec.validRotation(points, p)) continue;
            for (int i = p; i < p + 3; i++) points[i] = mix(start[i], points[i], t);
            // Normalized shortest-arc quaternion interpolation (q and -q mean the same rotation).
            float dot = 0;
            for (int i = p + 3; i < p + 7; i++) dot += start[i] * points[i];
            float norm = 0;
            for (int i = p + 3; i < p + 7; i++) {
                points[i] = mix(start[i], dot < 0 ? -points[i] : points[i], t);
                norm += points[i] * points[i];
            }
            float inv = 1f / (float) Math.sqrt(norm);
            for (int i = p + 3; i < p + 7; i++) points[i] *= inv;
        }
        float[] fingers = b.fingers(), prev = a.fingers();
        int commonHands = a.validHands() & b.validHands();
        for (int i = 0; i < fingers.length; i++) {
            if ((commonHands & (1 << (i / 20))) != 0) fingers[i] = mix(prev[i], fingers[i], t);
        }
        return new PoseFrame.Vr(b.modelName(), yaw, points, b.unitsPerWorld(), b.armLengthScale(), b.ikStrength(),
                fingers, b.validHands(), b.leftThumbAxis(), b.rightThumbAxis(), mix(a.velocityX(), b.velocityX(), t),
                mix(a.velocityY(), b.velocityY(), t), mix(a.velocityZ(), b.velocityZ(), t), mix(a.turnRate(), b.turnRate(), t),
                b.mode(), b.crouching(), b.flightEnabled(), b.swimmingEnabled(), b.maxTilt());
    }

    private static float mix(float a, float b, float t) { return a + t * (b - a); }
}
