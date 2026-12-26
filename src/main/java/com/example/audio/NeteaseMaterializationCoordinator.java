package com.example.audio;

import java.io.File;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** 同一歌曲共享一个取链/下载任务，避免暂停恢复并发写缓存。 */
public final class NeteaseMaterializationCoordinator {

    @FunctionalInterface
    public interface Attempt {
        File materialize() throws Exception;
    }

    private final ConcurrentHashMap<String, CompletableFuture<File>> inFlight = new ConcurrentHashMap<>();
    private final Executor executor;

    public NeteaseMaterializationCoordinator(Executor executor) {
        this.executor = Objects.requireNonNull(executor, "executor");
    }

    public CompletableFuture<File> getOrStart(String key, Attempt attempt) {
        String normalizedKey = Objects.requireNonNull(key, "key").trim();
        if (normalizedKey.isEmpty()) {
            throw new IllegalArgumentException("key must not be blank");
        }
        Objects.requireNonNull(attempt, "attempt");

        CompletableFuture<File> created = new CompletableFuture<>();
        CompletableFuture<File> existing = inFlight.putIfAbsent(normalizedKey, created);
        if (existing != null) {
            return existing;
        }

        try {
            executor.execute(() -> {
                File result;
                try {
                    result = attempt.materialize();
                } catch (Throwable error) {
                    // Completion can run a retry inline, or wake another waiter
                    // immediately. Both must see that this attempt has ended.
                    inFlight.remove(normalizedKey, created);
                    created.completeExceptionally(error);
                    return;
                }
                inFlight.remove(normalizedKey, created);
                created.complete(result);
            });
        } catch (Throwable schedulingError) {
            inFlight.remove(normalizedKey, created);
            created.completeExceptionally(schedulingError);
        }
        return created;
    }

    public static <T> T await(CompletableFuture<T> future, long timeoutMs) throws Exception {
        Objects.requireNonNull(future, "future");
        try {
            return future.get(Math.max(1L, timeoutMs), TimeUnit.MILLISECONDS);
        } catch (TimeoutException timeout) {
            future.cancel(true);
            throw timeout;
        } catch (InterruptedException interrupted) {
            future.cancel(true);
            Thread.currentThread().interrupt();
            throw interrupted;
        } catch (ExecutionException executionError) {
            Throwable cause = executionError.getCause();
            if (cause instanceof Exception exception) {
                throw exception;
            }
            if (cause instanceof Error error) {
                throw error;
            }
            throw executionError;
        }
    }
}
