package com.example.audio.soundfield;

import java.util.concurrent.TimeUnit;

/** Coalesces game ticks and audio submissions. Never hold this lock while probing the world. */
final class PropagationCadence {
    private boolean reserved, dirty = true;
    private long started;

    synchronized void invalidate() { dirty = true; }

    synchronized boolean reserve(boolean force, long now, long intervalMs) {
        if (force) dirty = true;
        if (reserved || (!dirty && now - started < TimeUnit.MILLISECONDS.toNanos(intervalMs))) return false;
        reserved = true;
        return true;
    }

    // The world and listener are sampled at execution, not when the request
    // joined the client queue. A long wait must not cause a catch-up trace.
    synchronized void begin(long now) {
        started = now;
        dirty = false;
    }

    synchronized void release() { reserved = false; }
}
