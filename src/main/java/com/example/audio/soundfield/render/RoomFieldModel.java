package com.example.audio.soundfield.render;

import com.example.audio.soundfield.propagation.RoomEstimate;
import com.example.audio.soundfield.propagation.RoomSemantics;

/**
 * 独立房间声场的纯参数模型。
 * <p>
 * 三个 late 比例锚点来自 OpenAL Soft EFX presets 的 {@code gain * lateGain}：
 * CAVE、CONCERTHALL、HANGAR。发送曲线沿用 Channel 的 {@code sqrt(send)} 形状；
 * Channel 的 3 倍增强不写进 send，因为 OpenAL Soft 明确定义 low-pass gain 最大为 1，
 * 而是由可测量、可平滑、封顶 3 倍的 presence controller 承担。
 */
public final class RoomFieldModel {
    static final float CHANNEL_REVERB_ENHANCE = 3f;
    static final float EFX_GLOBAL_GAIN = 0.3162f;
    static final float CAVE_RT = 2.91f;
    static final float CAVE_LATE_GAIN = 0.7063f;
    static final float CONCERT_HALL_RT = 3.92f;
    static final float CONCERT_HALL_LATE_GAIN = 0.9977f;
    static final float HANGAR_RT = 10.05f;
    static final float HANGAR_LATE_GAIN = 1.2560f;

    private RoomFieldModel() {
    }

    public static float enhancedSend(float tracedSend) {
        if (Float.isNaN(tracedSend) || tracedSend <= 0f) {
            return 0f;
        }
        if (tracedSend == Float.POSITIVE_INFINITY) {
            return 1f;
        }
        float send = Math.min(1f, tracedSend);
        return (float) Math.sqrt(send);
    }

    public static float latePresenceRatio(RoomEstimate room) {
        if (room == null || !room.valid) {
            return 0f;
        }
        float rt = Float.isFinite(room.rt60) ? Math.max(0f, room.rt60) : 0f;
        float lateGain;
        if (rt <= CAVE_RT) {
            lateGain = CAVE_LATE_GAIN;
        } else if (rt <= CONCERT_HALL_RT) {
            lateGain = lerp(CAVE_LATE_GAIN, CONCERT_HALL_LATE_GAIN,
                    (rt - CAVE_RT) / (CONCERT_HALL_RT - CAVE_RT));
        } else {
            lateGain = lerp(CONCERT_HALL_LATE_GAIN, HANGAR_LATE_GAIN,
                    Math.min(1f, (rt - CONCERT_HALL_RT) / (HANGAR_RT - CONCERT_HALL_RT)));
        }
        return EFX_GLOBAL_GAIN * lateGain * RoomSemantics.diffuseFieldSupport(room);
    }

    /**
     * 把同节目、正权重的相干和缩回功率和：一只不变，四只等权得到 2 倍而不是 4 倍。
     */
    public static float powerNormalizedSum(
            float weightedSampleSum, float absoluteWeightSum, float squaredWeightSum) {
        if (!Float.isFinite(weightedSampleSum)
                || !Float.isFinite(absoluteWeightSum)
                || !Float.isFinite(squaredWeightSum)
                || absoluteWeightSum <= 1e-8f
                || squaredWeightSum <= 0f) {
            return 0f;
        }
        return weightedSampleSum * (float) Math.sqrt(squaredWeightSum) / absoluteWeightSum;
    }

    /**
     * 离散 slap 仍是可辨认的墙面副本，遮挡时必须跟随测得的低/中频直达穿透；
     * 远墙扩散与 FDN 不使用此系数。
     */
    public static float slapOcclusionCoupling(
            float occlusionMix, float wallLowGain, float wallMidGain) {
        float mix = finiteClamp(occlusionMix, 0f, 1f, 0f);
        float low = finiteClamp(wallLowGain, 0f, 1f, 1f);
        float mid = finiteClamp(wallMidGain, 0f, 1f, 1f);
        float transmitted = (float) Math.sqrt(low * mid);
        return 1f + mix * (transmitted - 1f);
    }

    private static float lerp(float a, float b, float t) {
        float x = Math.max(0f, Math.min(1f, t));
        return a + (b - a) * x;
    }

    private static float finiteClamp(float value, float min, float max, float fallback) {
        return Math.max(min, Math.min(max, Float.isFinite(value) ? value : fallback));
    }
}
