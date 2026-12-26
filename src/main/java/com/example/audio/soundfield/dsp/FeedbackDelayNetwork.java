package com.example.audio.soundfield.dsp;

/**
 * 8 通道 FDN 晚混响（Hadamard 扩散 + 每通道阻尼）。
 * 由路径追踪 {@code RoomEstimate} 驱动：RT60 / 湿比 / 密度 / 扩散 / HF / 自由程。
 * <p>
 * <b>运行时绝不清零延迟线</b>：尺寸参数只影响反馈/阻尼/湿增益目标，
 * 避免 500ms 房间更新时尾巴被抹掉 →「突然干声再长回声」。
 */
public final class FeedbackDelayNetwork {
    private static final int N = 8;
    private final LateInputDiffuser diffuser = new LateInputDiffuser();
    private final float[] tap = new float[N];
    private final float[] mix = new float[N];
    /** @48kHz 素数延迟；运行中固定，不随房间重建 */
    private static final int[] BASE_DELAYS = {1559, 1601, 1657, 1693, 1723, 1783, 1811, 1867};
    /** 固定尺寸系数：足够覆盖大厅感，尺寸变化交给 feedback/damp */
    private static final float FIXED_SIZE_SCALE = 1.55f;
    private static final float PARAM_SMOOTH = 0.0028f; // ~每样本向目标爬

    private final float[][] lines = new float[N][];
    private final int[] len = new int[N];
    private final int[] idx = new int[N];
    private final float[] dampZ = new float[N];

    private final float[] lowLoss = new float[N], highLoss = new float[N];
    private final float[] lowTarget = new float[N], highTarget = new float[N], loopLow = new float[N];
    private final float[] airState = new float[N], airLoss = new float[N], airTarget = new float[N];
    private float airPole, inputAirState, currentSurvival = 1f, survival = 1f;
    private float crossoverPole, spatial, spatialTarget;
    private float feedback = 0.7f;
    private float damp = 0.35f;
    private float wet = 0.2f;
    private float wetGain = 0.7f;
    private float inputMix = 0.20f;

    private float feedbackT = 0.7f;
    private float dampT = 0.35f;
    private float wetT = 0.2f;
    private float wetGainT = 0.7f;
    private float inputMixT = 0.20f;
    private float preDelaySamplesT = 0f;

    private final FractionalDelay preDelay = new FractionalDelay(16384);
    private float sampleRate = 48000f;
    private float meanDelaySamples = 1600f;
    private boolean linesReady;

    public FeedbackDelayNetwork() {
        configure(48000f, 1.2f, 0.35f, 0.015f);
    }

    public void configure(float sampleRate, float rt60Sec, float wetMix, float preDelaySec) {
        float newSr = Math.max(8000f, sampleRate);
        boolean rebuild = Math.abs(newSr - this.sampleRate) > 1f || !linesReady;
        this.sampleRate = newSr;
        applyRoomParams(rt60Sec, wetMix, preDelaySec, 0.5f, 0.5f, 0.85f, 12f, rebuild);
    }

    public void setRoomParams(float rt60Sec, float wetMix, float preDelaySec) {
        applyRoomParams(rt60Sec, wetMix, preDelaySec, 0.5f, 0.5f, 0.85f, 12f, false);
    }

    /**
     * 完整房间映射（路径追踪友好）。
     *
     * @param density      0..1 混响密度
     * @param diffusion    0..1 扩散
     * @param hfGain       0..1 高频存活（越低 damp 越高）
     * @param meanFreePath 平均自由程（格），影响能量/阻尼而非延迟线长度
     */
    public void setRoomParams(
            float rt60Sec,
            float wetMix,
            float preDelaySec,
            float density,
            float diffusion,
            float hfGain,
            float meanFreePath) {
        applyRoomParams(rt60Sec, wetMix, preDelaySec, density, diffusion, hfGain, meanFreePath, false);
    }

