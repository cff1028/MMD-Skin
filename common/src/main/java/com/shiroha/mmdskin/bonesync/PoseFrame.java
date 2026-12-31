package com.shiroha.mmdskin.bonesync;

/** Inputs in the sender's avatar-local basis, after tracking and model calibration. */
public sealed interface PoseFrame {
    String modelName();
    float bodyYawDeg();
    int mode();
    boolean flightEnabled();
    boolean swimmingEnabled();
    float maxTilt();

    record Vr(String modelName, float bodyYawDeg, float[] tracking, float unitsPerWorld,
              float armLengthScale, float ikStrength, float[] fingers, int validHands,
              float leftThumbAxis, float rightThumbAxis, float velocityX, float velocityY,
              float velocityZ, float turnRate, int mode, boolean crouching,
              boolean flightEnabled, boolean swimmingEnabled, float maxTilt) implements PoseFrame {
        public Vr {
            tracking = tracking.clone();
            fingers = fingers.clone();
        }

        @Override public float[] tracking() { return tracking.clone(); }
        @Override public float[] fingers() { return fingers.clone(); }
    }

    /** The 14 values match SetDesktopPose, including NaN for an unknown water surface. */
    record Desktop(String modelName, float bodyYawDeg, int mode, float[] input,
                   boolean flightEnabled, boolean swimmingEnabled, float maxTilt) implements PoseFrame {
        public Desktop { input = input.clone(); }
        @Override public float[] input() { return input.clone(); }
    }
}
