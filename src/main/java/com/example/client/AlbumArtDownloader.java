package com.example.client;

import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/** Runs album-art downloads on a small daemon pool and retries transient failures. */
final class AlbumArtDownloader implements AutoCloseable {
    private final ExecutorService executor;
    private final int maximumAttempts;

    AlbumArtDownloader(int maximumConcurrency, int maximumAttempts, String threadName) {
        if (maximumConcurrency < 1 || maximumAttempts < 1) {
            throw new IllegalArgumentException("Album art download limits must be positive");
        }
        this.maximumAttempts = maximumAttempts;
        AtomicInteger sequence = new AtomicInteger();
        ThreadFactory threadFactory = task -> {
            Thread thread = new Thread(task, threadName + "-" + sequence.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        };
        this.executor = Executors.newFixedThreadPool(maximumConcurrency, threadFactory);
    }

    void submit(Callable<byte[]> download, Consumer<byte[]> success, Consumer<Throwable> failure) {
        Objects.requireNonNull(download, "download");
        Objects.requireNonNull(success, "success");
        Objects.requireNonNull(failure, "failure");
        executor.execute(() -> {
            Throwable lastFailure = null;
            for (int attempt = 0; attempt < maximumAttempts; attempt++) {
                byte[] bytes;
                try {
                    bytes = download.call();
                } catch (Throwable exception) {
                    if (exception instanceof Error) { failure.accept(exception); return; }
                    lastFailure = exception;
                    continue;
                }
                try { success.accept(bytes); } catch (Throwable error) { failure.accept(error); }
                return;
            }
            failure.accept(lastFailure != null ? lastFailure : new IllegalStateException("Album art download failed"));
        });
    }

    @Override
    public void close() {
        executor.shutdownNow();
    }
}
