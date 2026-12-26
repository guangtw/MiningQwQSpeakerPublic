package com.example.client;

import com.example.util.MediaDiagnostics;
import net.fabricmc.loader.api.FabricLoader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/** 本地性能模式持久化；不进入世界存档或联机协议。 */
public final class ClientPerformanceConfig {
    private static final Logger LOGGER = LoggerFactory.getLogger(ClientPerformanceConfig.class);
    private static final Path PATH = FabricLoader.getInstance().getConfigDir()
            .resolve("miningqwq").resolve("client-performance.json");

    private static volatile ClientPerformanceMode mode = load();

    private ClientPerformanceConfig() {
    }

    public static void ensureLoaded() {
        // 触发类初始化；配置已经由静态字段以 UTF-8 读取。
    }

    public static ClientPerformanceMode mode() {
        return mode;
    }

    public static synchronized void setMode(ClientPerformanceMode next) {
        ClientPerformanceMode safe = next != null ? next : ClientPerformanceMode.QUALITY;
        mode = safe;
        try {
            Files.createDirectories(PATH.getParent());
            Files.writeString(PATH, "{\n  \"mode\": \"" + safe.name() + "\"\n}\n",
                    StandardCharsets.UTF_8);
        } catch (IOException e) {
            LOGGER.warn("[ClientPerformance] Cannot save settings ({})", MediaDiagnostics.failure(e));
        }
    }

    private static ClientPerformanceMode load() {
        if (!Files.isRegularFile(PATH)) {
            return ClientPerformanceMode.QUALITY;
        }
        try {
            String json = Files.readString(PATH, StandardCharsets.UTF_8);
            String key = "\"mode\"";
            int keyAt = json.indexOf(key);
            int colon = keyAt >= 0 ? json.indexOf(':', keyAt + key.length()) : -1;
            int quoteStart = colon >= 0 ? json.indexOf('"', colon + 1) : -1;
            int quoteEnd = quoteStart >= 0 ? json.indexOf('"', quoteStart + 1) : -1;
            if (quoteStart >= 0 && quoteEnd > quoteStart) {
                return ClientPerformanceMode.parse(json.substring(quoteStart + 1, quoteEnd));
            }
        } catch (Exception e) {
            LOGGER.warn("[ClientPerformance] Cannot load settings, using quality mode ({})", MediaDiagnostics.failure(e));
        }
        return ClientPerformanceMode.QUALITY;
    }
}
