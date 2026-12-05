package com.example.audio.soundfield.dsp;

/**
 * 指数平滑 + 可选每样本斜率限制（防快速走位时增益/参数阶跃爆破音）。
 */
public final class OnePoleSmoother {
    private float value;
    private float coeff;
    private float maxDelta = Float.POSITIVE_INFINITY;

    public OnePoleSmoother(float initial, float sampleRate, float tauMs) {
        this.value = initial;
        setTau(sampleRate, tauMs);
    }

    public void setTau(float sampleRate, float tauMs) {
        float sr = Math.max(1f, sampleRate);
        float tau = Math.max(1f, tauMs) * 0.001f;
        this.coeff = (float) Math.exp(-1.0 / (sr * tau));
    }

    /**
     * 限制每样本最大变化量（线性单位）。
     * 例：0.0004 @ 48kHz ≈ 全幅度约 50ms 爬升。
     */
    public void setMaxDeltaPerSample(float maxDelta) {
        this.maxDelta = maxDelta > 0f ? maxDelta : Float.POSITIVE_INFINITY;
    }

    public float process(float target) {
        if (!Float.isFinite(target)) {
            target = value;
        }
        float next = target + (value - target) * coeff;
        if (Float.isFinite(maxDelta) && maxDelta < Float.POSITIVE_INFINITY) {
            float d = next - value;
            if (d > maxDelta) {
                next = value + maxDelta;
            } else if (d < -maxDelta) {
                next = value - maxDelta;
            }
        }
        if (!Float.isFinite(next)) {
            next = target;
        }
        value = next;
        return value;
    }

    /**
     * 按「块」推进：一次跳过 {@code samples} 个采样周期的时间常数。
     * 用于 applyRoom 等每缓冲只调一次的参数（若仍用 process 一次会把 200ms τ 拉成几十秒）。
     */
    public float processBlock(float target, int samples) {
        int n = Math.max(1, samples);
        if (!Float.isFinite(target)) {
            target = value;
        }
        // coeff^n = exp(-n / (sr * tau))
        float c = (float) Math.pow(coeff, n);
        float next = target + (value - target) * c;
        if (Float.isFinite(maxDelta) && maxDelta < Float.POSITIVE_INFINITY) {
            float cap = maxDelta * n;
            float d = next - value;
            if (d > cap) {
                next = value + cap;
            } else if (d < -cap) {
                next = value - cap;
            }
        }
        if (!Float.isFinite(next)) {
            next = target;
        }
        value = next;
        return value;
    }

    public float get() {
        return value;
    }

    public void reset(float v) {
        value = v;
    }
}
