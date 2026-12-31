package com.shiroha.mmdskin.ui.spatial.render;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class SpatialMenuNativeLibraryTest {
    @TempDir Path temporary;

    @Test void androidUsesLauncherLibraryInsteadOfBundledLinuxNative() throws Exception {
        Path first = Files.createDirectory(temporary.resolve("first"));
        Path runtime = Files.createDirectory(temporary.resolve("runtime with spaces"));
        Path library = Files.write(runtime.resolve("liblwjgl_nanovg.so"), new byte[]{1});
        assertEquals(library.toString(), SpatialMenuNativeLibrary.androidLibrary("lwjgl_nanovg",
                Arrays.asList(null, "", first + ";" + runtime), ";"));
    }

    @Test void explicitlySelectedLauncherLibraryHasPriority() throws Exception {
        Path explicit = Files.write(temporary.resolve("custom-nanovg.so"), new byte[]{1});
        assertEquals(explicit.toString(), SpatialMenuNativeLibrary.androidLibrary(explicit.toString(), List.of(), ";"));
    }

    @Test void missingAndroidLibraryFailsBeforeExtractingGlibcResources() {
        var error = assertThrows(IllegalStateException.class, () ->
                SpatialMenuNativeLibrary.androidLibrary("lwjgl_nanovg", List.of(temporary.toString()), ";"));
        assertTrue(error.getMessage().contains("launcher's native paths"));
        assertFalse(Files.exists(temporary.resolve("liblwjgl_nanovg.so")));
    }
}
