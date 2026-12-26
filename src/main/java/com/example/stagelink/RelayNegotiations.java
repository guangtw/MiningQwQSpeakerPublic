package com.example.stagelink;

import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

/** Never block a game tick on a WHIP/WHEP exchange. Seats may ask for sound
 * and picture in the same tick, including the host's own monitor. */
final class RelayNegotiations {
    static final int ACTIVE = 48;
    private final Semaphore admitted;
    private final Semaphore active;
    private final long timeoutNs;
    private final Executor io;

    RelayNegotiations(int audience, Executor io) {
        this(ACTIVE, Math.max(ACTIVE, 1+2*(audience+1)), 900_000_000L, io);
    }

    RelayNegotiations(int parallel, int limit, long timeoutNs, Executor io) {
        this.io = io;
        active = new Semaphore(parallel,true);
        admitted = new Semaphore(limit);
        this.timeoutNs = timeoutNs;
    }

    boolean submit(BooleanSupplier cancelled, Runnable exchange, Runnable timeout) {
        if (!admitted.tryAcquire()) return false;
        long start=System.nanoTime();
        try {
            io.execute(() -> {
                boolean acquired=false;
                try {
                    if (cancelled.getAsBoolean()) return;
                    long remaining=timeoutNs-(System.nanoTime()-start);
                    if (remaining>0) acquired=active.tryAcquire(remaining,TimeUnit.NANOSECONDS);
                    if (!cancelled.getAsBoolean()) {
                        if (acquired) exchange.run();
                        else timeout.run();
                    }
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    if (!cancelled.getAsBoolean()) timeout.run();
                } finally {
                    if (acquired) active.release();
                    admitted.release();
                }
            });
            return true;
        } catch (RejectedExecutionException stopped) {
            admitted.release();
            return false;
        }
    }
}
