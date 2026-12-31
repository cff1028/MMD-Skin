package com.shiroha.mmdskin.ui.spatial.render;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.lwjgl.opengl.GL;
import org.lwjgl.system.MemoryStack;

import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.glfw.GLFW.*;
import static org.lwjgl.opengl.GL33C.*;

@EnabledIfSystemProperty(named = "mmdskin.test.gl", matches = "true")
class SidebarCrossfadeGlTest {
    private static final int PAGE = 0, SNAPSHOT = 1;
    private static final int X = 256, Y = 192, SIZE = 32;

    @Test void interruptedSelectionStartsFromTheDisplayedPremultipliedPixels() {
        assertTrue(glfwInit());
        long window = 0;
        try {
            glfwWindowHint(GLFW_VISIBLE, GLFW_FALSE);
            glfwWindowHint(GLFW_CONTEXT_VERSION_MAJOR, 3);
            glfwWindowHint(GLFW_CONTEXT_VERSION_MINOR, 3);
            glfwWindowHint(GLFW_OPENGL_PROFILE, GLFW_OPENGL_CORE_PROFILE);
            window = glfwCreateWindow(32, 32, "Sidebar crossfade", 0, 0);
            assertNotEquals(0, window);
            glfwMakeContextCurrent(window);
            GL.createCapabilities();
            try (var target = new SpatialMenuCanvasTarget()) {
                int red = 0x80FF0000, blue = 0x400000FF, green = 0xFF00FF00;
                frame(target, red, false, 1);
                var start = pixel(target);
                frame(target, blue, true, 0);
                assertArrayEquals(start, pixel(target));
                frame(target, blue, false, .5f);
                var middle = pixel(target);
                int[] expected = {64, 0, 32, 96};
                for (int i = 0; i < expected.length; i++) assertEquals(expected[i], middle[i], 1);
                frame(target, green, true, 0);
                assertArrayEquals(middle, pixel(target));
                frame(target, green, false, 1);
                assertArrayEquals(new int[]{0, 255, 0, 255}, pixel(target));
                assertEquals(GL_NO_ERROR, glGetError());
            }
        } finally {
            glfwMakeContextCurrent(0);
            GL.setCapabilities(null);
            if (window != 0) glfwDestroyWindow(window);
            glfwTerminate();
        }
    }

    private static void frame(SpatialMenuCanvasTarget target, int color, boolean select, float progress) {
        target.renderSurface(canvas -> {
            var images = canvas.pageImages;
            if (select) assertTrue(images.freeze(PAGE, SNAPSHOT));
            images.capture(PAGE, X, Y, SIZE, SIZE, () -> {
                canvas.fill(X, Y, SIZE, SIZE, 0, color);
                images.crossfadeFrom(SNAPSHOT, X, Y, SIZE, SIZE, progress);
            });
            images.draw(PAGE, X, Y, SIZE, SIZE, 1);
        });
    }

    private static int[] pixel(SpatialMenuCanvasTarget target) {
        int ratio = SpatialMenuCanvasTarget.PIXEL_RATIO;
        try (var stack = MemoryStack.stackPush()) {
            var rgba = stack.malloc(4);
            glBindFramebuffer(GL_READ_FRAMEBUFFER, target.framebufferId());
            glReadPixels((X + SIZE / 2) * ratio, SpatialMenuCanvasTarget.HEIGHT - (Y + SIZE / 2) * ratio,
                    1, 1, GL_RGBA, GL_UNSIGNED_BYTE, rgba);
            glBindFramebuffer(GL_READ_FRAMEBUFFER, 0);
            return new int[]{rgba.get(0) & 255, rgba.get(1) & 255, rgba.get(2) & 255, rgba.get(3) & 255};
        }
    }
}
