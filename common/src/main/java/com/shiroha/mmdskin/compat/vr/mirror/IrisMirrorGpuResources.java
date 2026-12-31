package com.shiroha.mmdskin.compat.vr.mirror;

import com.mojang.blaze3d.platform.GlStateManager;
import org.apache.logging.log4j.LogManager;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;

import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/** Iris 1.8.x leaves several view-owned GL objects alive after pipeline.destroy(). */
final class IrisMirrorGpuResources {
    private final Set<Integer> programs = new HashSet<>();
    private int framebuffer, texture;

    static IrisMirrorGpuResources capture(Object pipeline) {
        var owned = new IrisMirrorGpuResources();
        try {
            Object terrain = field(field(pipeline, "sodiumPrograms"), "shaders");
            if (terrain instanceof Map<?, ?> shaders) {
                for (Object program : shaders.values()) owned.programs.add(id(program, "handle"));
            }
            owned.computes(field(pipeline, "setup"));
            owned.computes(field(pipeline, "shadowComputes"));
            Object passes = field(field(pipeline, "beginRenderer"), "passes");
            if (passes instanceof Iterable<?> list) {
                for (Object pass : list) {
                    owned.program(field(pass, "program"));
                    owned.computes(field(pass, "computes"));
                }
            }
            Object converter = field(pipeline, "colorSpaceConverter");
            owned.program(field(converter, "program"));
            owned.framebuffer = id(field(converter, "framebuffer"), "getId");
            if (field(converter, "swapTexture") instanceof Integer name) owned.texture = name;
        } catch (ReflectiveOperationException | RuntimeException failure) {
            LogManager.getLogger().debug("Could not inspect all optional Iris mirror resources", failure);
        }
        return owned;
    }

    private void computes(Object array) throws ReflectiveOperationException {
        if (array instanceof Object[] values) for (Object value : values) program(value);
    }

    private void program(Object value) throws ReflectiveOperationException {
        if (value != null) programs.add(id(value, "getProgramId"));
    }

    private static int id(Object owner, String method) throws ReflectiveOperationException {
        return owner == null ? 0 : (int) owner.getClass().getMethod(method).invoke(owner);
    }

    private static Object field(Object owner, String name) throws IllegalAccessException {
        if (owner == null) return null;
        for (Class<?> type = owner.getClass(); type != null; type = type.getSuperclass()) {
            try {
                var field = type.getDeclaredField(name);
                field.setAccessible(true);
                return field.get(owner);
            } catch (NoSuchFieldException ignored) { }
        }
        return null;
    }

    // Nothing allocates GL names between Iris' teardown and this check. Later Iris versions
    // that already release an object therefore need no special version/double-delete handling.
    void releaseRemaining() {
        for (int program : programs) if (GL20.glIsProgram(program)) GlStateManager.glDeleteProgram(program);
        if (GL30.glIsFramebuffer(framebuffer)) GlStateManager._glDeleteFramebuffers(framebuffer);
        if (GL11.glIsTexture(texture)) GlStateManager._deleteTexture(texture);
    }
}
