package com.example.audio;

/**
 * 音箱声道模式：
 * - BOTH: 使用原始左右声道
 * - LEFT: 仅使用左声道内容
 * - RIGHT: 仅使用右声道内容
 */
public enum SpeakerChannelMode {
    BOTH("全"),
    LEFT("左"),
    RIGHT("右");

    private final String displayName;

    SpeakerChannelMode(String displayName) {
        this.displayName = displayName;
    }

    public String getDisplayName() {
        return displayName;
    }

    public static SpeakerChannelMode fromString(String value) {
        if (value == null || value.isBlank()) {
            return BOTH;
        }

        try {
            return valueOf(value);
        } catch (IllegalArgumentException ignored) {
            return BOTH;
        }
    }
}
