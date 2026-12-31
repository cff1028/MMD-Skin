package com.shiroha.mmdskin.compat.vr;

import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL41;
import org.lwjgl.opengl.GLCapabilities;

/** Depth operations chosen from the current context's entry points, never the operating system. */
public final class VrGlCompat {
    private VrGlCompat() {}

    public record DepthRange(double near, double far) {}

    record DepthFunctions(boolean queryDouble, boolean queryFloat, boolean rangeDouble,
                          boolean rangeFloat, boolean clearDouble, boolean clearFloat) {
        boolean canQuery() { return queryDouble || queryFloat; }
        boolean canSetRange() { return rangeDouble || rangeFloat; }
        boolean canClear() { return clearDouble || clearFloat; }
    }

    interface DepthAccess {
        void queryDouble(int name, double[] values);
        void queryFloat(int name, float[] values);
        void rangeDouble(double near, double far);
        void rangeFloat(float near, float far);
        void clearDouble(double depth);
        void clearFloat(float depth);
    }

    private static final DepthAccess ACCESS = new DepthAccess() {
        public void queryDouble(int name, double[] values) { GL11.glGetDoublev(name, values); }
        public void queryFloat(int name, float[] values) { GL11.glGetFloatv(name, values); }
        public void rangeDouble(double near, double far) { GL11.glDepthRange(near, far); }
        public void rangeFloat(float near, float far) { GL41.glDepthRangef(near, far); }
        public void clearDouble(double depth) { GL11.glClearDepth(depth); }
        public void clearFloat(float depth) { GL41.glClearDepthf(depth); }
    };

    private static DepthFunctions functions(GLCapabilities caps) {
        return new DepthFunctions(caps.glGetDoublev != 0, caps.glGetFloatv != 0,
                caps.glDepthRange != 0, caps.glDepthRangef != 0,
                caps.glClearDepth != 0, caps.glClearDepthf != 0);
    }

    public static boolean supportsDepthRange() {
        var functions = functions(GL.getCapabilities());
        return functions.canQuery() && functions.canSetRange();
    }

    public static boolean supportsClearDepth() { return functions(GL.getCapabilities()).canClear(); }

    public static DepthRange captureDepthRange() {
        return captureDepthRange(functions(GL.getCapabilities()), ACCESS);
    }

    static DepthRange captureDepthRange(DepthFunctions functions, DepthAccess access) {
        double[] values = query(functions, access, GL11.GL_DEPTH_RANGE, 2);
        return new DepthRange(values[0], values[1]);
    }

    public static double getDepthClearValue() {
        return query(functions(GL.getCapabilities()), ACCESS, GL11.GL_DEPTH_CLEAR_VALUE, 1)[0];
    }

    private static double[] query(DepthFunctions functions, DepthAccess access, int name, int count) {
        double[] values = new double[count];
        if (functions.queryDouble()) access.queryDouble(name, values);
        else if (functions.queryFloat()) {
            float[] floats = new float[count];
            access.queryFloat(name, floats);
            for (int i = 0; i < count; i++) values[i] = floats[i];
        } else throw new UnsupportedOperationException("Renderer has no depth-state query entry point");
        return values;
    }

    public static void setDepthRange(double near, double far) {
        setDepthRange(functions(GL.getCapabilities()), ACCESS, near, far);
    }

    static void setDepthRange(DepthFunctions functions, DepthAccess access, double near, double far) {
        if (functions.rangeDouble()) access.rangeDouble(near, far);
        else if (functions.rangeFloat()) access.rangeFloat((float) near, (float) far);
        else throw new UnsupportedOperationException("Renderer has no depth-range entry point");
    }

    public static void clearDepth(double depth) {
        clearDepth(functions(GL.getCapabilities()), ACCESS, depth);
    }

    static void clearDepth(DepthFunctions functions, DepthAccess access, double depth) {
        if (functions.clearDouble()) access.clearDouble(depth);
        else if (functions.clearFloat()) access.clearFloat((float) depth);
        else throw new UnsupportedOperationException("Renderer has no clear-depth entry point");
    }

    public static boolean supportsFramebufferCapture() {
        GLCapabilities caps = GL.getCapabilities();
        return caps.glGenFramebuffers != 0 && caps.glBindFramebuffer != 0
                && caps.glFramebufferTexture2D != 0 && caps.glCheckFramebufferStatus != 0
                && caps.glDeleteFramebuffers != 0;
    }
}
