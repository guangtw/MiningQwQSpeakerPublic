package com.example.data;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/** Stable network limits for both current submissions and legacy saved references. */
public final class CatalogFields {
    public static final int TEXT = 256, COVER = 2048, URL = 4096, SONGS = 4096, PLAYLISTS = 512;

    private CatalogFields() {}

    public static String text(String value, int limit) {
        String s = value == null ? "" : value.trim();
        if (s.length() <= limit) return s;
        return s.substring(0, Character.isHighSurrogate(s.charAt(limit - 1)) ? limit - 1 : limit);
    }

    public static String url(String value, int limit) {
        return value == null || value.length() > limit ? "" : value.trim();
    }

    public static String id(String value) {
        String s = value == null ? "" : value.trim();
        if (s.length() <= TEXT) return s;
        try {
            return "legacy-" + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }
}
