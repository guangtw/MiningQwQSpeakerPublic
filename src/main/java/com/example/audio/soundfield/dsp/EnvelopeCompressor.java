package com.example.audio.soundfield.dsp;

/**
 * 简易峰值包络压缩：把“猛冲”压成可控力度，避免硬削波爆破音。
 * 仅用于超低通道，attack 慢、release 中等 → 拳拳到肉而非炸裂。
 */
public final class EnvelopeCompressor {
    private float envelope;
    private float attackCoeff;
    private float releaseCoeff;
    private float threshold;
    private float ratio;
    private float makeup;
    private float sampleRate = 48000f;

    public void configure(float sampleRate, float threshold, float ratio, float attackMs, float releaseMs, float makeupDb) {
        this.sampleRate = Math.max(8000f, sampleRate);
        this.threshold = Math.max(0.05f, Math.min(0.95f, threshold));
        this.ratio = Math.max(1f, Math.min(12f, ratio));
        float atk = Math.max(0.5f, attackMs) * 0.001f;
        float rel = Math.max(5f, releaseMs) * 0.001f;
        this.attackCoeff = (float) Math.exp(-1.0 / (this.sampleRate * atk));
        this.releaseCoeff = (float) Math.exp(-1.0 / (this.sampleRate * rel));
        this.makeup = (float) Math.pow(10.0, makeupDb / 20.0);
    }

    public float process(float x) {
        if (!Float.isFinite(x)) {
            return 0f;
        }
        float abs = Math.abs(x);
        if (abs > envelope) {
            envelope = abs + (envelope - abs) * attackCoeff;
        } else {
            envelope = abs + (envelope - abs) * releaseCoeff;
        }
        float gain = 1f;
        if (envelope > threshold) {
            // soft knee-ish: over-threshold compressed
            float over = envelope / threshold;
            // output level factor: (over)^(1/ratio - 1) relative to linear
            float compressed = (float) Math.pow(over, 1.0 / ratio);
            gain = (compressed * threshold) / Math.max(1e-6f, envelope);
        }
        float y = x * gain * makeup;
        return Float.isFinite(y) ? y : 0f;
    }

    public void reset() {
        envelope = 0f;
    }
}
