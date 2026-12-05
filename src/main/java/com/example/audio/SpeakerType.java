package com.example.audio;

/**
 * 音响类型枚举 - 三种音色角色
 *
 * 职责：
 * 1. 定义四种音响类型：高音(Tweeter)、低音(Subwoofer)、环绕(Surround)、线阵(Line Array)
 * 2. 为每种类型提供默认的SoundProfile和参数
 * 3. 这些只是"音色角色"，不是物理分频器
 *
 * 注意：默认值只在音响首次放置时应用，玩家可以在GUI中完全自定义
 */
public enum SpeakerType {
    TWEETER(
            "高音",
            SoundProfile.TREBLE,
            24, // 默认范围（格）
            0, // 默认延迟（毫秒）
            "适合放置在前方，突出人声和乐器高频"),
    SUBWOOFER(
            "低音",
            SoundProfile.BASS_HEAVY,
            56, // 默认范围（格）- 低频房间铺场更远
            0, // 默认延迟（毫秒）
            "大口径低音炮角色：倒相体量、胸腔压迫与全向铺场，适合场地边缘"),
    SURROUND(
            "环绕",
            SoundProfile.FULL,
            64, // 默认范围（格）- 最远的传播
            0, // 默认延迟（毫秒）
            "适合放置在两侧或后方，营造演唱会空间氛围"),
    LINE_ARRAY(
            "线阵",
            SoundProfile.FULL,
            64, // 默认范围（格）- 最远的传播
            0, // 默认延迟（毫秒）
            "适合竖向堆叠为线阵，作为主扩声输出澎湃且清晰的声音");

    private final String displayName;
    private final SoundProfile defaultProfile;
    private final int defaultRange;
    private final int defaultDelay;
    private final String description;

    SpeakerType(String displayName, SoundProfile defaultProfile,
            int defaultRange, int defaultDelay,
            String description) {
        this.displayName = displayName;
        this.defaultProfile = defaultProfile;
        this.defaultRange = defaultRange;
        this.defaultDelay = defaultDelay;
        this.description = description;
    }

    /**
     * 获取显示名称
     */
    public String getDisplayName() {
        return displayName;
    }

    /**
     * 获取默认音效配置
     */
    public SoundProfile getDefaultProfile() {
        return defaultProfile;
    }

    /**
     * 获取默认范围（格）
     */
    public int getDefaultRange() {
        return defaultRange;
    }

    /**
     * 获取默认延迟（毫秒）
     */
    public int getDefaultDelay() {
        return defaultDelay;
    }

    /**
     * 获取类型描述
     */
    public String getDescription() {
        return description;
    }

    /**
     * 默认音量（0-100）：统一 80%，留足上下限（音量响应保持线性）。
     */
    public int getDefaultVolume() {
        return 80;
    }

    /**
     * 检查该音响类型是否允许使用指定音效预设。
     */
    public boolean supportsProfile(SoundProfile profile) {
        if (profile == null) {
            return true;
        }

        return switch (this) {
            case TWEETER -> profile == SoundProfile.TREBLE
                    || profile == SoundProfile.DIAMOND_TWEETER_BW;
            case SUBWOOFER -> profile == SoundProfile.BASS_HEAVY
                    || profile == SoundProfile.DEVIALET_BASS;
            case SURROUND -> profile == SoundProfile.FULL
                    || profile == SoundProfile.VOCAL
                    || profile == SoundProfile.AMBIENT;
            case LINE_ARRAY -> profile == SoundProfile.FULL
                    || profile == SoundProfile.BASS_HEAVY
                    || profile == SoundProfile.TREBLE
                    || profile == SoundProfile.VOCAL
                    || profile == SoundProfile.AMBIENT;
        };
    }

    /**
     * 按类型限制清洗音效预设，不允许时回退到该类型默认预设。
     */
    public SoundProfile sanitizeProfile(SoundProfile profile) {
        if (supportsProfile(profile)) {
            return profile != null ? profile : defaultProfile;
        }
        return defaultProfile;
    }

    /**
     * 从字符串解析SpeakerType（用于NBT读取）
     */
    public static SpeakerType fromString(String name) {
        if (name == null || name.isEmpty()) {
            return TWEETER; // 默认值
        }
        try {
            return valueOf(name);
        } catch (IllegalArgumentException e) {
            return TWEETER; // 默认值
        }
    }
}
