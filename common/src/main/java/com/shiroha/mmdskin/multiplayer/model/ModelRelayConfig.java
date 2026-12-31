package com.shiroha.mmdskin.multiplayer.model;

import org.apache.logging.log4j.LogManager;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.Properties;

public record ModelRelayConfig(boolean enabled, int maxBytes, int bytesPerSecond) {
    public static final String FILE = "config/mmdskin/model-relay.properties";
    private static final String DEFAULTS = """
            # MMD Skin model forwarding. Restart the server or reopen the world after editing.
            # The mod authors provide the transfer mechanism and do not review, license or endorse player files.
            # Operators and uploaders are responsible for permission to redistribute models, textures and motions.
            # Other players receive a copy and may retain it after the sender disconnects or disables sharing.
            forwardModels=false
            # Maximum size of one complete uncompressed package in MiB (1-512).
            maxModelMiB=64
            # Aggregate forwarded model data in KiB per second (1-65536), across all players.
            syncKiBPerSecond=1024
            """;

    public static ModelRelayConfig read(Path file) {
        Properties p = new Properties();
        try {
            Files.createDirectories(file.getParent());
            if (Files.notExists(file)) Files.writeString(file, DEFAULTS, StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW);
            try (var reader = Files.newBufferedReader(file)) { p.load(reader); }
            return new ModelRelayConfig(Boolean.parseBoolean(p.getProperty("forwardModels", "false").trim()),
                    number(p, "maxModelMiB", 64, 512) * 1024 * 1024,
                    number(p, "syncKiBPerSecond", 1024, 65536) * 1024);
        } catch (IOException | IllegalArgumentException e) {
            LogManager.getLogger().warn("Cannot read model relay settings at {}. Forwarding is disabled.", file, e);
            return new ModelRelayConfig(false, 64 * 1024 * 1024, 1024 * 1024);
        }
    }

    private static int number(Properties p, String key, int fallback, int max) {
        int value = Integer.parseInt(p.getProperty(key, String.valueOf(fallback)).trim());
        if (value < 1 || value > max) throw new IllegalArgumentException("Invalid " + key);
        return value;
    }
}
