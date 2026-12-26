package com.example.audio.soundfield;

import net.fabricmc.loader.api.FabricLoader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

/**
 * 声场配置（JSON，损坏时回退默认并 clamp）。
 */
public final class SoundfieldConfig {

    public enum Quality {
        LOW(80, 3, 48),
        MED(160, 4, 56),
        HIGH(300, 5, 64);

        public final int rayCount;
        public final int maxBounce;
        public final int maxDistance;

        Quality(int rayCount, int maxBounce, int maxDistance) {
            this.rayCount = rayCount;
            this.maxBounce = maxBounce;
            this.maxDistance = maxDistance;
        }

        public static Quality parse(String s) {
            if (s == null || s.isBlank()) {
                return HIGH;
            }
            try {
                return valueOf(s.trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                return HIGH;
            }
        }
    }

    private static final Logger LOGGER = LoggerFactory.getLogger(SoundfieldConfig.class);
    private static final SoundfieldConfig INSTANCE = load();

    /** False reproduces the pre-tuning mix, including its zero-delay bass dynamics. */
    public final boolean naturalTuning;
    public final Quality quality;
    public final int maxRadiators;
    public final long envUpdateIntervalMs;
    public final long sourceCacheTtlMs;
    public final float wetMixCap;
    public final float masterGain;
    public final boolean autoTimeAlign;
    public final boolean pathTraceEnabled;
    public final float earlyJourneyMax;
    public final float lateJourneyMax;
    public final float subCrossoverHz;
    public final float tweeterHighpassHz;
    public final float paramSmoothTauMs;
    public final int rayThreadPoolSize;

    private SoundfieldConfig(
            Quality quality,
            int maxRadiators,
            long envUpdateIntervalMs,
            long sourceCacheTtlMs,
            float wetMixCap,
            float masterGain,
            boolean autoTimeAlign,
            boolean pathTraceEnabled,
            float earlyJourneyMax,
            float lateJourneyMax,
            float subCrossoverHz,
            float tweeterHighpassHz,
            float paramSmoothTauMs,
            int rayThreadPoolSize, boolean naturalTuning) {
        this.naturalTuning = naturalTuning;
        this.quality = quality != null ? quality : Quality.HIGH;
        this.maxRadiators = clamp(maxRadiators, 1, 64);
        this.envUpdateIntervalMs = clamp(envUpdateIntervalMs, 100L, 2000L);
        this.sourceCacheTtlMs = clamp(sourceCacheTtlMs, 100L, 2000L);
        this.wetMixCap = clamp(wetMixCap, 0f, 0.95f);
        this.masterGain = clamp(masterGain, 0.05f, 4f);
        this.autoTimeAlign = autoTimeAlign;
        this.pathTraceEnabled = pathTraceEnabled;
        this.earlyJourneyMax = clamp(earlyJourneyMax, 4f, 40f);
        this.lateJourneyMax = clamp(lateJourneyMax, this.earlyJourneyMax + 1f, 80f);
        this.subCrossoverHz = clamp(subCrossoverHz, 60f, 200f);
        this.tweeterHighpassHz = clamp(tweeterHighpassHz, 1000f, 8000f);
        this.paramSmoothTauMs = clamp(paramSmoothTauMs, 10f, 200f);
        this.rayThreadPoolSize = clamp(rayThreadPoolSize, 1, 16);
    }

    public static SoundfieldConfig get() {
        return INSTANCE;
    }

    public static SoundfieldConfig defaults() {
        return defaults(true);
    }

    public static SoundfieldConfig defaults(boolean naturalTuning) {
        return new SoundfieldConfig(
                Quality.HIGH,
                32,
                500L,
                500L,
                // 晚期反射的湿比上限，实际增益随多次反射后剩余能量变化。
                0.82f,
                // 1.0 左右即可；过高会把多路叠加直接砸进限幅 →「加音箱反而闷」
                1.05f,
                false,
                true,
                17f,
                34f,
                120f,
                3000f,
                40f,
                Math.min(8, Runtime.getRuntime().availableProcessors()), naturalTuning);
    }

    private static SoundfieldConfig load() {
        try {
            Path path = FabricLoader.getInstance().getConfigDir().resolve("miningqwq").resolve("soundfield.json");
            if (!Files.isRegularFile(path)) {
                SoundfieldConfig def = defaults();
                tryWrite(path, def);
                return def;
            }
            String text = Files.readString(path, StandardCharsets.UTF_8);
            return parseLooseJson(text);
        } catch (Exception e) {
            LOGGER.error("[SoundfieldConfig] load failed, using defaults: " + e.getClass().getSimpleName());
            return defaults();
        }
    }

    private static void tryWrite(Path path, SoundfieldConfig c) {
        try {
            Files.createDirectories(path.getParent());
            Files.writeString(path, c.toJson(), StandardCharsets.UTF_8);
        } catch (IOException ignored) {
        }
    }

