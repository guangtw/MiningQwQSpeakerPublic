package com.example.audio.soundfield.dsp;

/**
 * 墙体分频传输：低频单独保留，中高频额外低通。音频线程内无分配。
 */
public final class WallTransmissionFilter {
    private final LinkwitzRileyCrossover split = new LinkwitzRileyCrossover();
    private final OnePoleLowpass highDamping = new OnePoleLowpass();
    private float sampleRate = 44_100f;

    public void configure(float sampleRate) {
        this.sampleRate = Math.max(8_000f, sampleRate);
        split.configure(this.sampleRate, 250f);
        highDamping.setCutoff(this.sampleRate, 3_500f);
    }

    public void setHighCutoff(float cutoffHz) {
        float safe = Float.isFinite(cutoffHz) ? cutoffHz : 1_800f;
        highDamping.setCutoff(sampleRate, Math.max(1_800f, Math.min(6_000f, safe)));
    }

    public float process(float input, boolean subwoofer, float lowGain, float midGain) {
        float x = Float.isFinite(input) ? input : 0f;
        float low = finiteClamp01(lowGain);
        if (subwoofer) {
            return x * low;
        }
        float mid = finiteClamp01(midGain);
        float lowBand = split.low(x) * low;
        float highBand = highDamping.process(split.high(x)) * mid;
        float output = lowBand + highBand;
        return Float.isFinite(output) ? output : 0f;
    }

    public void reset() {
        split.reset();
        highDamping.reset();
    }

    private static float finiteClamp01(float value) {
        if (!Float.isFinite(value)) {
            return 0f;
        }
        return Math.max(0f, Math.min(1f, value));
    }
}