    private boolean measured, fresh = true;
    private float crossfadeTarget, crossfadeProgress;
    public void useMeasuredDecay(boolean enabled) {
        measured = enabled;
    }

    public void setTracedTreble(float survival) {
        this.survival = clamp01(survival);
    }

    private void applyRoomParams(
            float rt60Sec,
            float wetMix,
            float preDelaySec,
            float density,
            float diffusion,
            float hfGain,
            float meanFreePath,
            boolean rebuildLines) {
        float rt = Math.max(0.15f, Math.min(8.5f, rt60Sec));
        float wetIn = Math.max(0f, Math.min(0.98f, wetMix));
        float dens = clamp01(density);
        float diff = clamp01(diffusion);
        float hf = clamp01(hfGain);
        float mfp = Math.max(2f, Math.min(80f, meanFreePath));
        float mega = clamp01((mfp - 14f) / 40f);

        // 仅采样率变化 / 首次配置时建线；播放中绝不 new float[] 清零
        if (rebuildLines || !linesReady) {
            allocateLines(FIXED_SIZE_SCALE);
            diffuser.configure(sampleRate);
        }

        // 预延迟：目标平滑，process 内跟
        float pre = Math.max(0f, preDelaySec);
        float sizeFeel = 1f + 0.35f * mega;
        preDelaySamplesT = Math.min(this.sampleRate * 0.20f,
                pre * this.sampleRate * (0.75f + 0.35f * (sizeFeel - 1f)));

        float wetBase = 0.72f + 0.55f * wetIn
                + Math.min(0.32f, Math.max(0f, (rt - 0.5f) * 0.11f))
                + 0.12f * dens;
        float volumeDilute = 1f / (1f + 0.55f * mega + 0.35f * mega * mega);
        this.wetGainT = wetBase * volumeDilute;
        this.wetT = wetIn;
        this.inputMixT = (0.18f + 0.14f * dens + 0.06f * diff) * (1f - 0.42f * mega);

        // Each line traverses its own distance per loop. A shelf loss on feedback leaves
        // the initial arrival broadband while allowing upper octaves to die out sooner.
        spatialTarget = measured ? 1f : clamp01((rt - 0.9f) / 1.1f) * clamp01((mfp - 4f) / 8f);
        crossoverPole = (float)Math.exp(-2.0 * Math.PI * 1900.0 / sampleRate);
        float g = (float) Math.tan(Math.PI * Math.min(6600.0 / sampleRate, 0.42));
        airPole = g / (1f + g);
        float upperRt = rt * (0.34f + 0.46f * hf);
        for (int i=0;i<N;i++) {
            double duration = len[i] / (double)sampleRate;
            float topRt = upperRt * (0.42f + 0.58f * survival * survival);
            airTarget[i] = (float) Math.expm1(-Math.log(1000.0) * duration * (1.0 / topRt - 1.0 / upperRt));
            lowTarget[i] = (float)Math.pow(10.0, -3.0 * duration / rt);
            highTarget[i] = (float)Math.pow(10.0, -3.0 * duration / upperRt);
        }

        if (measured) {
            // Partial power compensation. Hard boundaries retain more energy under sustained
            // excitation, but the low band should not build up as fast as an uncompensated loop.
            double retained = 0;
            for (float gain : lowTarget) retained += gain * gain;
            inputMixT = 0.52f * (float)Math.pow(Math.max(0, 1 - retained / N), 0.32);
            wetGainT = 1f;
            // Account for delay already spent in the network before the first output tap.
            preDelaySamplesT = Math.clamp(pre * sampleRate - len[0], 1f, Math.min(16379f, .2f * sampleRate));
        }
        float meanDelay = meanDelaySamples > 1f ? meanDelaySamples : 1600f;
        float rtForFb = Math.max(0.15f, rt * (1f - 0.18f * mega));
        float fb = (float) Math.pow(10.0, -3.0 * (meanDelay / this.sampleRate) / rtForFb);
        float fbCap = 0.985f - 0.055f * mega;
        this.feedbackT = Math.max(0.22f, Math.min(fbCap, fb));

        float dampFromHf = 0.18f + (1f - hf) * 0.50f;
        float dampFromRt = 0.14f + 0.20f / Math.max(0.5f, rt);
        float dampFromAir = 0.08f * mega + 0.06f * mega * mega;
        this.dampT = Math.max(0.16f, Math.min(0.82f,
                0.52f * dampFromHf + 0.40f * dampFromRt + dampFromAir));

        // 首帧/重建时直接贴目标，避免从默认爬升听感
        if (rebuildLines || (measured && fresh)) {
            spatial = spatialTarget;
            System.arraycopy(airTarget, 0, airLoss, 0, N);
            System.arraycopy(lowTarget,0,lowLoss,0,N);
            System.arraycopy(highTarget,0,highLoss,0,N);
            feedback = feedbackT;
            damp = dampT;
            wet = wetT;
            wetGain = wetGainT;
            inputMix = inputMixT;
            preDelay.setDelaySamples(preDelaySamplesT);
        }
    }

