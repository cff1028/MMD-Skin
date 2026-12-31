package com.shiroha.mmdskin.multiplayer.model;

import java.io.IOException;
import java.nio.file.*;
import java.util.Properties;
import org.apache.logging.log4j.LogManager;

/** Per-install preferences. Only the affirmative button records the current consent version. */
public final class ModelSharingPreferences {
    private static final String CONSENT_VERSION = "1";
    private final Path file;
    private boolean upload, accepted, hideHost, hideUpload;

    public ModelSharingPreferences(Path file) {
        this.file = file;
        Properties p = new Properties();
        try {
            if (Files.exists(file)) {
                try (var reader = Files.newBufferedReader(file)) { p.load(reader); }
            }
            upload = Boolean.parseBoolean(p.getProperty("uploadMyModel", "false").trim());
            accepted = upload && CONSENT_VERSION.equals(p.getProperty("acceptedDisclaimerVersion"));
            hideHost = Boolean.parseBoolean(p.getProperty("hideHostNotice", "false"));
            hideUpload = Boolean.parseBoolean(p.getProperty("hideUploadNotice", "false"));
            if (Files.notExists(file) || (!upload && p.containsKey("acceptedDisclaimerVersion"))) save();
        } catch (IOException | IllegalArgumentException e) { LogManager.getLogger().warn("Cannot read {}", file, e); }
    }

    public boolean canUpload() { return upload && accepted; }
    public boolean needsConsent() { return upload && !accepted; }
    public boolean hidesHostNotice() { return hideHost; }
    public boolean hidesUploadNotice() { return hideUpload; }
    public void decide(boolean allow) { upload = accepted = allow; save(); }
    public void hideNotice(boolean host) {
        if (host) hideHost = true;
        else hideUpload = true;
        save();
    }

    private void save() {
        Properties p = new Properties();
        p.setProperty("uploadMyModel", String.valueOf(upload));
        p.setProperty("hideHostNotice", String.valueOf(hideHost));
        p.setProperty("hideUploadNotice", String.valueOf(hideUpload));
        if (accepted) p.setProperty("acceptedDisclaimerVersion", CONSENT_VERSION);
        Path tmp = null;
        try {
            Files.createDirectories(file.getParent());
            tmp = Files.createTempFile(file.getParent(), "model-sharing-", ".tmp");
            try (var writer = Files.newBufferedWriter(tmp)) {
                p.store(writer, "Set uploadMyModel=true to request sharing your selected model. Restart the client after editing.\n"
                        + "Confirm the in-game disclaimer before the first upload. Receiving other players' models is independent.\n"
                        + "Only share assets you have permission to distribute. Other players can retain copies.\n"
                        + "The mod authors do not review player files or grant rights to them.");
            }
            try { Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING); }
            catch (AtomicMoveNotSupportedException e) { Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING); }
        } catch (IOException e) { LogManager.getLogger().warn("Cannot save {}", file, e); }
        finally {
            if (tmp != null) try { Files.deleteIfExists(tmp); } catch (IOException ignored) { }
        }
    }
}
