package com.example.audio.soundfield.dsp;

/** 一阶低通：遮挡闷音 / 空气吸收。 */
public final class OnePoleLowpass {
    private float a;
    private float z;

    public void setCutoff(float sampleRate, float cutoffHz) {
        float sr = Math.max(1f, sampleRate);
        float fc = Math.max(20f, Math.min(sr * 0.45f, cutoffHz));
        float x = (float) Math.exp(-2.0 * Math.PI * fc / sr);
        this.a = x;
    }

    public float process(float in) {
        if (!Float.isFinite(in)) {
            in = 0f;
        }
        z = in + a * (z - in);
        if (!Float.isFinite(z) || Math.abs(z) < 1e-24f) {
            z = 0f;
        }
        return z;
    }

    public void reset() {
        z = 0f;
    }
}
