package com.shiroha.mmdskin.ui.spatial.backend;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import static org.junit.jupiter.api.Assertions.*;

class AvatarSourceStampTest {
    @TempDir Path folder;
    String stamp() throws Exception {
        var result = new StringBuilder(); AvatarSourceStamp.appendFiles(result, folder); return result.toString();
    }
    @Test void generatedTexturesDoNotInvalidateButModelAndSourceTexturesDo() throws Exception {
        Path model = Files.writeString(folder.resolve("test.vrm"), "model");
        String original = stamp();
        Path generated = Files.writeString(folder.resolve(".vrm_tex_0.png"), "extracted");
        Files.writeString(folder.resolve(".vrm_tex_0_abcd.png"), "content addressed");
        Files.writeString(folder.resolve(".vrm_tex_0_abcd.123.tmp"), "being published");
        assertEquals(original, stamp());
        Files.writeString(folder.resolve("mmdskin-profiles.json"), "calibration and item rules");
        Files.writeString(folder.resolve(".mmdskin-profile-123.tmp"), "atomic write");
        assertEquals(original, stamp());
        Files.writeString(generated, "regenerated texture");
        assertEquals(original, stamp());
        Files.writeString(model, "updated model");
        assertNotEquals(original, stamp());
        String updated = stamp();
        Files.writeString(folder.resolve("body.png"), "source texture");
        assertNotEquals(updated, stamp());
        updated = stamp();
        Files.createDirectories(folder.resolve("anims"));
        Files.writeString(folder.resolve("anims/idle.vmd"), "new pose");
        assertNotEquals(updated, stamp());
    }
}
