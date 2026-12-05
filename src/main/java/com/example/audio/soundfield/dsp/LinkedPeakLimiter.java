package com.example.audio.soundfield.dsp;

/**
 * 立体声联动峰值限幅：L/R 共用同一增益包络，避免独立限幅造成的偏压/抽气感。
 * 阈值以下完全透明；仅在叠峰时短暂压，release 短以减少「整轨变闷」。
 */
public final class LinkedPeakLimiter {
    private float env = 1f;
    private float attack;
    private float release;
    private float threshold;
    private float ceiling;

    public LinkedPeakLimiter() {
        configure(48000f, 0.92f, 0.995f, 0.3f, 60f);
    }

    public void configure(float sampleRate, float threshold, float ceiling, float attackMs, float releaseMs) {
        float sr = Math.max(8000f, sampleRate);
        this.threshold = Math.max(0.2f, Math.min(0.99f, threshold));
        this.ceiling = Math.max(this.threshold, Math.min(1f, ceiling));
        this.attack = (float) Math.exp(-1.0 / (sr * Math.max(0.00015, attackMs * 0.001)));
        this.release = (float) Math.exp(-1.0 / (sr * Math.max(0.005, releaseMs * 0.001)));
    }

    /**
     * @param outLR length ≥ 2；写入限幅后的 L/R
     */
    public void process(float left, float right, float[] outLR) {
        if (!Float.isFinite(left)) {
            left = 0f;
        }
        if (!Float.isFinite(right)) {
            right = 0f;
        }
        float peak = Math.max(Math.abs(left), Math.abs(right));
        float target = 1f;
        if (peak > threshold) {
            target = threshold / peak;
            float outPeak = peak * target;
            if (outPeak > ceiling) {
                target *= ceiling / outPeak;
            }
        }
        if (target < env) {
            env = target + (env - target) * attack;
        } else {
            env = target + (env - target) * release;
        }
        // 永不把增益压到接近 0（极端叠峰也保留可读性）
        float g = Math.max(0.25f, env);
        outLR[0] = left * g;
        outLR[1] = right * g;
    }

    public void reset() {
        env = 1f;
    }
}
