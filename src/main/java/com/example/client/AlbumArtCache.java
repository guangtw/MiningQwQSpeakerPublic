package com.example.client;

import com.example.MiningQwQMod;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.texture.NativeImage;
import net.minecraft.client.texture.NativeImageBackedTexture;
import net.minecraft.util.Identifier;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/** Small asynchronous LRU texture cache for song and playlist artwork. */
public final class AlbumArtCache {
    private static final AlbumArtCache INSTANCE = new AlbumArtCache();
    private static final int MAX_TEXTURES = 48;
    private static final int MAX_CONCURRENT_DOWNLOADS = 3;
    private static final int MAX_DOWNLOAD_ATTEMPTS = 2;
    private static final long FAILURE_TTL_MS = 10_000L;

    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();
    private final AlbumArtDownloader downloader = new AlbumArtDownloader(
            MAX_CONCURRENT_DOWNLOADS, MAX_DOWNLOAD_ATTEMPTS, "miningqwq-album-art");
    private final LinkedHashMap<String, CachedTexture> textures = new LinkedHashMap<>(16, 0.75f, true);
    private final Set<String> loading = new HashSet<>();
    private final Map<String, Long> failures = new HashMap<>();

    private AlbumArtCache() {
    }

    public static AlbumArtCache getInstance() {
        return INSTANCE;
    }

    /** Returns a ready texture, or starts a bounded background load and returns null. */
    public synchronized CachedTexture getOrLoad(String url) {
        if (!AlbumArtCachePolicy.isAllowedUrl(url)) {
            return null;
        }
        String key = AlbumArtCachePolicy.requestUrl(url);
        CachedTexture ready = textures.get(key);
        if (ready != null) {
            return ready;
        }
        Long failedAt = failures.get(key);
        if (failedAt != null && System.currentTimeMillis() - failedAt < FAILURE_TTL_MS) {
            return null;
        }
        if (!loading.add(key)) {
            return null;
        }
        downloader.submit(() -> download(key),
                bytes -> decodeOnClient(key, bytes),
                error -> {
                    recordFailure(key);
                    MiningQwQMod.LOGGER.debug("Album art download failed after retry: {}", key, error);
                });
        return null;
    }

    private byte[] download(String key) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(URI.create(key))
                .timeout(Duration.ofSeconds(6))
                .header("Accept", "image/avif,image/webp,image/png,image/jpeg,*/*;q=0.5")
                .header("User-Agent", "MiningQwQMusic/1.0")
                .GET()
                .build();
        HttpResponse<byte[]> response = httpClient.send(request, HttpResponse.BodyHandlers.ofByteArray());
        int size = response.body() != null ? response.body().length : 0;
        if (response.statusCode() / 100 != 2 || !AlbumArtCachePolicy.isAllowedPayload(size)) {
            throw new IOException("Unexpected album art response: HTTP " + response.statusCode() + ", bytes=" + size);
        }
        return response.body();
    }

    private void decodeOnClient(String key, byte[] bytes) {
        MinecraftClient client = MinecraftClient.getInstance();
        client.execute(() -> {
            NativeImage image = null;
            try (ByteArrayInputStream input = new ByteArrayInputStream(bytes)) {
                image = NativeImage.read(input);
                if (image.getWidth() <= 0 || image.getHeight() <= 0
                        || image.getWidth() > AlbumArtCachePolicy.MAX_DIMENSION
                        || image.getHeight() > AlbumArtCachePolicy.MAX_DIMENSION) {
                    throw new IllegalArgumentException("Invalid album art dimensions");
                }
                int width = image.getWidth();
                int height = image.getHeight();
                NativeImageBackedTexture texture = new NativeImageBackedTexture(image);
                image = null;
                texture.setFilter(true, false);
                Identifier id = Identifier.of(MiningQwQMod.MOD_ID,
                        "album_art/" + Integer.toUnsignedString(key.hashCode(), 16));
                client.getTextureManager().registerTexture(id, texture);
                synchronized (this) {
                    loading.remove(key);
                    failures.remove(key);
                    textures.put(key, new CachedTexture(id, texture, width, height));
                    evictOverflow(client);
                }
            } catch (Exception exception) {
                if (image != null) {
                    image.close();
                }
                recordFailure(key);
                MiningQwQMod.LOGGER.debug("Album art unavailable: {}", key, exception);
            }
        });
    }

    private synchronized void recordFailure(String key) {
        loading.remove(key);
        failures.put(key, System.currentTimeMillis());
    }

    private void evictOverflow(MinecraftClient client) {
        Iterator<Map.Entry<String, CachedTexture>> iterator = textures.entrySet().iterator();
        while (textures.size() > MAX_TEXTURES && iterator.hasNext()) {
            CachedTexture removed = iterator.next().getValue();
            iterator.remove();
            client.getTextureManager().destroyTexture(removed.id());
            removed.texture().close();
        }
    }

    public record CachedTexture(Identifier id, NativeImageBackedTexture texture, int width, int height) {
    }
}
