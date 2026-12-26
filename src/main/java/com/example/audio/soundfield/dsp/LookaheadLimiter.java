package com.example.audio.soundfield.dsp;

/**
 * 短前瞻峰值限幅（样本级）：专治大能量瞬态爆破，保留主体响度。
 * 不是音色 EQ，而是动态控制。
 */
public final class LookaheadLimiter {
    private final float[] buf;
    private final float[] right;
    private float currentGain = 1f;
    private final int n;
    private int w;
    private float env;
    private float attack;
    private float release;
    private float ceiling;
    private float threshold;

    public LookaheadLimiter(int lookaheadSamples) {
        this.n = Math.max(8, Math.min(256, lookaheadSamples));
        this.buf = new float[n];
        this.right = new float[n];
        configure(48000f, 0.85f, 0.98f, 0.5f, 80f);
    }

    public void configure(float sampleRate, float threshold, float ceiling, float attackMs, float releaseMs) {
        float sr = Math.max(8000f, sampleRate);
        this.threshold = Math.max(0.2f, Math.min(0.99f, threshold));
        this.ceiling = Math.max(this.threshold, Math.min(1f, ceiling));
        this.attack = (float) Math.exp(-1.0 / (sr * Math.max(0.0002, attackMs * 0.001)));
        this.release = (float) Math.exp(-1.0 / (sr * Math.max(0.01, releaseMs * 0.001)));
    }

    /** Read before writing. The outgoing frame is still part of the detector window. */
    public float process(float in) {
        float delayed = buf[w];
        return delayed * advance(in, 0f);
    }

    public void processStereo(float l, float r, float[] result) {
        float dl = buf[w], dr = right[w];
        float gain = advance(l, r);
        result[0] = dl * gain;
        result[1] = dr * gain;
    }

    private float advance(float l, float r) {
        float outgoing = Math.max(Math.abs(buf[w]), Math.abs(right[w]));
        buf[w] = Float.isFinite(l) ? l : 0f;
        right[w] = Float.isFinite(r) ? r : 0f;
        if (++w == n) w = 0;
        float peak = outgoing;
        for (int i = 0; i < n; i++) {
            peak = Math.max(peak, Math.max(Math.abs(buf[i]), Math.abs(right[i])));
        }
        float target = peak > threshold ? threshold / peak : 1f;
        currentGain = target + (currentGain - target) * (target < currentGain ? attack : release);
        if (outgoing * currentGain > ceiling) currentGain = ceiling / outgoing;
        return currentGain;
    }

    /** Reference path only. This original peak follower has no delay. */
    public float processLegacy(float in) {
        if (!Float.isFinite(in)) {
            in = 0f;
        }
        buf[w] = in;
        // peak in lookahead window
        float peak = 0f;
        for (int i = 0; i < n; i++) {
            float a = Math.abs(buf[i]);
            if (a > peak) {
                peak = a;
            }
        }
        float targetGain = 1f;
        if (peak > threshold) {
            targetGain = threshold / peak;
            // allow up to ceiling absolute
            float outPeak = peak * targetGain;
            if (outPeak > ceiling) {
                targetGain *= ceiling / outPeak;
            }
        }
        if (targetGain < env) {
            env = targetGain + (env - targetGain) * attack;
        } else {
            env = targetGain + (env - targetGain) * release;
        }
        float out = buf[w] * env;
        w++;
        if (w >= n) {
            w = 0;
        }
        return Float.isFinite(out) ? out : 0f;
    }

    public void reset() {
        java.util.Arrays.fill(buf, 0f);
        java.util.Arrays.fill(right, 0f);
        currentGain = 1f;
        w = 0;
        env = 1f;
    }
}
