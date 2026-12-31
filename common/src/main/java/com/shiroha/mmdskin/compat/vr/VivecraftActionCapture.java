package com.shiroha.mmdskin.compat.vr;

import java.lang.reflect.Method;

final class VivecraftActionCapture {
    private final Object action;
    private final Method setAll, setHand;
    private final Object[] hands;
    private final boolean[] enabled;
    private boolean sawPress;

    VivecraftActionCapture(Object action) throws ReflectiveOperationException {
        this.action = action;
        Class<?> type = action.getClass();
        setAll = type.getMethod("setEnabled", boolean.class);
        if ((boolean)type.getMethod("isHanded").invoke(action)) {
            Method query = java.util.Arrays.stream(type.getMethods())
                    .filter(method -> method.getName().equals("isEnabledRaw") && method.getParameterCount() == 1
                            && method.getParameterTypes()[0].isEnum())
                    .findFirst().orElseThrow(() -> new NoSuchMethodException("Handed action enabled query unavailable"));
            Class<?> handType = query.getParameterTypes()[0];
            hands = handType.getEnumConstants();
            enabled = new boolean[hands.length];
            setHand = type.getMethod("setEnabled", handType, boolean.class);
            for (int i = 0; i < hands.length; i++) enabled[i] = (boolean)query.invoke(action, hands[i]);
        } else {
            hands = null; setHand = null;
            enabled = new boolean[]{(boolean)type.getMethod("isEnabledRaw").invoke(action)};
        }
    }

    Object action() { return action; }
    void disable() throws ReflectiveOperationException { setAll.invoke(action, false); }
    void restore() throws ReflectiveOperationException {
        if (hands == null) setAll.invoke(action, enabled[0]);
        else for (int i = 0; i < hands.length; i++) setHand.invoke(action, hands[i], enabled[i]);
    }
    boolean shouldRelease(boolean requested, boolean running, boolean down, boolean released) {
        sawPress |= down;
        // A disabled/inactive action set is not a release; do not replay a held press after closing UI.
        return !requested && (!running || !sawPress || released);
    }
}
