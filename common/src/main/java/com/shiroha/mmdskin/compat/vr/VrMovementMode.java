package com.shiroha.mmdskin.compat.vr;

/** JNI movement states. Only the synchronized swimming flag enables the full swimming pose. */
final class VrMovementMode {
    static final int DISABLED = 0;
    static final int GROUND = 1;
    static final int FLIGHT = 2;
    static final int AIRBORNE = 3;
    static final int SWIM = 4;
    static final int GLIDE = 5;
    static final int WATER = 6;

    private VrMovementMode() {}

    static boolean isValid(int mode) { return mode >= DISABLED && mode <= WATER; }

    static int select(boolean disabled, boolean grounded, boolean flying, boolean gliding,
                      boolean swimmingFlag, boolean inWater) {
        if (disabled) return DISABLED;
        // isSwimming is the gameplay flag; isVisuallySwimming also includes land crawling.
        if (swimmingFlag) return SWIM;
        // Water travel alone only enables upright treading/paddling. Shallow wading plants the feet.
        if (inWater && !grounded) return WATER;
        if (gliding) return GLIDE;
        if (flying) return FLIGHT;
        return grounded ? GROUND : AIRBORNE;
    }
}
