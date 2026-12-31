package com.shiroha.mmdskin.compat.vr;

/** Position-derived movement in the exact yaw/scale used to draw the desktop avatar. */
final class DesktopPoseState {
    private final VrLocomotionState movement = new VrLocomotionState();
    private long lastFrame = Long.MIN_VALUE;
    private long lastNanos;
    private float previousYaw;
    private boolean initialized;
    private boolean wasPaused;
    private Sample sample = new Sample(0, 0, 0, 0, 0);

    Sample sample(long frame, long now, double x, double y, double z, float yaw,
                  float scale, int mode, boolean crouching, boolean paused) {
        if (initialized && frame == lastFrame && paused == wasPaused) return sample;
        double elapsed = initialized ? (now - lastNanos) * 1.0e-9 : 0;
        boolean continuous = elapsed > 0 && elapsed <= .25 && !wasPaused && !paused;
        float turn = continuous ? (float) Math.max(-6, Math.min(6,
                VrBodyYawState.wrap(yaw - previousYaw) / elapsed)) : 0;
        if (!continuous) movement.reset();
        var motion = movement.sampleMovement(frame, now, x, z, x, y, z,
                yaw, turn, scale, mode, crouching);
        sample = new Sample(paused ? 0 : motion.velocityX(), paused ? 0 : motion.velocityY(),
                paused ? 0 : motion.velocityZ(), paused ? 0 : motion.turnRate(),
                continuous ? (float) elapsed : 0);
        lastFrame = frame;
        lastNanos = now;
        previousYaw = yaw;
        wasPaused = paused;
        initialized = true;
        return sample;
    }

    record Sample(float x, float y, float z, float turn, float dt) {}
}
