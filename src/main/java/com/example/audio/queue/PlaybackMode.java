package com.example.audio.queue;

/** User-visible playback traversal modes. */
public enum PlaybackMode {
    SEQUENTIAL,
    REPEAT_ALL,
    REPEAT_ONE,
    SHUFFLE;

    public static PlaybackMode fromString(String value, PlaybackMode fallback) {
        if (value != null) {
            try {
                return valueOf(value.trim().toUpperCase(java.util.Locale.ROOT));
            } catch (IllegalArgumentException ignored) {
            }
        }
        return fallback != null ? fallback : REPEAT_ALL;
    }
}
