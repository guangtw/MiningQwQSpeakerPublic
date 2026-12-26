package com.example.stagelink;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;

/** Bridges long render gaps during video startup. The client owns start/stop.
 * The worker can only post coalesced requests to JCEF's lifecycle executor. */
final class ScreeningPump {
    static final long PERIOD_NS = 1_000_000_000L / 60;
    static final long WINDOW_NS = 8_000_000_000L;
    private volatile long lastRender;
    private Future<?> task;

    static boolean due(long start, long now, long lastFrame) {
        return now-start < WINDOW_NS && (lastFrame==0 || now-lastFrame >= PERIOD_NS);
    }

    void rendered() { lastRender = System.nanoTime(); }

    void start(ExecutorService executor, Runnable request) {
        stop();
        long start = System.nanoTime();
        task = executor.submit(() -> {
            try {
                // Rinku asks for work from GameRenderer already. A fast game needs
                // no other requests. Never catch up with a burst after a stall.
                while (!Thread.currentThread().isInterrupted()) {
                    long now = System.nanoTime();
                    if (now-start >= WINDOW_NS) return;
                    if (due(start,now,lastRender)) request.run();
                    TimeUnit.NANOSECONDS.sleep(PERIOD_NS);
                }
            } catch (InterruptedException cancelled) {
                Thread.currentThread().interrupt();
            } catch (RejectedExecutionException shutdown) {
                // The native application stopped before the world finished closing.
            }
        });
    }

    void stop() {
        if (task!=null) task.cancel(true);
        task=null;
    }
}
