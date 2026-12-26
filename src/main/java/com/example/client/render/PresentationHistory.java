package com.example.client.render;

import java.util.Arrays;

/** One decision per rendered wall, shared by the GL and RenderPearl backends.
 * Only successful GPU copies own timestamps. No media clock is advanced here. */
final class PresentationHistory {
    static final int SLOTS = 18;
    static final int MIN_DELAY_MS = 35;
    static final int MAX_DELAY_MS = 220;
    private static final long STALE_NS = 500_000_000L;
    private final long[] timestamps = new long[SLOTS];
    private int next;
    private long lastCapture, nextCapture;

    static int capacity(int fps) {
        return Math.min(SLOTS, 2 + (fps * MAX_DELAY_MS + 999) / 1000);
    }

    void clear() {
        Arrays.fill(timestamps, 0L);
        next = 0;
        lastCapture = nextCapture = 0;
    }

    boolean due(long now) {
        if (lastCapture != 0 && now - lastCapture > STALE_NS) clear();
        return lastCapture == 0 || now - nextCapture >= 0;
    }

    int slot() { return next; }

    void copied(long now, int slots, int fps) {
        timestamps[next] = now;
        next = (next + 1) % slots;
        nextCapture = nextDeadline(lastCapture, nextCapture, now, 1_000_000_000L / fps);
        lastCapture = now;
    }

    int select(long now, int delayMs) {
        if (delayMs < MIN_DELAY_MS) return -1;
        return frameAtOrBefore(timestamps, now - Math.min(MAX_DELAY_MS, delayMs) * 1_000_000L);
    }

    // Avoid capturing every other frame with jitter around the media frame period.
    static long nextDeadline(long last, long deadline, long now, long period) {
        if (last == 0 || now - last > STALE_NS) return now + period;
        return now + Math.max(period - (now - deadline), period / 2);
    }

    static int frameAtOrBefore(long[] times, long target) {
        int oldest = -1, best = -1;
        for (int i = 0; i < times.length; i++) {
            long time = times[i];
            if (time == 0) continue;
            if (oldest < 0 || time - times[oldest] < 0) oldest = i;
            if (time - target <= 0 && (best < 0 || time - times[best] > 0)) best = i;
        }
        return best >= 0 ? best : oldest;
    }
}
