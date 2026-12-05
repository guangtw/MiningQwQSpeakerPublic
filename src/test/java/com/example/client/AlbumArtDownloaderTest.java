package com.example.client;

import org.junit.Test;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class AlbumArtDownloaderTest {
    @Test
    public void limitsConcurrentDownloads() throws Exception {
        try (AlbumArtDownloader downloader = new AlbumArtDownloader(3, 1, "album-art-test")) {
            AtomicInteger running = new AtomicInteger();
            AtomicInteger maximum = new AtomicInteger();
            AtomicInteger startedCount = new AtomicInteger();
            CountDownLatch firstThreeStarted = new CountDownLatch(3);
            CountDownLatch fourthStarted = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            CountDownLatch completed = new CountDownLatch(6);

            for (int i = 0; i < 6; i++) {
                downloader.submit(() -> {
                    int active = running.incrementAndGet();
                    maximum.accumulateAndGet(active, Math::max);
                    if (startedCount.incrementAndGet() <= 3) {
                        firstThreeStarted.countDown();
                    } else {
                        fourthStarted.countDown();
                    }
                    try {
                        assertTrue(release.await(2, TimeUnit.SECONDS));
                        return new byte[]{1};
                    } finally {
                        running.decrementAndGet();
                    }
                }, ignored -> completed.countDown(), ignored -> completed.countDown());
            }

            assertTrue(firstThreeStarted.await(1, TimeUnit.SECONDS));
            assertFalse(fourthStarted.await(150, TimeUnit.MILLISECONDS));
            assertEquals(3, maximum.get());
            release.countDown();
            assertTrue(completed.await(2, TimeUnit.SECONDS));
        }
    }

    @Test
    public void retriesOneTransientFailure() throws Exception {
        try (AlbumArtDownloader downloader = new AlbumArtDownloader(1, 2, "album-art-retry-test")) {
            AtomicInteger attempts = new AtomicInteger();
            CountDownLatch completed = new CountDownLatch(1);

            downloader.submit(() -> {
                if (attempts.incrementAndGet() == 1) {
                    throw new IllegalStateException("temporary failure");
                }
                return new byte[]{7};
            }, bytes -> completed.countDown(), ignored -> completed.countDown());

            assertTrue(completed.await(Duration.ofSeconds(1).toMillis(), TimeUnit.MILLISECONDS));
            assertEquals(2, attempts.get());
        }
    }
}
