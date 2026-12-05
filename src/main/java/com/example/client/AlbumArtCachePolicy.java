package com.example.client;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Testable bounds and eviction policy for remote album art. */
public final class AlbumArtCachePolicy {
    public static final int MAX_BYTES = 4 * 1024 * 1024;
    public static final int MAX_DIMENSION = 2048;

    private AlbumArtCachePolicy() {
    }

    public static boolean isAllowedUrl(String value) {
        if (value == null || value.isBlank() || value.length() > 2048) {
            return false;
        }
        try {
            URI uri = URI.create(value.trim());
            String scheme = uri.getScheme();
            return uri.getHost() != null && ("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme));
        } catch (IllegalArgumentException ignored) {
            return false;
        }
    }

    public static boolean isAllowedPayload(long size) {
        return size > 0 && size <= MAX_BYTES;
    }

    public static String requestUrl(String value) {
        if (!isAllowedUrl(value)) {
            return "";
        }
        String trimmed = value.trim();
        URI uri = URI.create(trimmed);
        String host = uri.getHost().toLowerCase(Locale.ROOT);
        if (!host.endsWith(".music.126.net")) {
            return trimmed;
        }
        String rawQuery = uri.getRawQuery();
        List<String> queryParts = new ArrayList<>();
        if (rawQuery != null && !rawQuery.isBlank()) {
            for (String part : rawQuery.split("&")) {
                if (!part.toLowerCase(Locale.ROOT).startsWith("param=")) {
                    queryParts.add(part);
                }
            }
        }
        queryParts.add("param=128y128");
        String authorityAndPath = uri.getRawAuthority() + (uri.getRawPath() != null ? uri.getRawPath() : "");
        return "https://" + authorityAndPath + "?" + String.join("&", queryParts);
    }

    public static List<String> keysToEvict(List<String> accessOrderedKeys, int maximum) {
        if (accessOrderedKeys == null || accessOrderedKeys.size() <= maximum) {
            return List.of();
        }
        return new ArrayList<>(accessOrderedKeys.subList(0, accessOrderedKeys.size() - Math.max(0, maximum)));
    }
}
