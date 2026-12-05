package com.example.audio.soundfield.render;

/**
 * 块级晚期声场存在感控制器。只补不足、不压已有尾声；最大 3 倍与 Channel 的
 * reverb enhance 一致。250 ms 上升 / 1000 ms 回落取自 Steam Audio hybrid reverb
 * 默认 1 s transition 与 25% overlap 的时间尺度。
 */
public final class RoomFieldPresenceController {
    private static final float MAX_MAKEUP = RoomFieldModel.CHANNEL_REVERB_ENHANCE;
    private static final float RISE_MS = 250f;
    private static final float RELEASE_MS = 1000f;
    private static final float LEVEL_WINDOW_MS = 1000f;
    private float gain = 1f;
    private float directLevel;
    private float lateRoomLevel;

    public float update(
            float directRms,
            float lateRoomRms,
            float targetRatio,
            int frames,
            float sampleRate) {
        float sr = Float.isFinite(sampleRate) && sampleRate > 0f ? sampleRate : 48_000f;
        int safeFrames = Math.max(1, frames);
        float levelAlpha = 1f - (float) Math.exp(
                -safeFrames / (sr * LEVEL_WINDOW_MS * 0.001f));
        directLevel = smoothLevel(directLevel, directRms, levelAlpha);
        lateRoomLevel = smoothLevel(lateRoomLevel, lateRoomRms, levelAlpha);

        float desired = 1f;
        if (directLevel > 1e-5f
                && lateRoomLevel > 1e-7f
                && Float.isFinite(targetRatio) && targetRatio > 0f) {
            desired = targetRatio * directLevel / lateRoomLevel;
            desired = Math.max(1f, Math.min(MAX_MAKEUP, desired));
        }

        float tauMs = desired > gain ? RISE_MS : RELEASE_MS;
        float alpha = 1f - (float) Math.exp(-safeFrames / (sr * tauMs * 0.001f));
        gain += (desired - gain) * alpha;
        if (!Float.isFinite(gain)) {
            gain = 1f;
        }
        return Math.max(1f, Math.min(MAX_MAKEUP, gain));
    }

    public void reset() {
        gain = 1f;
        directLevel = 0f;
        lateRoomLevel = 0f;
    }

    public float gain() {
        return gain;
    }

    private static float smoothLevel(float previous, float measured, float alpha) {
        float value = Float.isFinite(measured) && measured > 0f ? measured : 0f;
        if (previous <= 0f) {
            return value;
        }
        return previous + (value - previous) * alpha;
    }
}
