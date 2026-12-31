package com.shiroha.mmdskin.player.sync;

import com.shiroha.mmdskin.config.PathConstants;
import com.shiroha.mmdskin.expression.ExpressionApplicationService;
import com.shiroha.mmdskin.expression.ExpressionSelection;
import com.shiroha.mmdskin.expression.ExpressionSelectionCodec;
import com.shiroha.mmdskin.renderer.runtime.model.MMDModelManager;
import java.io.File;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

public final class MorphSyncHelper {
    private static final Logger LOGGER = LogManager.getLogger();

    private MorphSyncHelper() {
    }

    public static void applyRemoteMorph(MMDModelManager.Model model, String playerName, String morphName) {
        ExpressionSelection selection = ExpressionSelectionCodec.decode(morphName);
        if (selection.type() == ExpressionSelection.Type.FILE) {
            String filePath = findVpdFile(selection.value(), model.model.getModelDir());
            if (filePath == null) {
                LOGGER.warn("[MorphSync] Local VPD file not found: {}", selection.value());
                return;
            }
            selection = ExpressionSelection.file(filePath);
        }
        ExpressionApplicationService.apply(
                model.model.getModelHandle(),
                selection,
                playerName);
    }

    private static String findVpdFile(String morphName, String modelDir) {
        String path = PathConstants.getCustomMorphPath(morphName);
        if (new File(path).exists()) {
            return path;
        }

        path = PathConstants.getDefaultMorphPath(morphName);
        if (new File(path).exists()) {
            return path;
        }

        if (modelDir != null && !modelDir.isEmpty()) {
            path = new File(modelDir, morphName + PathConstants.VPD_EXTENSION).getAbsolutePath();
            if (new File(path).exists()) {
                return path;
            }
        }
        return null;
    }
}