    private void allocateLines(float sizeScale) {
        float scale = this.sampleRate / 48000f * Math.max(0.85f, Math.min(2.15f, sizeScale));
        float mean = 0f;
        for (int i = 0; i < N; i++) {
            float spread = 1f + (i / (float) (N - 1) - 0.5f) * 0.06f;
            int L = Math.max(96, Math.round(BASE_DELAYS[i] * scale * spread));
            L = Math.min(L, 1 << 15);
            // 已有同长缓冲则保留内容（采样率微调时）
            if (lines[i] == null || lines[i].length != L) {
                lines[i] = new float[L];
                idx[i] = 0;
                dampZ[i] = 0f;
            }
            len[i] = L;
            mean += L;
        }
        meanDelaySamples = mean / N;
        linesReady = true;
    }

    public void setWet(float w) {
        this.wetT = Math.max(0f, Math.min(0.98f, w));
        this.wetGainT = 0.72f + 0.55f * this.wetT;
    }

    /**
     * 清空全部延迟线与阻尼状态。
     * 切歌 / 新会话 / 暂停 flush 必须调用，否则会听到上一首的尾巴。
     */
    public void clear() {
        for (int i = 0; i < N; i++) {
            if (lines[i] != null) {
                java.util.Arrays.fill(lines[i], 0f);
            }
            idx[i] = 0;
            dampZ[i] = 0f;
        }
        java.util.Arrays.fill(loopLow,0f);
        java.util.Arrays.fill(airState, 0f);
        inputAirState = 0f;
        preDelay.clear();
        fresh = true;
        crossfadeProgress = 0;
        diffuser.clear();
    }

