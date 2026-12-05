package com.example.client;

import org.junit.Test;

import java.util.List;

import static org.junit.Assert.*;

public class AlbumArtCachePolicyTest {
    @Test
    public void acceptsOnlyHttpImagesWithBoundedPayloads() {
        assertTrue(AlbumArtCachePolicy.isAllowedUrl("https://p1.music.126.net/a.jpg"));
        assertTrue(AlbumArtCachePolicy.isAllowedUrl("http://example.test/cover.png"));
        assertFalse(AlbumArtCachePolicy.isAllowedUrl("file:///tmp/a.png"));
        assertFalse(AlbumArtCachePolicy.isAllowedUrl("data:image/png;base64,abc"));
        assertTrue(AlbumArtCachePolicy.isAllowedPayload(AlbumArtCachePolicy.MAX_BYTES));
        assertFalse(AlbumArtCachePolicy.isAllowedPayload(AlbumArtCachePolicy.MAX_BYTES + 1));
    }

    @Test
    public void lruEvictionReturnsOldestKeys() {
        assertEquals(List.of("a", "b"), AlbumArtCachePolicy.keysToEvict(List.of("a", "b", "c", "d"), 2));
        assertEquals(List.of(), AlbumArtCachePolicy.keysToEvict(List.of("a"), 2));
    }

    @Test
    public void requestsSmallNeteaseArtworkOverHttps() {
        assertEquals(
                "https://p4.music.126.net/cover.jpg?param=128y128",
                AlbumArtCachePolicy.requestUrl("http://p4.music.126.net/cover.jpg"));
        assertEquals(
                "https://example.test/cover.jpg",
                AlbumArtCachePolicy.requestUrl("https://example.test/cover.jpg"));
    }
}
