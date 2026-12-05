package com.example.client;

/**
 * 联机网页播放时钟：把导演端上报的 currentTime/paused 投影到接收时刻。
 */
public final class StagePlaybackClock {

    private StagePlaybackClock() {
    }

    public static double targetPositionSec(double reportedSec, long reportedAtMs, long nowMs, boolean playing) {
        double safe = Math.max(0.0, reportedSec);
        if (!playing || nowMs <= reportedAtMs) {
            return safe;
        }
        return safe + (nowMs - reportedAtMs) / 1000.0;
    }
}
