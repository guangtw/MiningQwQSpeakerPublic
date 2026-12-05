package com.example.audio.soundfield.dsp;

/**
 * 串联一阶低通 → N 阶 ~6N dB/oct。
 * 离散 delay（early / slap）必须比湿总线更陡地吃高频：
 * 单极点在 2kHz 对镲片/齿音（6–8kHz）几乎杀不掉「延迟拷贝」。
 */
public final class CascadeLowpass {
    private final OnePoleLowpass[] poles;

    public CascadeLowpass(int stages) {
        int n = Math.max(1, Math.min(6, stages));
        poles = new OnePoleLowpass[n];
        for (int i = 0; i < n; i++) {
            poles[i] = new OnePoleLowpass();
        }
    }

    public void setCutoff(float sampleRate, float cutoffHz) {
        // 略错开截止，避免同频串联的相位尖峰听感
        float base = Math.max(80f, cutoffHz);
        for (int i = 0; i < poles.length; i++) {
            float scale = 1f - 0.06f * i;
            poles[i].setCutoff(sampleRate, base * scale);
        }
    }

    public float process(float in) {
        float y = in;
        for (OnePoleLowpass p : poles) {
            y = p.process(y);
        }
        return y;
    }

    public void reset() {
        for (OnePoleLowpass p : poles) {
            p.reset();
        }
    }
}
