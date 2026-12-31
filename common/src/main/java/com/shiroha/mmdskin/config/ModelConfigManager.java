/** Public callers receive defensive copies. Internal readers share the cached view. */
package com.shiroha.mmdskin.config;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.File;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

public class ModelConfigManager {
    private static final Logger logger = LogManager.getLogger();
    private static final String MODEL_CONFIGS_DIR = "model_configs";
    private static final ConcurrentHashMap<String, ModelConfigData> cache = new ConcurrentHashMap<>();
    private static volatile Supplier<File> configRootDirSupplier = PathConstants::getConfigRootDir;
    private static volatile Supplier<File> modelRootDirSupplier = PathConstants::getEntityPlayerDir;
    private static final ModelProfileStore profiles = new ModelProfileStore(
            () -> modelRootDirSupplier.get().toPath(), () -> resolveConfigRootDir().toPath());
    public static ModelProfileStore profiles() { return profiles; }

    private ModelConfigManager() {
    }

    public static ModelConfigData getConfig(String modelName) {
        return getCachedConfig(modelName).copy();
    }

    public static ModelConfigData getLiveConfig(String modelName) {
        return getCachedConfig(modelName);
    }

    private static ModelConfigData getCachedConfig(String modelName) {
        if (modelName == null || modelName.isEmpty()
                || modelName.equals(UIConstants.DEFAULT_MODEL_NAME)) {
            return new ModelConfigData();
        }

        return cache.computeIfAbsent(modelName, name -> {
            File configFile = getConfigFile(name);
            ModelConfigData config = ModelConfigData.load(configFile).normalizedCopy();
            try {
                if (profiles.available(name)) {
                    profiles.migrate(name, config, configFile.exists());
                    profiles.calibration(name).apply(config);
                    profiles.items(name).defaultTransform.apply(config);
                }
            } catch (RuntimeException failure) { logger.warn("模型配置读取失败，保留旧配置: {}", name, failure); }
            logger.debug("加载模型配置: {} (眼球角度: {})", name, config.eyeMaxAngle);
            return config;
        });
    }

    public static void saveConfig(String modelName, ModelConfigData config) {
        if (modelName == null || modelName.isEmpty()
                || modelName.equals(UIConstants.DEFAULT_MODEL_NAME)) {
            return;
        }

        ModelConfigData safeCopy = config == null ? new ModelConfigData() : config.normalizedCopy();
        if (profiles.available(modelName)) {
            VrCalibrationData calibration = VrCalibrationData.from(safeCopy);
            if (!calibration.equals(profiles.calibration(modelName))) profiles.saveCalibration(modelName, calibration);
            HeldItemProfiles items = profiles.items(modelName);
            HeldItemTransform transform = HeldItemTransform.from(safeCopy);
            if (!transform.equals(items.defaultTransform)) { items.defaultTransform = transform; profiles.saveItems(modelName, items); }
        }
        cache.put(modelName, safeCopy);
        File configFile = getConfigFile(modelName);
        safeCopy.save(configFile);
    }

    /** Applies a defensive, normalized preview without writing the model's saved JSON file. */
    public static void previewConfig(String modelName, ModelConfigData config) {
        if (modelName == null || modelName.isEmpty()
                || modelName.equals(UIConstants.DEFAULT_MODEL_NAME)) {
            return;
        }
        cache.put(modelName, config == null ? new ModelConfigData() : config.normalizedCopy());
    }

    public static void invalidate(String modelName) {
        cache.remove(modelName);
    }

    public static void invalidateAll() {
        cache.clear();
    }

    public static File getConfigFile(String modelName) {
        File dir = new File(resolveConfigRootDir(), MODEL_CONFIGS_DIR);
        return new File(dir, sanitizeModelName(modelName) + ".json");
    }

    private static String sanitizeModelName(String name) {
        if (name == null) return "unknown";
        return name.replace('/', '_').replace('\\', '_')
                .replace("..", "__").replace('\0', '_');
    }

    public static File getConfigDir() {
        return new File(resolveConfigRootDir(), MODEL_CONFIGS_DIR);
    }

    static void setConfigRootDirSupplierForTesting(Supplier<File> supplier) {
        configRootDirSupplier = supplier != null ? supplier : PathConstants::getConfigRootDir;
        modelRootDirSupplier = supplier != null ? () -> new File(supplier.get(), "test-models") : PathConstants::getEntityPlayerDir;
        profiles.invalidate();
    }

    private static File resolveConfigRootDir() {
        return Objects.requireNonNullElseGet(configRootDirSupplier.get(), PathConstants::getConfigRootDir);
    }
}
