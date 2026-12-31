package com.shiroha.mmdskin.renderer.runtime.model.loading;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Properties;

public final class ModelPropertiesLoader {

    private static final Logger logger = LogManager.getLogger();

    private ModelPropertiesLoader() {
    }

    public static void load(String modelDir, Properties properties) {
        properties.clear();

        String pathToProperties = modelDir + "/model.properties";
        try (InputStream stream = new FileInputStream(pathToProperties)) {
            properties.load(stream);
            logger.debug("模型属性加载成功: {}", modelDir);
        } catch (IOException e) {
            logger.debug("模型属性文件未找到: {}", modelDir);
        }
    }
}
