package com.shiroha.mmdskin.compat.vr;

import java.lang.reflect.Method;
import java.util.Optional;

/** Resolves the current provider's input origin, without assuming an OpenVR handle. */
final class VivecraftInputOriginResolver {
    private static final ClassValue<Optional<Method>> METHODS = new ClassValue<>() {
        @Override protected Optional<Method> computeValue(Class<?> provider) {
            try {
                return Optional.of(provider.getMethod("resolveInputOriginControllerType", long.class));
            } catch (NoSuchMethodException absent) {
                // Older desktop Vivecraft has no public bridge. Resolve its provider method
                // on the actual runtime type, rather than invoking MCOpenVR on MCOpenXR.
                for (Class<?> type = provider; type != null; type = type.getSuperclass()) {
                    try {
                        Method method = type.getDeclaredMethod("getOriginControllerType", long.class);
                        return method.trySetAccessible() ? Optional.of(method) : Optional.empty();
                    } catch (NoSuchMethodException ignored) { }
                }
                return Optional.empty();
            }
        }
    };

    private VivecraftInputOriginResolver() { }

    /** Vivecraft uses 0 for main hand, 1 for off hand and -1 for unknown. */
    static int hand(Object provider, long origin) throws ReflectiveOperationException {
        if (provider == null || origin == 0) return -1;
        Optional<Method> method = METHODS.get(provider.getClass());
        if (method.isEmpty()) return -1;
        Object controller = method.get().invoke(provider, origin);
        if (!(controller instanceof Enum<?> value)) return -1;
        return switch (value.name()) { case "RIGHT" -> 0; case "LEFT" -> 1; default -> -1; };
    }
}