    private String toJson() {
        return "{\n"
                + "  \"naturalTuning\": " + naturalTuning + ",\n"
                + "  \"quality\": \"" + quality.name() + "\",\n"
                + "  \"maxRadiators\": " + maxRadiators + ",\n"
                + "  \"envUpdateIntervalMs\": " + envUpdateIntervalMs + ",\n"
                + "  \"sourceCacheTtlMs\": " + sourceCacheTtlMs + ",\n"
                + "  \"wetMixCap\": " + wetMixCap + ",\n"
                + "  \"masterGain\": " + masterGain + ",\n"
                + "  \"autoTimeAlign\": " + autoTimeAlign + ",\n"
                + "  \"pathTraceEnabled\": " + pathTraceEnabled + ",\n"
                + "  \"earlyJourneyMax\": " + earlyJourneyMax + ",\n"
                + "  \"lateJourneyMax\": " + lateJourneyMax + ",\n"
                + "  \"subCrossoverHz\": " + subCrossoverHz + ",\n"
                + "  \"tweeterHighpassHz\": " + tweeterHighpassHz + ",\n"
                + "  \"paramSmoothTauMs\": " + paramSmoothTauMs + ",\n"
                + "  \"rayThreadPoolSize\": " + rayThreadPoolSize + "\n"
                + "}\n";
    }

    /** Minimal tolerant parser (no external JSON lib dependency). */
    private static SoundfieldConfig parseLooseJson(String text) {
        SoundfieldConfig d = defaults();
        return new SoundfieldConfig(
                Quality.parse(readString(text, "quality", d.quality.name())),
                (int) readNumber(text, "maxRadiators", d.maxRadiators),
                (long) readNumber(text, "envUpdateIntervalMs", d.envUpdateIntervalMs),
                (long) readNumber(text, "sourceCacheTtlMs", d.sourceCacheTtlMs),
                (float) readNumber(text, "wetMixCap", d.wetMixCap),
                (float) readNumber(text, "masterGain", d.masterGain),
                readBool(text, "autoTimeAlign", d.autoTimeAlign),
                readBool(text, "pathTraceEnabled", d.pathTraceEnabled),
                (float) readNumber(text, "earlyJourneyMax", d.earlyJourneyMax),
                (float) readNumber(text, "lateJourneyMax", d.lateJourneyMax),
                (float) readNumber(text, "subCrossoverHz", d.subCrossoverHz),
                (float) readNumber(text, "tweeterHighpassHz", d.tweeterHighpassHz),
                (float) readNumber(text, "paramSmoothTauMs", d.paramSmoothTauMs),
                (int) readNumber(text, "rayThreadPoolSize", d.rayThreadPoolSize),
                readBool(text, "naturalTuning", d.naturalTuning));
    }

    private static String readString(String json, String key, String def) {
        String pat = "\"" + key + "\"";
        int i = json.indexOf(pat);
        if (i < 0) {
            return def;
        }
        int colon = json.indexOf(':', i + pat.length());
        if (colon < 0) {
            return def;
        }
        int q1 = json.indexOf('"', colon + 1);
        if (q1 < 0) {
            return def;
        }
        int q2 = json.indexOf('"', q1 + 1);
        if (q2 < 0) {
            return def;
        }
        return json.substring(q1 + 1, q2);
    }

    private static double readNumber(String json, String key, double def) {
        String pat = "\"" + key + "\"";
        int i = json.indexOf(pat);
        if (i < 0) {
            return def;
        }
        int colon = json.indexOf(':', i + pat.length());
        if (colon < 0) {
            return def;
        }
        int j = colon + 1;
        while (j < json.length() && Character.isWhitespace(json.charAt(j))) {
            j++;
        }
        int k = j;
        while (k < json.length()) {
            char c = json.charAt(k);
            if ((c >= '0' && c <= '9') || c == '.' || c == '-' || c == '+' || c == 'e' || c == 'E') {
                k++;
            } else {
                break;
            }
        }
        if (k == j) {
            return def;
        }
        try {
            return Double.parseDouble(json.substring(j, k));
        } catch (NumberFormatException e) {
            return def;
        }
    }

    private static boolean readBool(String json, String key, boolean def) {
        String pat = "\"" + key + "\"";
        int i = json.indexOf(pat);
        if (i < 0) {
            return def;
        }
        int colon = json.indexOf(':', i + pat.length());
        if (colon < 0) {
            return def;
        }
        String rest = json.substring(colon + 1).trim().toLowerCase(Locale.ROOT);
        if (rest.startsWith("true")) {
            return true;
        }
        if (rest.startsWith("false")) {
            return false;
        }
        return def;
    }

    private static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    private static long clamp(long v, long lo, long hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    private static float clamp(float v, float lo, float hi) {
        return Math.max(lo, Math.min(hi, v));
    }
}
