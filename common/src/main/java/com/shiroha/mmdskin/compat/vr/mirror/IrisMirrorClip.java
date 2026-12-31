package com.shiroha.mmdskin.compat.vr.mirror;

import org.joml.Vector4f;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL41;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Clip only the mirror's geometry programs. Sky, shadow and composite passes retain the pack's shaders.
 */
public final class IrisMirrorClip {
    public interface GeometryHook {}
    public interface TerrainHook {}
    private static final Pattern VERSION = Pattern.compile("(?m)^\\h*#\\h*version\\b[^\\n]*\\n");
    private static final Pattern SPECIAL_COORDINATES = Pattern.compile("\\b(early_fragment_tests|origin_upper_left|pixel_center_integer)\\b");
    private static final String UNIFORM = "mmdskinMirrorPlane";
    private static IrisMirrorClip building;
    private static final Vector4f current = new Vector4f();
    private record Uniform(int program, int location) {}
    private final ArrayList<Uniform> uniforms = new ArrayList<>();
    private final Vector4f uploaded = new Vector4f();
    private int terrainPrograms;
    private boolean compatible;

    void beginLink(boolean hooks) {
        compatible = hooks;
        building = hooks ? this : null;
    }

    static void endLink() { building = null; }

    void finishLink() {
        // Unpatched Sodium terrain uses its own default program if any of these are absent.
        compatible &= terrainPrograms == 3 && uniforms.size() > terrainPrograms;
    }

    boolean compatible() { return compatible; }

    public static String fragment(String program, String source) {
        if (building == null || source == null || program.startsWith("sky") || program.contains("shadow")) return source;
        if (SPECIAL_COORDINATES.matcher(source).find()) {
            building.compatible = false;
            return source;
        }
        return withClip(source);
    }

    static String withClip(String source) {
        var version = VERSION.matcher(source);
        if (!version.find()) throw new IllegalArgumentException("Missing Iris fragment shader version");
        // Leave #extension ordering and the pack's transformed main function intact.
        return source.substring(0, version.end()) + "#define main mmdskinMirrorGeometryMain\n"
                + source.substring(version.end()) + "\n#undef main\nuniform vec4 " + UNIFORM + ";\nvoid main() {\n"
                + "    if (dot(vec4(gl_FragCoord.xyw, 1.0), mmdskinMirrorPlane) < 0.0) discard;\n"
                + "    mmdskinMirrorGeometryMain();\n}\n";
    }

    public static Map<?, String> terrain(String pass, Map<?, String> stages) {
        if (building == null || pass.contains("shadow")) return stages;
        Map<Object, String> copy = new LinkedHashMap<>(stages);
        copy.replaceAll((type, src) -> ((Enum<?>)type).name().equals("FRAGMENT") ? fragment(pass, src) : src);
        return copy;
    }

    public static boolean linked(int program) {
        if (building == null) return false;
        int location = GL20.glGetUniformLocation(program, UNIFORM);
        if (location < 0) return false;
        building.uniforms.add(new Uniform(program, location));
        return true;
    }

    public static void terrainLinked(Object program) {
        if (building == null) return;
        try {
            if (linked((int)program.getClass().getMethod("handle").invoke(program))) building.terrainPrograms++;
        }
        catch (ReflectiveOperationException failure) { throw new IllegalStateException("Unknown Sodium program", failure); }
    }

    void apply(Vector4f plane) {
        if (plane == null) current.zero();
        else current.set(plane);
        if (uploaded.equals(current)) return;
        var caps = GL.getCapabilities();
        boolean direct = caps.OpenGL41 || caps.GL_ARB_separate_shader_objects;
        int previous = direct ? 0 : GL20.glGetInteger(GL20.GL_CURRENT_PROGRAM);
        try {
            for (Uniform u : uniforms) {
                if (direct) GL41.glProgramUniform4f(u.program, u.location, current.x, current.y, current.z, current.w);
                else {
                    GL20.glUseProgram(u.program);
                    GL20.glUniform4f(u.location, current.x, current.y, current.z, current.w);
                }
            }
            uploaded.set(current);
        } finally {
            if (!direct) GL20.glUseProgram(previous);
        }
    }

    static void endFrame() { current.zero(); }

    /** Authored MMD material programs are shared with the main view. */
    public static void applyMaterial(int location) {
        if (current.z != 0 && com.shiroha.mmdskin.renderer.compat.IrisCompat.isRenderingShadows())
            GL20.glUniform4f(location, 0, 0, 0, 0);
        else GL20.glUniform4f(location, current.x, current.y, current.z, current.w);
    }

    void forget() {
        terrainPrograms = 0;
        compatible = false;
        uploaded.zero();
        uniforms.clear();
    }
}
