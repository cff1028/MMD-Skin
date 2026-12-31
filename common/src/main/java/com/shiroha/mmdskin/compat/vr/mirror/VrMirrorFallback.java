package com.shiroha.mmdskin.compat.vr.mirror;

/** Scope failures to the current graphics context and mirror session. */
final class VrMirrorFallback {
    private Object context;
    private boolean sceneFailed;

    boolean useContext(Object next) {
        if (context == next) return false;
        boolean replaced = context != null;
        context = next;
        sceneFailed = false;
        return replaced;
    }

    VrMirrorController.Mode effectiveMode(VrMirrorController.Mode requested) {
        return sceneFailed && requested == VrMirrorController.Mode.HIGH
                ? VrMirrorController.Mode.LOW : requested;
    }

    boolean sceneFailed() {
        if (sceneFailed) return false;
        sceneFailed = true;
        return true;
    }

    void reset() { sceneFailed = false; }
}
