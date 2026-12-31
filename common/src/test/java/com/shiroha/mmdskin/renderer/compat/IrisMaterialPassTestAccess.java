package com.shiroha.mmdskin.renderer.compat;

import java.lang.reflect.Field;
import java.util.List;

public final class IrisMaterialPassTestAccess {
    private IrisMaterialPassTestAccess() {}

    public static void collect() {
        queue().begin(true);
    }

    public static void flush() {
        for (IrisMaterialPass.Entry entry : queue().finish()) entry.draw().run();
    }

    static List<IrisMaterialPass.Entry> drain() {
        return queue().drain();
    }

    public static void discard() {
        queue().begin(false);
    }

    public static void drawVisible(Runnable draw) {
        IrisMaterialPass.draw(List.of(new IrisMaterialPass.Entry(0, draw)), IrisSceneLayout.RESOLVED,
                IrisMaterialPass.Pass.VISIBLE, false);
    }

    private static IrisMaterialPass.Queue queue() {
        try {
            Field field = IrisMaterialPass.class.getDeclaredField("QUEUE");
            field.setAccessible(true);
            return (IrisMaterialPass.Queue) field.get(null);
        } catch (ReflectiveOperationException failure) {
            throw new AssertionError("Unable to access production deferred queue", failure);
        }
    }
}
