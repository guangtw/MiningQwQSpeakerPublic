package com.example.audio;

import org.junit.Test;

import java.io.File;
import java.io.IOException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class NeteaseMaterializationCoordinatorTest {

    @Test
    public void sameSongSharesOneMaterialization() throws Exception {
        ExecutorService executor = Executors.newFixedThreadPool(2);
        NeteaseMaterializationCoordinator coordinator =
                new NeteaseMaterializationCoordinator(executor);
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger calls = new AtomicInteger();
        File result = new File("song_209314.flac");
        try {
            CompletableFuture<File> first = coordinator.getOrStart("song:209314", () -> {
                calls.incrementAndGet();
                entered.countDown();
                assertTrue(release.await(1, TimeUnit.SECONDS));
                return result;
            });
            assertTrue(entered.await(1, TimeUnit.SECONDS));

            CompletableFuture<File> second = coordinator.getOrStart(
                    "song:209314", () -> {
                        throw new AssertionError("duplicate materialization");
                    });

            assertSame(first, second);
            release.countDown();
            assertEquals(result, second.get(1, TimeUnit.SECONDS));
            assertEquals(1, calls.get());
        } finally {
            release.countDown();
            executor.shutdownNow();
        }
    }

    @Test
    public void completionCallbackCanRetryBeforeWorkerReturns() throws Exception {
        var work = new java.util.ArrayDeque<Runnable>();
        var coordinator = new NeteaseMaterializationCoordinator(work::addLast);
        var failed = coordinator.getOrStart("song:1", () -> { throw new IOException("temporary"); });
        File recovered = new File("second.mp3");
        var retry = failed.handle((ignored, error) -> {
            assertTrue(error instanceof IOException);
            return coordinator.getOrStart(" song:1 ", () -> recovered);
        });
        work.removeFirst().run();
        var next = retry.get(1, TimeUnit.SECONDS);
        assertNotSame(failed, next);
        assertSame(next, coordinator.getOrStart("song:1", () -> {
            throw new AssertionError("old cleanup removed a new attempt");
        }));
        assertEquals(1, work.size());
        work.removeFirst().run();
        assertEquals(recovered, next.get(1, TimeUnit.SECONDS));
    }

    @Test
    public void completionCallbackCanRefreshAfterSuccess() throws Exception {
        var work = new java.util.ArrayDeque<Runnable>();
        var coordinator = new NeteaseMaterializationCoordinator(work::addLast);
        var first = coordinator.getOrStart("song:2", () -> new File("first.mp3"));
        var refreshed = first.thenCompose(done ->
                coordinator.getOrStart("song:2", () -> new File("fresh.mp3")));
        work.removeFirst().run();
        assertEquals(1, work.size());
        work.removeFirst().run();
        assertEquals(new File("fresh.mp3"), refreshed.get(1, TimeUnit.SECONDS));
    }

    @Test
    public void failedFutureIsRemovedSoLaterAttemptCanRecover() throws Exception {
        ExecutorService executor = Executors.newSingleThreadExecutor();
        NeteaseMaterializationCoordinator coordinator =
                new NeteaseMaterializationCoordinator(executor);
        AtomicInteger calls = new AtomicInteger();
        try {
            CompletableFuture<File> failed = coordinator.getOrStart("song:1", () -> {
                calls.incrementAndGet();
                throw new IOException("temporary failure");
            });
            try {
                failed.get(1, TimeUnit.SECONDS);
                fail("expected materialization failure");
            } catch (ExecutionException expected) {
                assertTrue(expected.getCause() instanceof IOException);
            }

            File recovered = new File("song_1.mp3");
            assertEquals(recovered, coordinator.getOrStart("song:1", () -> {
                calls.incrementAndGet();
                return recovered;
            }).get(1, TimeUnit.SECONDS));
            assertEquals(2, calls.get());
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    public void differentSongsUseIndependentTasks() {
        ExecutorService executor = Executors.newFixedThreadPool(2);
        NeteaseMaterializationCoordinator coordinator =
                new NeteaseMaterializationCoordinator(executor);
        CountDownLatch release = new CountDownLatch(1);
        try {
            CompletableFuture<File> first = coordinator.getOrStart("song:1", () -> {
                release.await(1, TimeUnit.SECONDS);
                return new File("song_1.mp3");
            });
            CompletableFuture<File> second = coordinator.getOrStart("song:2", () -> {
                release.await(1, TimeUnit.SECONDS);
                return new File("song_2.mp3");
            });

            assertNotSame(first, second);
        } finally {
            release.countDown();
            executor.shutdownNow();
        }
    }

    @Test
    public void boundedAwaitCancelsStalledWork() throws Exception {
        CompletableFuture<String> stalled = new CompletableFuture<>();

        try {
            NeteaseMaterializationCoordinator.await(stalled, 20L);
            fail("expected timeout");
        } catch (TimeoutException expected) {
            assertTrue(stalled.isCancelled());
        }
    }
}
