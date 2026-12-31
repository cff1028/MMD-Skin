package com.shiroha.mmdskin.ui.spatial.backend;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** Only source assets invalidate a portrait. Extracted VRM textures are generated during loading. */
final class AvatarSourceStamp {
    static void appendFiles(StringBuilder stamp, Path folder) throws IOException {
        try (var files = Files.walk(folder, 12)) {
            for (Path path : files.filter(Files::isRegularFile)
                    .filter(path -> !path.getFileName().toString().startsWith(".vrm_tex_"))
                    .filter(path -> !path.getFileName().toString().equals("mmdskin-profiles.json")
                            && !path.getFileName().toString().startsWith(".mmdskin-profile-"))
                    .sorted().limit(20000).toList()) {
                stamp.append('\n').append(folder.relativize(path)).append(':')
                        .append(Files.size(path)).append(':').append(Files.getLastModifiedTime(path));
            }
        }
    }
}
