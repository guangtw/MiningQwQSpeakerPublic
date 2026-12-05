package com.example.audio.soundfield.dsp;

/**
 * 大空间离散墙面反射簇：一次主反射加两组更暗、更弱的独立次级反射。
 * 每个 tap 只接收输入信号，彼此之间没有递归或串馈。
 */
public final class SlapEcho {
    /** Covers the 2.05t tap at 192 kHz and the maximum 300 ms echo time. */
    private static final int DELAY_CAPACITY = 1 << 17;

    private final FractionalDelay primaryL = new FractionalDelay(DELAY_CAPACITY);
    private final FractionalDelay primaryR = new FractionalDelay(DELAY_CAPACITY);
    private final FractionalDelay secondaryAL = new FractionalDelay(DELAY_CAPACITY);
    private final FractionalDelay secondaryAR = new FractionalDelay(DELAY_CAPACITY);
    private final FractionalDelay secondaryBL = new FractionalDelay(DELAY_CAPACITY);
    private final FractionalDelay secondaryBR = new FractionalDelay(DELAY_CAPACITY);

    private final CascadeLowpass primaryLp = new CascadeLowpass(3);
    private final CascadeLowpass secondaryALp = new CascadeLowpass(4);
    private final CascadeLowpass secondaryBLp = new CascadeLowpass(5);

    private float sampleRate = 48_000f;
    private float depth;
    private float timeSec = 0.15f;

    public void configure(float sampleRate, float echoTimeSec, float echoDepth) {
        this.sampleRate = Math.max(8_000f, sampleRate);
        setAirDarken(4_000f);
        setParams(echoTimeSec, echoDepth);
    }

    public void setParams(float echoTimeSec, float echoDepth) {
        timeSec = clamp(echoTimeSec, 0.020f, 0.30f);
        depth = clamp(echoDepth, 0f, 1f);

        float t = timeSec * sampleRate;
        primaryL.setDelaySamples(t * 0.98f);
        primaryR.setDelaySamples(t * 1.02f);
        secondaryAL.setDelaySamples(t * 1.41f);
        secondaryAR.setDelaySamples(t * 1.53f);
        secondaryBL.setDelaySamples(t * 2.05f);
        secondaryBR.setDelaySamples(t * 1.91f);
    }

    /**
     * 按湿总线空气截止设置逐次变暗的墙面反射。
     *
     * @param airHz 湿总线空气截止参考
     */
    public void setAirDarken(float airHz) {
        float air = Float.isFinite(airHz) ? airHz : 4_000f;
        primaryLp.setCutoff(sampleRate, clamp(air * 0.28f, 700f, 1_400f));
        secondaryALp.setCutoff(sampleRate, clamp(air * 0.21f, 560f, 1_050f));
        secondaryBLp.setCutoff(sampleRate, clamp(air * 0.16f, 420f, 820f));
    }

    /** mono input to an allocation-free stereo reflection cluster. */
    public void process(float input, float[] stereoOut) {
        if (stereoOut == null || stereoOut.length < 2) {
            return;
        }
        stereoOut[0] = 0f;
        stereoOut[1] = 0f;

        boolean enabled = depth > 0f;
        float driven = enabled && Float.isFinite(input) ? input : 0f;
        float primaryInput = primaryLp.process(driven);
        float secondaryAInput = secondaryALp.process(driven);
        float secondaryBInput = secondaryBLp.process(driven);

        float left = primaryL.process(enabled ? primaryInput : 0f) * 0.42f
                + secondaryAL.process(enabled ? secondaryAInput : 0f) * 0.16f
                + secondaryBL.process(enabled ? secondaryBInput : 0f) * 0.07f;
        float right = primaryR.process(enabled ? primaryInput : 0f) * 0.42f
                + secondaryAR.process(enabled ? secondaryAInput : 0f) * 0.14f
                + secondaryBR.process(enabled ? secondaryBInput : 0f) * 0.09f;

        left *= depth;
        right *= depth;
        stereoOut[0] = Float.isFinite(left) ? left : 0f;
        stereoOut[1] = Float.isFinite(right) ? right : 0f;
    }

    public void reset() {
        primaryL.clear();
        primaryR.clear();
        secondaryAL.clear();
        secondaryAR.clear();
        secondaryBL.clear();
        secondaryBR.clear();
        primaryLp.reset();
        secondaryALp.reset();
        secondaryBLp.reset();
        depth = 0f;
    }

    private static float clamp(float value, float min, float max) {
        if (!Float.isFinite(value)) {
            return min;
        }
        return Math.max(min, Math.min(max, value));
    }
}
