package com.example.audio;

/**
 * 音色预设及其存档/网络兼容标识。
 * <p>
 * 显示名、额外延迟和音量倍率由服务端/UI 消费；具体音色轮廓由声场渲染层的
 * {@code RoleBandProcessor} 按音响角色应用。
 */
public enum SoundProfile {
    // 参数：显示名, 额外延迟(ms), 音量倍数
    FULL("完整", 0f, 1.0f),

    BASS_HEAVY("重低音", 0f, 1.08f),

    TREBLE("清脆", 0f, 0.96f),

    DIAMOND_TWEETER_BW("钻石高音", 0f, 0.94f),

    VOCAL("人声", 0f, 1.0f),

    AMBIENT("环境", 0f, 0.58f),

    DEVIALET_BASS("下潜增强", 0f, 1.10f);

    private final String displayName;
    private final float extraDelayMs;
    private final float volumeMultiplier;

    SoundProfile(String displayName, float extraDelayMs, float volumeMultiplier) {
        this.displayName = displayName;
        this.extraDelayMs = extraDelayMs;
        this.volumeMultiplier = volumeMultiplier;
    }

    public String getDisplayName() {
        return displayName;
    }

    public float getExtraDelayMs() {
        return extraDelayMs;
    }

    public float getVolumeModifier() {
        return volumeMultiplier;
    }
}
