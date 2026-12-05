package com.example.audio.soundfield.dsp;

/** 短时、带阻尼的反馈延迟；用于把稀疏远墙返回扩散成有界的反射团。 */
final class DampedFeedbackDelay {
    /** Covers 45 ms at 192 kHz with room for interpolation. */
    private static final int CAPACITY = 1 << 14;

    private final FractionalDelay delay = new FractionalDelay(CAPACITY);
    private final OnePoleLowpass feedbackDamping = new OnePoleLowpass();
    private float feedback;
    private float lastDelayed;

    void configure(float sampleRate, float delayMs) {
        float sr = Math.max(8_000f, Math.min(192_000f, sampleRate));
        delay.setDelaySamples(sr * Math.max(0.005f, Math.min(0.045f, delayMs * 0.001f)));
        feedbackDamping.setCutoff(sr, 1_000f);
    }

    void setFeedback(float value) {
        feedback = Math.max(0f, Math.min(0.62f, Float.isFinite(value) ? value : 0f));
    }

    void setDampingCutoff(float sampleRate, float cutoffHz) {
        feedbackDamping.setCutoff(sampleRate, cutoffHz);
    }

    float process(float input) {
        float safeInput = Float.isFinite(input) ? input : 0f;
        float recirculated = feedbackDamping.process(lastDelayed) * feedback;
        lastDelayed = delay.process(safeInput + recirculated);
        return Float.isFinite(lastDelayed) ? lastDelayed : 0f;
    }

    void reset() {
        delay.clear();
        feedbackDamping.reset();
        lastDelayed = 0f;
    }
}
