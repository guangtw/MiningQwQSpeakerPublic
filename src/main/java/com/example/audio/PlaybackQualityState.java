package com.example.audio;

/**
 * 当前播放音质（客户端取链结果），供控制台 UI 展示。
 */
public final class PlaybackQualityState {
    private static volatile String level = "";
    private static volatile String display = "未知";

    private PlaybackQualityState() {
    }

    public static void setFromLevel(String levelRaw, int bitrate) {
        level = levelRaw != null ? levelRaw : "";
        String name = level.matches("(?i)sky|jymaster|hires|lossless|exhigh|standard|hi-res|flac|sq|hr|hq|normal")
                ? NeteaseAudioSourceConfig.qualityDisplayName(level) : "";
        if (name == null || name.isBlank() || name.equals(level)) {
            // 服务端对 web 会话常把高解析源按 lossless 档返回（24bit/48k 等），
            // 按码率识别真实品质，避免「24bit 高解析」被误显示为「无损」
            if (bitrate >= 1_500_000) {
                name = "高码率";
            } else if (bitrate >= 900_000) {
                name = "高码率";
            } else if (bitrate >= 300_000) {
                name = "极高";
            } else if (bitrate >= 100_000) {
                name = "标准";
            } else if (level != null && !level.isBlank()) {
                name = level;
            } else {
                name = "未知";
            }
        }
        display = name;
    }

    public static void clear() {
        level = "";
        display = "未知";
    }

    public static String getDisplay() {
        return display != null && !display.isBlank() ? display : "未知";
    }
}
