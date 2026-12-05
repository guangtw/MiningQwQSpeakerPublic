package com.example.util;

import java.util.concurrent.atomic.AtomicLong;

/**
 * Small generation token used to invalidate asynchronous work after a lifecycle or request change.
 */
public final class GenerationGate {
    private final AtomicLong generation = new AtomicLong();

    public long capture() {
        return generation.get();
    }

    public long advance() {
        return generation.incrementAndGet();
    }

    public boolean isCurrent(long token) {
        return generation.get() == token;
    }
}
