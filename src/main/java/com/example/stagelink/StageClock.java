package com.example.stagelink;

import java.util.UUID;

/** Offset in local milliseconds minus server milliseconds. Use the least queued round trip. */
public final class StageClock {
    private long start, best = Long.MAX_VALUE;
    private volatile Long offset;
    private UUID nonce;

    public UUID ping(long now) {
        start = now;
        return nonce = UUID.randomUUID();
    }

    public void pong(UUID id, long server, long now) {
        if (!id.equals(nonce)) return;
        nonce = null;
        long rtt = now - start;
        if (rtt < 0 || rtt > 3000 || rtt >= best || server < 0) return;
        long estimate = start + rtt / 2 - server;
        if (estimate < -86_400_000L || estimate > 86_400_000L) return;
        best = rtt;
        offset = estimate;
    }

    public void resample() { best = Long.MAX_VALUE; }
    public Long offset() { return offset; }
}