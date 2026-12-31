package com.shiroha.mmdskin.compat.vr;

/** Frame-independent movement sampling shared by stereo eyes and mirror passes. */
final class VrLocomotionState {
    private static final double MAX_SAMPLE_GAP = 0.25;
    private static final double MAX_GROUND_SPEED = 16.0;
    // Falling reaches about 78 m/s; the walking teleport limit must not reject it.
    private static final double MAX_AIR_SPEED = 160.0;
    private static final double DEAD_SPEED = 0.09;
    private long frameId = Long.MIN_VALUE;
    private long previousTime;
    private double previousHeadX, previousHeadZ;
    private double previousEntityX, previousEntityY, previousEntityZ;
    private double velocityX, velocityY, velocityZ;
    private boolean initialized;
    private int previousMode = VrMovementMode.DISABLED;
    private Motion motion = Motion.STOPPED;

    Motion sample(long frame, long now, double x, double z, float bodyYaw, float bodyTurnRate,
                  float worldUnitsPerModelUnit, boolean allowed, boolean crouching) {
        return sampleMovement(frame, now, x, z, x, 0, z, bodyYaw, bodyTurnRate,
                worldUnitsPerModelUnit, allowed ? VrMovementMode.GROUND : VrMovementMode.DISABLED, crouching);
    }

    /** Use head XZ for room-scale movement and the entity origin to exclude head bob in the air. */
    Motion sampleMovement(long frame, long now, double headX, double headZ,
                          double entityX, double entityY, double entityZ,
                          float bodyYaw, float bodyTurnRate, float worldUnitsPerModelUnit,
                          int mode, boolean crouching) {
        if (initialized && frame == frameId) return motion;
        frameId = frame;
        if (!Double.isFinite(headX) || !Double.isFinite(headZ)
                || !Double.isFinite(entityX) || !Double.isFinite(entityY) || !Double.isFinite(entityZ)
                || !Float.isFinite(bodyYaw) || !VrMovementMode.isValid(mode)
                || !Float.isFinite(bodyTurnRate) || !Float.isFinite(worldUnitsPerModelUnit)
                || worldUnitsPerModelUnit <= 1.0e-6f) {
            reset();
            return motion;
        }
        double elapsed = initialized ? (now - previousTime) * 1.0e-9 : 0;
        boolean grounded = mode == VrMovementMode.GROUND;
        boolean allowed = mode != VrMovementMode.DISABLED;
        double dx = grounded ? headX - previousHeadX : entityX - previousEntityX;
        double dy = grounded ? 0 : entityY - previousEntityY;
        double dz = grounded ? headZ - previousHeadZ : entityZ - previousEntityZ;
        boolean continuous = initialized && elapsed > 0 && elapsed <= MAX_SAMPLE_GAP;
        double maxSpeed = grounded ? MAX_GROUND_SPEED : MAX_AIR_SPEED;
        boolean discontinuity = continuous && Math.hypot(Math.hypot(dx, dz), dy) / elapsed > maxSpeed;
        boolean sourceChanged = grounded != (previousMode == VrMovementMode.GROUND);
        if (!continuous || discontinuity || !allowed || previousMode == VrMovementMode.DISABLED || sourceChanged) {
            velocityX = velocityY = velocityZ = 0;
        } else {
            // Smooth sub-frame tracking noise; use an exponential response independent of refresh rate.
            double alpha = -Math.expm1(-elapsed / 0.10);
            velocityX += (dx / elapsed - velocityX) * alpha;
            velocityY += (dy / elapsed - velocityY) * alpha;
            velocityZ += (dz / elapsed - velocityZ) * alpha;
        }
        previousTime = now;
        previousHeadX = headX;
        previousHeadZ = headZ;
        previousEntityX = entityX;
        previousEntityY = entityY;
        previousEntityZ = entityZ;
        initialized = true;
        previousMode = mode;
        boolean canAnimate = allowed && continuous && !discontinuity;
        double speed = Math.hypot(Math.hypot(velocityX, velocityZ), velocityY);
        // A small dead zone prevents ordinary headset jitter from continually lifting the feet.
        double weight = speed <= DEAD_SPEED ? 0 : (speed - DEAD_SPEED) / speed;
        double cos = Math.cos(bodyYaw), sin = Math.sin(bodyYaw);
        float localX = (float) ((cos * velocityX + sin * velocityZ) * weight / worldUnitsPerModelUnit);
        float localY = (float) (velocityY * weight / worldUnitsPerModelUnit);
        float localZ = (float) ((-sin * velocityX + cos * velocityZ) * weight / worldUnitsPerModelUnit);
        // Minecraft yaw and a model-space right-handed Y rotation have opposite signs.
        float turn = canAnimate ? -bodyTurnRate : 0;
        motion = new Motion(canAnimate ? localX : 0, canAnimate ? localY : 0,
                canAnimate ? localZ : 0, turn, canAnimate ? mode : VrMovementMode.DISABLED, crouching);
        return motion;
    }

    void reset() {
        initialized = false;
        previousMode = VrMovementMode.DISABLED;
        velocityX = velocityY = velocityZ = 0;
        frameId = Long.MIN_VALUE;
        motion = Motion.STOPPED;
    }

    record Motion(float velocityX, float velocityY, float velocityZ, float turnRate, int mode, boolean crouching) {
        static final Motion STOPPED = new Motion(0, 0, 0, 0, VrMovementMode.DISABLED, false);

        boolean allowed() { return mode != VrMovementMode.DISABLED; }
    }
}
