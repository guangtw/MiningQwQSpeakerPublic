package com.example.audio;

/**
 * Map the server's cue and programme origin using one clock estimate. The lead
 * before a cue is available for decoding and assembling speakers. Adding another
 * local lead to the cue would skip that much music, including on a cached hit.
 */
record ConcertStart(long cueMs, long originMs) {
    static ConcertStart fromServer(long cue, long origin, long sent, long received,
                                   int estimatedOneWayMs, Long measuredOffset) {
        long arrival = Math.max(0L, received - Math.clamp(estimatedOneWayMs, 0, 400));
        long offset = measuredOffset != null ? measuredOffset : sent > 0 ? arrival - sent : 0L;
        long localCue = map(cue, offset, received);
        return new ConcertStart(localCue, map(origin, offset, localCue));
    }

    private static long map(long stamp, long offset, long fallback) {
        if (stamp <= 0) return fallback;
        try {
            long mapped = Math.addExact(stamp, offset);
            return mapped > 0 ? mapped : fallback;
        } catch (ArithmeticException invalid) {
            return fallback;
        }
    }

    long contentMs() {
        return Math.max(0L, cueMs - originMs);
    }
}
