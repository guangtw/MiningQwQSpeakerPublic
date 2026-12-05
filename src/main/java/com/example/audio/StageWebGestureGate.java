package com.example.audio;

import java.util.Objects;
import java.util.function.LongSupplier;

/** 只有近期真实网页输入才能授权舞台 CEF 音频抢占。 */
public final class StageWebGestureGate {

    private final LongSupplier clock;
    private final long windowMs;
    private long authorizedUntilMs = Long.MIN_VALUE;

    public StageWebGestureGate(LongSupplier clock, long windowMs) {
        this.clock = Objects.requireNonNull(clock, "clock");
        this.windowMs = Math.max(1L, windowMs);
    }

    public synchronized void recordGesture() {
        long now = clock.getAsLong();
        authorizedUntilMs = now > Long.MAX_VALUE - windowMs
                ? Long.MAX_VALUE
                : now + windowMs;
    }

    public synchronized boolean canStartStageAudio() {
        return clock.getAsLong() <= authorizedUntilMs;
    }

    public synchronized boolean consumeForStageStart() {
        if (!canStartStageAudio()) {
            return false;
        }
        authorizedUntilMs = Long.MIN_VALUE;
        return true;
    }

    public synchronized void clear() {
        authorizedUntilMs = Long.MIN_VALUE;
    }
}
