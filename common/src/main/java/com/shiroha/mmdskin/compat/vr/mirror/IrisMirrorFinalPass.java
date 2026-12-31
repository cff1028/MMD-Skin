package com.shiroha.mmdskin.compat.vr.mirror;

import net.minecraft.client.Minecraft;
import org.lwjgl.opengl.GL11;
import org.lwjgl.system.MemoryStack;

import java.util.Optional;
import java.util.regex.Pattern;

/** Only the last display draw can be cropped without restricting texture reads by the pack. */
public final class IrisMirrorFinalPass {
    private static final Pattern COMMENTS = Pattern.compile("/\\*.*?\\*/|//[^\\r\\n]*", Pattern.DOTALL);
    private static final Pattern TEXTURE_LOD = Pattern.compile(
            "(?m)^[\\t ]*#\\h*extension\\h+GL_ARB_shader_texture_lod\\h*:\\h*(?:enable|require|warn|disable)\\h*$");
    private static final Pattern GLOBAL_EFFECT = Pattern.compile(
            "#\\s*(?:include|extension|define|pragma)\\b|\\b(?:buffer|atomic\\w*|imageStore\\w*|imageAtomic\\w*|subgroup\\w*)\\b");

    private IrisMirrorFinalPass() {}

    static boolean colorOnly(Object programs) {
        try {
            var id = Class.forName("net.irisshaders.iris.shaderpack.loading.ProgramId", false, programs.getClass().getClassLoader());
            var source = (Optional<?>) programs.getClass().getMethod("get", id).invoke(programs, id.getField("Final").get(null));
            if (source.isEmpty()) return false;
            var fragment = (Optional<?>) source.get().getClass().getMethod("getFragmentSource").invoke(source.get());
            return fragment.isPresent() && colorOnly((String) fragment.get());
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unknown) {
            return false;
        }
    }

    // Iris has already expanded the pack's includes and preprocessed the source. Keep the
    // full draw for unfamiliar extensions, memory writes, or unexpanded directives.
    static boolean colorOnly(String fragment) {
        String code = COMMENTS.matcher(fragment).replaceAll(" ");
        return !code.isBlank() && !GLOBAL_EFFECT.matcher(TEXTURE_LOD.matcher(code).replaceAll("")).find();
    }

    public static void draw(Runnable draw) {
        var target = Minecraft.getInstance().getMainRenderTarget();
        var rect = VrMirrorRenderer.displayPixels(target.width, target.height);
        if (rect == null || rect.width() == target.width && rect.height() == target.height
                || GL11.glIsEnabled(GL11.GL_SCISSOR_TEST)) {
            draw.run();
            return;
        }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            var previous = stack.mallocInt(4);
            GL11.glGetIntegerv(GL11.GL_SCISSOR_BOX, previous);
            GL11.glScissor(rect.x(), rect.y(), rect.width(), rect.height());
            GL11.glEnable(GL11.GL_SCISSOR_TEST);
            try { draw.run(); }
            finally {
                GL11.glDisable(GL11.GL_SCISSOR_TEST);
                GL11.glScissor(previous.get(0), previous.get(1), previous.get(2), previous.get(3));
            }
        }
    }
}
