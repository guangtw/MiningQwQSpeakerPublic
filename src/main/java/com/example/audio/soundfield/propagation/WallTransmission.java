package com.example.audio.soundfield.propagation;

import net.minecraft.util.math.MathHelper;

/**
 * 墙厚与当前房间 RT → 分频传输目标。仅做慢变量语义映射，不处理音频采样。
 */
public final class WallTransmission {
    private static final Params CLEAR = new Params(false, 1f, 1f, 18_000f, 1f);

    public record Params(
            boolean occluded,
            float lowGain,
            float midGain,
            float cutoffHz,
            float diffuseScale) {
    }

    private WallTransmission() {
    }

    /**
     * 将材料分频损耗和当前房间的晚期扩散支持度合成为渲染目标。
     */
    public static Params evaluate(OcclusionPath path, RoomEstimate room) {
        if (path == null || !path.occluded()) return CLEAR;

        float low = MathHelper.clamp(
                (float) Math.exp(-path.lowDepth()), 0.08f, 1f);
        float mid = MathHelper.clamp(
                (float) Math.exp(-path.midDepth()), 0.04f, 1f);
        float cutoff = MathHelper.clamp(
                7_000f / (1f + 2f * path.highDepth()), 1_800f, 6_000f);
        float roomDiffuse = room != null && room.tracedEnergy ? room.lateRefGain : RoomSemantics.enclosure(room)
                * (0.35f + 0.65f * RoomSemantics.rtSupport(room));
        float materialLeak = MathHelper.clamp(
                (float) Math.exp(-0.25f * path.absorptionDepth()), 0.65f, 1f);
        float diffuse = MathHelper.clamp(roomDiffuse * materialLeak, 0.08f, 1f);
        return new Params(true, low, mid, cutoff, diffuse);
    }

}
