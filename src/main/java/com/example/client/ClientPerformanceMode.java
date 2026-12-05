package com.example.client;

import java.util.Locale;

/**
 * 本地客户端画质/帧时间取舍。只约束昂贵的世界探测与巨幕画布，绝不关闭声场 DSP。
 */
public enum ClientPerformanceMode {
    QUALITY("画质", Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE, 0L,
            1920, 1080, 64),
    BALANCED("平衡", 220, 5, 64, 650L,
            1920, 1080, 64),
    PERFORMANCE("性能", 160, 4, 56, 800L,
            1600, 900, 48),
    ULTRA("超级性能", 96, 3, 48, 1200L,
            1280, 720, 32);

    private final String displayName;
    private final int rayCap;
    private final int bounceCap;
    private final int distanceCap;
    private final long minimumUpdateIntervalMs;
    private final int browserWidth;
    private final int browserHeight;
    private final int webScreenRenderDistance;

    ClientPerformanceMode(String displayName, int rayCap, int bounceCap, int distanceCap,
            long minimumUpdateIntervalMs, int browserWidth, int browserHeight,
            int webScreenRenderDistance) {
        this.displayName = displayName;
        this.rayCap = rayCap;
        this.bounceCap = bounceCap;
        this.distanceCap = distanceCap;
        this.minimumUpdateIntervalMs = minimumUpdateIntervalMs;
        this.browserWidth = browserWidth;
        this.browserHeight = browserHeight;
        this.webScreenRenderDistance = webScreenRenderDistance;
    }

    public String displayName() {
        return displayName;
    }

    public ClientPerformanceMode next() {
        ClientPerformanceMode[] modes = values();
        return modes[(ordinal() + 1) % modes.length];
    }

    public int rayCount(int configured) {
        return Math.min(configured, rayCap);
    }

    public int maxBounce(int configured) {
        return Math.min(configured, bounceCap);
    }

    public int maxDistance(int configured) {
        return Math.min(configured, distanceCap);
    }

    public long environmentUpdateIntervalMs(long configured) {
        return Math.max(configured, minimumUpdateIntervalMs);
    }

    /** 均衡档不丢弃音箱，避免大型阵列出现声部缺失。 */
    public int maxRadiators(int configured) {
        return configured;
    }

    public int browserWidth() {
        return browserWidth;
    }

    public int browserHeight() {
        return browserHeight;
    }

    public int webScreenRenderDistance() {
        return webScreenRenderDistance;
    }

    public static ClientPerformanceMode parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return QUALITY;
        }
        try {
            return valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ignored) {
            return QUALITY;
        }
    }
}
