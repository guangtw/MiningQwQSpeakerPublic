package com.example.audio.soundfield.dsp;

/**
 * 总线软限：阈值提高、膝部更缓，避免低频一响就整轨被 tanh 砸成爆破音。
 */
public final class SoftClipLimiter {
    private final float threshold;
    private final float ceiling;

    public SoftClipLimiter() {
        // 更高阈值：正常响度几乎不限，避免多音箱叠加时被「长期压闷」
        this(0.94f, 0.998f);
    }

    public SoftClipLimiter(float threshold, float ceiling) {
        this.threshold = Math.max(0.1f, Math.min(0.98f, threshold));
        this.ceiling = Math.max(this.threshold + 0.005f, Math.min(1f, ceiling));
    }

    public float process(float x) {
        if (!Float.isFinite(x)) {
            return 0f;
        }
        float a = Math.abs(x);
        if (a <= threshold) {
            return x;
        }
        float sign = x < 0f ? -1f : 1f;
        // 更缓的比值压缩膝，而非 tanh 硬塌缩
        float over = (a - threshold) / Math.max(1e-4f, 1.15f - threshold);
        float shaped = threshold + (ceiling - threshold) * (over / (1f + over));
        return sign * Math.min(ceiling, shaped);
    }

    public void processStereo(float[] l, float[] r, int n) {
        for (int i = 0; i < n; i++) {
            l[i] = process(l[i]);
            r[i] = process(r[i]);
        }
    }
}
