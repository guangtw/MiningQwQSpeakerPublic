package com.example.audio.soundfield.dsp;

/**
 * 环形缓冲分数延迟（4 点 Hermite 插值）。
 * 音频线程专用；容量按最大可能延迟预分配。
 * <p>
 * Hermite 比线性插值在延迟连续变化时更少拉链噪声，适合 ITD / 固定 delay 微调。
 */
public final class FractionalDelay {
    private final float[] buf;
    private final int mask;
    private int writePos;
    private float delaySamples;

    public FractionalDelay(int capacityPow2) {
        int cap = 1;
        while (cap < capacityPow2) {
            cap <<= 1;
        }
        if (cap < 64) {
            cap = 64;
        }
        this.buf = new float[cap];
        this.mask = cap - 1;
        this.writePos = 0;
        this.delaySamples = 0f;
    }

    public void setDelaySamples(float samples) {
        this.delaySamples = Math.max(0f, Math.min(maxDelaySamples(), samples));
    }

    float maxDelaySamples() { return mask - 4f; }

    public float getDelaySamples() {
        return delaySamples;
    }

    public float process(float in) {
        buf[writePos] = sanitize(in);
        float value = read(delaySamples);
        writePos = (writePos + 1) & mask;
        return value;
    }

    /** Two fixed taps prevent a pitch sweep when the room changes around a sustained note. */
    float crossfade(float input, float next, float mix) {
        buf[writePos] = sanitize(input);
        float a = read(delaySamples), b = read(Math.min(maxDelaySamples(), next));
        writePos = (writePos + 1) & mask;
        return a + mix * (b - a);
    }

    private float read(float samples) {
        float d = Math.max(1f, samples);
        float readPos = writePos - d;
        int cap = mask + 1;
        while (readPos < 0f) {
            readPos += cap;
        }
        int i0 = ((int) Math.floor(readPos)) & mask;
        int im1 = (i0 - 1) & mask;
        int i1 = (i0 + 1) & mask;
        int i2 = (i0 + 2) & mask;
        float frac = readPos - (float) Math.floor(readPos);

        float ym1 = buf[im1];
        float y0 = buf[i0];
        float y1 = buf[i1];
        float y2 = buf[i2];

        // Catmull-Rom / cubic Hermite
        float c0 = y0;
        float c1 = 0.5f * (y1 - ym1);
        float c2 = ym1 - 2.5f * y0 + 2f * y1 - 0.5f * y2;
        float c3 = 0.5f * (y2 - ym1) + 1.5f * (y0 - y1);
        float y = ((c3 * frac + c2) * frac + c1) * frac + c0;

        return sanitize(y);
    }

    public void clear() {
        java.util.Arrays.fill(buf, 0f);
        writePos = 0;
    }

    private static float sanitize(float v) {
        return Float.isFinite(v) && Math.abs(v) >= 1e-24f ? v : 0f;
    }
}
