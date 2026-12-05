package com.example.audio.soundfield.dsp;

/**
 * Linkwitz-Riley 24 dB/oct（两级 Butterworth 串联），相位对齐、幅度互补。
 */
public final class LinkwitzRileyCrossover {
    private float sampleRate = 44100f;
    private float cutoffHz = 120f;

    // LP cascade (2 biquads)
    private final Biquad lp1 = new Biquad();
    private final Biquad lp2 = new Biquad();
    // HP cascade
    private final Biquad hp1 = new Biquad();
    private final Biquad hp2 = new Biquad();

    public void configure(float sampleRate, float cutoffHz) {
        this.sampleRate = Math.max(8000f, sampleRate);
        this.cutoffHz = Math.max(20f, Math.min(sampleRate * 0.45f, cutoffHz));
        design();
    }

    private void design() {
        // Butterworth Q for LR4 = 1/sqrt(2) each stage at same fc
        float q = 0.70710678f;
        lp1.setLowpass(sampleRate, cutoffHz, q);
        lp2.setLowpass(sampleRate, cutoffHz, q);
        hp1.setHighpass(sampleRate, cutoffHz, q);
        hp2.setHighpass(sampleRate, cutoffHz, q);
    }

    public float low(float x) {
        return lp2.process(lp1.process(x));
    }

    public float high(float x) {
        return hp2.process(hp1.process(x));
    }

    public void reset() {
        lp1.reset();
        lp2.reset();
        hp1.reset();
        hp2.reset();
    }

    /** 简易 biquad（DF1）。 */
    public static final class Biquad {
        private float b0 = 1, b1 = 0, b2 = 0, a1 = 0, a2 = 0;
        private float z1, z2;

        public void setLowpass(float sr, float fc, float q) {
            float w0 = (float) (2.0 * Math.PI * fc / sr);
            float cos = (float) Math.cos(w0);
            float sin = (float) Math.sin(w0);
            float alpha = sin / (2f * q);
            float b0n = (1f - cos) * 0.5f;
            float b1n = 1f - cos;
            float b2n = (1f - cos) * 0.5f;
            float a0 = 1f + alpha;
            float a1n = -2f * cos;
            float a2n = 1f - alpha;
            b0 = b0n / a0;
            b1 = b1n / a0;
            b2 = b2n / a0;
            a1 = a1n / a0;
            a2 = a2n / a0;
        }

        public void setHighpass(float sr, float fc, float q) {
            float w0 = (float) (2.0 * Math.PI * fc / sr);
            float cos = (float) Math.cos(w0);
            float sin = (float) Math.sin(w0);
            float alpha = sin / (2f * q);
            float b0n = (1f + cos) * 0.5f;
            float b1n = -(1f + cos);
            float b2n = (1f + cos) * 0.5f;
            float a0 = 1f + alpha;
            float a1n = -2f * cos;
            float a2n = 1f - alpha;
            b0 = b0n / a0;
            b1 = b1n / a0;
            b2 = b2n / a0;
            a1 = a1n / a0;
            a2 = a2n / a0;
        }

        public void setPeaking(float sr, float f0, float q, float gainDb) {
            float A = (float) Math.pow(10.0, gainDb / 40.0);
            float w0 = (float) (2.0 * Math.PI * f0 / sr);
            float cos = (float) Math.cos(w0);
            float sin = (float) Math.sin(w0);
            float alpha = sin / (2f * Math.max(0.1f, q));
            float b0n = 1f + alpha * A;
            float b1n = -2f * cos;
            float b2n = 1f - alpha * A;
            float a0 = 1f + alpha / A;
            float a1n = -2f * cos;
            float a2n = 1f - alpha / A;
            b0 = b0n / a0;
            b1 = b1n / a0;
            b2 = b2n / a0;
            a1 = a1n / a0;
            a2 = a2n / a0;
        }

        public void setLowshelf(float sr, float f0, float q, float gainDb) {
            float A = (float) Math.pow(10.0, gainDb / 40.0);
            float w0 = (float) (2.0 * Math.PI * f0 / sr);
            float cos = (float) Math.cos(w0);
            float sin = (float) Math.sin(w0);
            float alpha = sin / (2f * Math.max(0.1f, q));
            float twoSqrtAAlpha = 2f * (float) Math.sqrt(A) * alpha;
            float b0n = A * ((A + 1) - (A - 1) * cos + twoSqrtAAlpha);
            float b1n = 2f * A * ((A - 1) - (A + 1) * cos);
            float b2n = A * ((A + 1) - (A - 1) * cos - twoSqrtAAlpha);
            float a0 = (A + 1) + (A - 1) * cos + twoSqrtAAlpha;
            float a1n = -2f * ((A - 1) + (A + 1) * cos);
            float a2n = (A + 1) + (A - 1) * cos - twoSqrtAAlpha;
            b0 = b0n / a0;
            b1 = b1n / a0;
            b2 = b2n / a0;
            a1 = a1n / a0;
            a2 = a2n / a0;
        }

        public void setHighshelf(float sr, float f0, float q, float gainDb) {
            float A = (float) Math.pow(10.0, gainDb / 40.0);
            float w0 = (float) (2.0 * Math.PI * f0 / sr);
            float cos = (float) Math.cos(w0);
            float sin = (float) Math.sin(w0);
            float alpha = sin / (2f * Math.max(0.1f, q));
            float twoSqrtAAlpha = 2f * (float) Math.sqrt(A) * alpha;
            float b0n = A * ((A + 1) + (A - 1) * cos + twoSqrtAAlpha);
            float b1n = -2f * A * ((A - 1) + (A + 1) * cos);
            float b2n = A * ((A + 1) + (A - 1) * cos - twoSqrtAAlpha);
            float a0 = (A + 1) - (A - 1) * cos + twoSqrtAAlpha;
            float a1n = 2f * ((A - 1) - (A + 1) * cos);
            float a2n = (A + 1) - (A - 1) * cos - twoSqrtAAlpha;
            b0 = b0n / a0;
            b1 = b1n / a0;
            b2 = b2n / a0;
            a1 = a1n / a0;
            a2 = a2n / a0;
        }

        public float process(float x) {
            if (!Float.isFinite(x)) {
                x = 0f;
            }
            // Subnormal IIR tails can occupy an entire device period after the music stops.
            if (x == 0f && Math.abs(z1) + Math.abs(z2) < 1e-24f) {
                reset();
                return 0f;
            }
            float y = b0 * x + z1;
            z1 = b1 * x - a1 * y + z2;
            z2 = b2 * x - a2 * y;
            if (!Float.isFinite(y)) {
                reset();
                return 0f;
            }
            return y;
        }

        public void reset() {
            z1 = z2 = 0f;
        }
    }
}
