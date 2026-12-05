package com.example.audio;

import java.util.Locale;

public enum AudioOutputMode {
    MUSIC("导入音乐"),
    SCREEN("屏幕音频");

    private final String label;

    AudioOutputMode(String label) {
        this.label = label;
    }

    public String getLabel() {
        return label;
    }

    public static AudioOutputMode fromString(String raw) {
        if (raw == null || raw.isBlank()) {
            return MUSIC;
        }

        String normalized = raw.trim().toUpperCase(Locale.ROOT);
        for (AudioOutputMode value : values()) {
            if (value.name().equals(normalized)) {
                return value;
            }
        }

        return MUSIC;
    }
}
