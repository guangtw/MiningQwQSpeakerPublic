package com.example.client;

import com.example.util.SafeUrlPolicy;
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
        return SafeUrlPolicy.external(value) != null;
    }

    static void validateImage(byte[] data) throws java.io.IOException {
        if (!isAllowedPayload(data.length)) throw new java.io.IOException("Artwork size");
        try (var stream = new javax.imageio.stream.MemoryCacheImageInputStream(new java.io.ByteArrayInputStream(data))) {
            var readers = javax.imageio.ImageIO.getImageReaders(stream);
            if (!readers.hasNext()) throw new java.io.IOException("Unknown image");
            var reader = readers.next();
            try {
                reader.setInput(stream, true, true);
                int w = reader.getWidth(0), h = reader.getHeight(0);
                if (w <= 0 || h <= 0 || w > MAX_DIMENSION || h > MAX_DIMENSION)
                    throw new java.io.IOException("Artwork dimensions");
            } finally {
                reader.dispose();
            }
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
