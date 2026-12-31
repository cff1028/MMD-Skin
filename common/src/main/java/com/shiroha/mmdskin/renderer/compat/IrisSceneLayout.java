package com.shiroha.mmdskin.renderer.compat;

import java.lang.reflect.Method;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Use the dedicated opaque image when the pack refracts it. Other layouts sample the resolved display
 * image.
 */
record IrisSceneLayout(int buffer, boolean afterComposite, int encoding, boolean jittered) {
    static final int DISPLAY = 0, LINEAR = 1, REC2020 = 2, FOURTH_ROOT = 3, LINEAR_DISPLAY = 4;
    static final IrisSceneLayout RESOLVED = new IrisSceneLayout(-1, false, DISPLAY, false);
    private static final Pattern SOLID_COLOR = Pattern.compile(
            "\\bsolidColor\\s*=\\s*texelFetch\\s*\\(\\s*colortex(\\d+)\\s*,");
    private static final Pattern USE_SOLID_COLOR = Pattern.compile("\\bbackColor\\s*=\\s*solidColor\\s*\\.rgb\\b");
    private static final Pattern ENCODE_COLOR = Pattern.compile(
            "\\bfinalComposite\\s*=\\s*LinearToCurve\\s*\\(\\s*finalComposite\\s*\\)");
    private static final Pattern FOURTH_ROOT_CURVE = Pattern.compile(
            "\\breturn\\s+pow\\s*\\(\\s*c\\s*,\\s*vec3\\s*\\(\\s*0?\\.250*\\s*\\)\\s*\\)");
    private static final Pattern CURVED_COLOR = Pattern.compile(
            "\\bfinalComposite\\s*=\\s*CurveToLinear\\s*\\(\\s*texelFetch\\s*\\(\\s*colortex(\\d+)\\s*,");

    static IrisSceneLayout resolve(Object programs) throws ReflectiveOperationException {
        Class<?> type = programs.getClass();
        Object directives = type.getMethod("getPackDirectives").invoke(programs);
        int fallback = (int) directives.getClass().getMethod("getFallbackTex").invoke(directives);
        Class<?> stages = Class.forName("net.irisshaders.iris.shaderpack.loading.ProgramArrayId", false, type.getClassLoader());
        Method get = type.getMethod("getComposite", stages);
        Object[] composites = (Object[]) get.invoke(programs, stages.getField("Composite").get(null));
        Object[] deferred = (Object[]) get.invoke(programs, stages.getField("Deferred").get(null));
        return identify(fallback, fragment(composites, 0), fragment(composites, 1),
                fragment(deferred, 4), fragment(composites, 9));
    }

    private static String fragment(Object[] programs, int index) throws ReflectiveOperationException {
        if (index >= programs.length || programs[index] == null) return "";
        Object program = programs[index];
        return ((Optional<?>) program.getClass().getMethod("getFragmentSource").invoke(program))
                .map(String.class::cast).orElse("");
    }

    static IrisSceneLayout identify(int fallback, String first, String second, String lighting, String taa) {
        if (ENCODE_COLOR.matcher(first).find() && FOURTH_ROOT_CURVE.matcher(first).find()) {
            var read = CURVED_COLOR.matcher(second);
            if (read.find()) return new IrisSceneLayout(Integer.parseInt(read.group(1)), true, FOURTH_ROOT, false);
        }
        if (USE_SOLID_COLOR.matcher(first).find()) {
            var read = SOLID_COLOR.matcher(first);
            if (read.find()) return new IrisSceneLayout(Integer.parseInt(read.group(1)), false, LINEAR,
                    taa.contains("solidColor = temporalAntiAliasing("));
        }
        if (lighting.contains("out vec3 scene_color;") && lighting.contains("rec709_to_rec2020")
                && lighting.contains("gbuffer_data_0")) return new IrisSceneLayout(fallback, false, REC2020, false);
        return RESOLVED;
    }
}
