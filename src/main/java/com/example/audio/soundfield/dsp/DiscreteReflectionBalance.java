package com.example.audio.soundfield.dsp;

/**
 * 离散反射层的输出平衡。slap 只保留墙面瞬态提示，空间尺度由远墙层承担。
 */
public final class DiscreteReflectionBalance {
    private DiscreteReflectionBalance() {
    }

    public static float slapMix(float wetAmount) {
        return 0.0340f + 0.0180f * clamp01(wetAmount);
    }

    public static float distantWallMix(float wetAmount) {
        return 0.1700f + 0.1200f * clamp01(wetAmount);
    }

    private static float clamp01(float value) {
        if (!Float.isFinite(value)) {
            return 0f;
        }
        return Math.max(0f, Math.min(1f, value));
    }
}