    /**
     * mono 入 → stereo 湿（L/R 去相关）。
     */
    public void process(float monoIn, float[] outLR) {
        // 每样本缓爬参数，房间 500ms 跳变也不会阶跃
        feedback += (feedbackT - feedback) * PARAM_SMOOTH;
        damp += (dampT - damp) * PARAM_SMOOTH;
        wet += (wetT - wet) * PARAM_SMOOTH;
        wetGain += (wetGainT - wetGain) * PARAM_SMOOTH;
        inputMix += (inputMixT - inputMix) * PARAM_SMOOTH;
        float preCur = preDelay.getDelaySamples();
        fresh = false;
        float in;
        if (measured && (crossfadeProgress > 0 || Math.abs(preCur - preDelaySamplesT) > 1f)) {
            if (crossfadeProgress == 0) crossfadeTarget = preDelaySamplesT;
            crossfadeProgress = Math.min(1f, crossfadeProgress + 1f / (0.035f * sampleRate));
            in = preDelay.crossfade(monoIn, crossfadeTarget, crossfadeProgress);
            if (crossfadeProgress >= 1) {
                preDelay.setDelaySamples(crossfadeTarget);
                crossfadeProgress = 0;
            }
        } else {
            crossfadeProgress = 0;
            if (!measured) preDelay.setDelaySamples(preCur + (preDelaySamplesT - preCur) * PARAM_SMOOTH);
            in = preDelay.process(sanitize(monoIn));
        }
        spatial += (spatialTarget - spatial) * PARAM_SMOOTH;
        float inputLow = inputAirState + airPole * (in - inputAirState);
        inputAirState = 2f * inputLow - inputAirState;
        currentSurvival += (survival - currentSurvival) * PARAM_SMOOTH;
        in += spatial * (1f - currentSurvival) * (inputLow - in);
        for (int i = 0; i < N; i++) {
            float y = lines[i][idx[i]];
            dampZ[i] = y * (1f - damp) + dampZ[i] * damp;
            loopLow[i] = y + crossoverPole * (loopLow[i] - y);
            lowLoss[i] += (lowTarget[i]-lowLoss[i]) * PARAM_SMOOTH;
            highLoss[i] += (highTarget[i]-highLoss[i]) * PARAM_SMOOTH;
            float shelf = highLoss[i]*y + (lowLoss[i]-highLoss[i])*loopLow[i];
            float airLow = airState[i] + airPole * (shelf - airState[i]);
            airState[i] = 2f * airLow - airState[i];
            airLoss[i] += (airTarget[i] - airLoss[i]) * PARAM_SMOOTH;
            shelf += airLoss[i] * (shelf - airLow);
            float oldFeedback = dampZ[i]*feedback;
            mix[i] = oldFeedback + spatial*(shelf-oldFeedback);
            tap[i] = dampZ[i] + spatial*(y-dampZ[i]);
        }

        hadamard8(mix);
        float scale = 0.35355339f; // 1/sqrt(8)
        float inj = inputMix;
        diffuser.push(in, spatial > 0.0001f);
        for (int i = 0; i < N; i++) {
            float w = diffuser.drive(i,in,spatial) * inj + mix[i] * scale;
            lines[i][idx[i]] = sanitize(w);
            idx[i]++;
            if (idx[i] >= len[i]) {
                idx[i] = 0;
            }
        }

        float l = tap[0] + tap[2] + tap[4] + tap[6];
        float r = tap[1] + tap[3] + tap[5] + tap[7];
        float cross = 0.12f;
        float ll = l * (1f - cross) + r * cross;
        float rr = r * (1f - cross) + l * cross;
        // Signed orthogonal observations reduce common-mode buildup in the diffuse tail.
        float diffuseL = tap[0] - tap[2] + tap[4] - tap[6];
        float diffuseR = tap[1] + tap[3] - tap[5] - tap[7];
        ll += spatial * (diffuseL - ll);
        rr += spatial * (diffuseR - rr);
        float g = wetGain * wet * 0.28f;
        outLR[0] = sanitize(ll * g);
        outLR[1] = sanitize(rr * g);
    }

    private static void hadamard8(float[] a) {
        for (int i = 0; i < 8; i += 2) {
            float u = a[i], v = a[i + 1];
            a[i] = u + v;
            a[i + 1] = u - v;
        }
        for (int i = 0; i < 8; i += 4) {
            float u0 = a[i], u1 = a[i + 1], v0 = a[i + 2], v1 = a[i + 3];
            a[i] = u0 + v0;
            a[i + 1] = u1 + v1;
            a[i + 2] = u0 - v0;
            a[i + 3] = u1 - v1;
        }
        for (int i = 0; i < 4; i++) {
            float u = a[i], v = a[i + 4];
            a[i] = u + v;
            a[i + 4] = u - v;
        }
    }

    private static float clamp01(float v) {
        if (!Float.isFinite(v)) {
            return 0f;
        }
        return Math.max(0f, Math.min(1f, v));
    }

    private static float sanitize(float v) {
        return Float.isFinite(v) ? v : 0f;
    }
}
