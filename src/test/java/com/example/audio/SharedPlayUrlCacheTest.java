package com.example.audio;

import org.junit.After;
import org.junit.Test;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

public class SharedPlayUrlCacheTest {

    @After
    public void clearCache() {
        SharedPlayUrlCache.clearForTests();
    }

    @Test
    public void expectedShareCompletesWaitingMaterialization() throws Exception {
        SharedPlayUrlCache.expect("3399839173");
        CompletableFuture<SharedPlayUrlCache.SharedUrl> waiting = CompletableFuture.supplyAsync(
                () -> SharedPlayUrlCache.awaitExpected("3399839173", 1_000L));

        SharedPlayUrlCache.accept(
                "3399839173", "https://m.music.126.net/song.mp3", "lossless", 999_000);

        assertEquals("https://m.music.126.net/song.mp3",
                waiting.get(2, TimeUnit.SECONDS).url());
    }

    @Test
    public void revocationReleasesPendingWaitersAndDropsTheRetainedCopy() {
        SharedPlayUrlCache.expect("1");
        SharedPlayUrlCache.forget("1");
        assertNull(SharedPlayUrlCache.awaitExpected("1",50));
        SharedPlayUrlCache.accept("1","https://m.music.126.net/a.mp3","standard",0);
        SharedPlayUrlCache.accept("2","https://m.music.126.net/b.mp3","standard",0);
        SharedPlayUrlCache.forget("1");
        assertNull(SharedPlayUrlCache.get("1"));
        assertEquals("https://m.music.126.net/b.mp3",SharedPlayUrlCache.get("2").url());
    }

    @Test
    public void noServerExpectationNeverWaits() {
        long started = System.nanoTime();
        SharedPlayUrlCache.SharedUrl result = SharedPlayUrlCache.awaitExpected("3399839173", 1_000L);
        long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);

        assertNull(result);
        org.junit.Assert.assertTrue("unexpected wait without server request: " + elapsedMs, elapsedMs < 200L);
    }
}
