package com.example.screen;

import java.util.Locale;

/**
 * 屏幕的使用场景模式。
 *
 * CINEMA：电影院巨幕，只看不碰，服务端拒绝转发任何输入事件。
 * CONCERT：演唱会舞台背景，允许点击、滚轮、键盘接管等全套交互。
 */
public enum ScreenDisplayMode {
    CINEMA("电影院巨幕"),
    CONCERT("演唱会舞台");

    private final String label;

    ScreenDisplayMode(String label) {
        this.label = label;
    }

    public String getLabel() {
        return label;
    }

    public boolean allowsInteraction() {
        return this == CONCERT;
    }

    public static ScreenDisplayMode fromString(String raw) {
        if (raw == null || raw.isBlank()) {
            // 巨幕默认只看不点
            return CINEMA;
        }

        String normalized = raw.trim().toUpperCase(Locale.ROOT);
        for (ScreenDisplayMode value : values()) {
            if (value.name().equals(normalized)) {
                return value;
            }
        }

        return CINEMA;
    }
}
