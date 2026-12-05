package com.example.audio.soundfield.dsp;

/**
 * 超大空间的远墙尺度反射：两组低相关墙面返回，后接短时阻尼扩散。
 * 主墙距延迟与 slap 分离；反馈只存在于 18..32 ms 的扩散器内，并受硬上限约束，
 * 用来形成延迟后粘连的反射团，不产生以墙距为周期的干声复读。
 */
public final class DistantWallReflections {
    /** 192 kHz × 0.30 s × 2.65 = 152,640 samples. */
    private static final int DELAY_CAPACITY = 1 << 18;

    private final FractionalDelay firstL = new FractionalDelay(DELAY_CAPACITY);
    private final FractionalDelay firstR = new FractionalDelay(DELAY_CAPACITY);
    private final FractionalDelay secondL = new FractionalDelay(DELAY_CAPACITY);
    private final FractionalDelay secondR = new FractionalDelay(DELAY_CAPACITY);
    private final CascadeLowpass firstLp = new CascadeLowpass(3);
    private final CascadeLowpass secondLp = new CascadeLowpass(4);
    private final DampedFeedbackDelay bloomL1 = new DampedFeedbackDelay();
    private final DampedFeedbackDelay bloomL2 = new DampedFeedbackDelay();
    private final DampedFeedbackDelay bloomR1 = new DampedFeedbackDelay();
    private final DampedFeedbackDelay bloomR2 = new DampedFeedbackDelay();

    private float sampleRate = 48_000f;
    private float depth;

    public void configure(float sampleRate, float echoTimeSec, float scaleDepth) {
        this.sampleRate = clamp(sampleRate, 8_000f, 192_000f);
        bloomL1.configure(this.sampleRate, 17.9f);
        bloomL2.configure(this.sampleRate, 31.7f);
        bloomR1.configure(this.sampleRate, 21.1f);
        bloomR2.configure(this.sampleRate, 28.3f);
        setAirDarken(4_000f);
        setParams(echoTimeSec, scaleDepth, 3.0f);
    }

    public void setParams(float echoTimeSec, float scaleDepth) {
        setParams(echoTimeSec, scaleDepth, 3.0f);
    }

    public void setParams(float echoTimeSec, float scaleDepth, float rt60Sec) {
        float time = clamp(echoTimeSec, 0.020f, 0.30f);
        depth = clamp(scaleDepth, 0f, 0.40f);
        float rt = clamp(rt60Sec, 0.3f, 8.5f);
        float rtSupport = clamp((rt - 1.4f) / 3.2f, 0f, 1f);
        float bloomFeedback = 0.42f + 0.16f * rtSupport;
        bloomL1.setFeedback(bloomFeedback);
        bloomL2.setFeedback(bloomFeedback * 0.94f);
        bloomR1.setFeedback(bloomFeedback * 0.97f);
        bloomR2.setFeedback(bloomFeedback * 0.91f);
        float t = time * sampleRate;
        firstL.setDelaySamples(t * 1.55f);
        firstR.setDelaySamples(t * 1.72f);
        secondL.setDelaySamples(t * 2.65f);
        secondR.setDelaySamples(t * 2.43f);
    }

    public void setAirDarken(float airHz) {
        float air = Float.isFinite(airHz) ? airHz : 4_000f;
        firstLp.setCutoff(sampleRate, clamp(air * 0.30f, 760f, 1_400f));
        secondLp.setCutoff(sampleRate, clamp(air * 0.20f, 500f, 900f));
        float bloomHz = clamp(air * 0.24f, 620f, 1_100f);
        bloomL1.setDampingCutoff(sampleRate, bloomHz);
        bloomL2.setDampingCutoff(sampleRate, bloomHz * 0.92f);
        bloomR1.setDampingCutoff(sampleRate, bloomHz * 0.97f);
        bloomR2.setDampingCutoff(sampleRate, bloomHz * 0.89f);
    }

    public void process(float input, float[] stereoOut) {
        if (stereoOut == null || stereoOut.length < 2) {
            return;
        }
        boolean enabled = depth > 0f;
        float driven = enabled && Float.isFinite(input) ? input : 0f;
        float firstInput = firstLp.process(driven);
        float secondInput = secondLp.process(driven);
        float leftAnchor = firstL.process(enabled ? firstInput : 0f) * 0.34f
                + secondL.process(enabled ? secondInput : 0f) * 0.16f;
        float rightAnchor = firstR.process(enabled ? firstInput : 0f) * 0.31f
                + secondR.process(enabled ? secondInput : 0f) * 0.18f;
        float leftSeed = leftAnchor + rightAnchor * 0.16f;
        float rightSeed = rightAnchor + leftAnchor * 0.16f;
        float leftBloom = bloomL1.process(leftSeed) * 0.56f + bloomL2.process(leftSeed) * 0.44f;
        float rightBloom = bloomR1.process(rightSeed) * 0.53f + bloomR2.process(rightSeed) * 0.47f;
        float left = leftAnchor + leftBloom * 0.70f;
        float right = rightAnchor + rightBloom * 0.70f;
        stereoOut[0] = finite(left * depth);
        stereoOut[1] = finite(right * depth);
    }

    public void reset() {
        firstL.clear();
        firstR.clear();
        secondL.clear();
        secondR.clear();
        firstLp.reset();
        secondLp.reset();
        bloomL1.reset();
        bloomL2.reset();
        bloomR1.reset();
        bloomR2.reset();
        depth = 0f;
    }

    private static float finite(float value) {
        return Float.isFinite(value) ? value : 0f;
    }

    private static float clamp(float value, float min, float max) {
        if (!Float.isFinite(value)) return min;
        return Math.max(min, Math.min(max, value));
    }
}
