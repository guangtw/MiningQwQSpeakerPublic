package com.example.client;

import com.example.util.MediaDiagnostics;
import com.example.util.SafeUrlPolicy;
import com.example.MiningQwQMod;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.texture.NativeImage;
import net.minecraft.client.texture.NativeImageBackedTexture;
import net.minecraft.util.Identifier;

import java.io.ByteArrayInputStream;
import java.io.IOException;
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

    private volatile long session;
    private final AlbumArtDownloader downloader = new AlbumArtDownloader(
            MAX_CONCURRENT_DOWNLOADS, MAX_DOWNLOAD_ATTEMPTS, "miningqwq-album-art");
    private final LinkedHashMap<String, CachedTexture> textures = new LinkedHashMap<>(16, 0.75f, true);
    private final Set<String> loading = new HashSet<>();
    private final Map<String, Long> failures = new LinkedHashMap<>();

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
        long ticket = session;
        if (loading.size() >= 48 || !loading.add(key)) {
            return null;
        }
        downloader.submit(() -> download(key),
                bytes -> decodeOnClient(key, bytes, ticket),
                error -> {
                    recordFailure(key, ticket);
                    MiningQwQMod.LOGGER.debug("Album art download failed after retry ({})", MediaDiagnostics.failure(error));
                });
        return null;
    }

    private byte[] download(String key) throws IOException {
        var connection = SafeUrlPolicy.get(key, null);
        try {
            byte[] bytes = SafeUrlPolicy.read(connection.getInputStream(), AlbumArtCachePolicy.MAX_BYTES);
            AlbumArtCachePolicy.validateImage(bytes);
            return bytes;
        } finally {
            connection.disconnect();
        }
    }

    public synchronized void clear() {
        session++;
        var manager = MinecraftClient.getInstance().getTextureManager();
        for (var entry : textures.values()) manager.destroyTexture(entry.id());
        textures.clear();
        loading.clear();
        failures.clear();
    }

    private void decodeOnClient(String key, byte[] bytes, long ticket) {
        MinecraftClient client = MinecraftClient.getInstance();
        client.execute(() -> {
            if (ticket != session) return;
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
                        "album_art/" + SafeUrlPolicy.digest(key).substring(0, 16));
                client.getTextureManager().registerTexture(id, texture);
                synchronized (this) {
                    loading.remove(key);
                    failures.remove(key);
                    textures.put(key, new CachedTexture(id, texture, width, height));
                    evictOverflow(client);
                }
            } catch (Throwable exception) {
                if (image != null) {
                    image.close();
                }
                recordFailure(key, ticket);
                MiningQwQMod.LOGGER.debug("Album art unavailable ({})", MediaDiagnostics.failure(exception));
            }
        });
    }

    private synchronized void recordFailure(String key, long ticket) {
        if (ticket != session) return;
        if (failures.size() >= 256) failures.remove(failures.keySet().iterator().next());
        loading.remove(key);
        failures.put(key, System.currentTimeMillis());
    }

    private void evictOverflow(MinecraftClient client) {
        Iterator<Map.Entry<String, CachedTexture>> iterator = textures.entrySet().iterator();
        while (textures.size() > MAX_TEXTURES && iterator.hasNext()) {
            CachedTexture removed = iterator.next().getValue();
            iterator.remove();
            client.getTextureManager().destroyTexture(removed.id());
        }
    }

    public record CachedTexture(Identifier id, NativeImageBackedTexture texture, int width, int height) {
    }
}
