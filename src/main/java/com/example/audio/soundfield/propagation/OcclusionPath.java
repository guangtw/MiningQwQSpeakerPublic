package com.example.audio.soundfield.propagation;

/**
 * 声源到听者之间所有实体材料段的不可变分频损耗汇总。
 */
public record OcclusionPath(
        boolean occluded,
        float solidLength,
        float lowDepth,
        float midDepth,
        float highDepth,
        float absorptionDepth,
        AcousticMaterial.Family dominantFamily) {

    private static final float MAX_LENGTH = 12f;
    private static final float MAX_DEPTH = 8f;

    public OcclusionPath {
        solidLength = finiteClamp(solidLength, 0f, MAX_LENGTH);
        lowDepth = finiteClamp(lowDepth, 0f, MAX_DEPTH);
        midDepth = finiteClamp(midDepth, 0f, MAX_DEPTH);
        highDepth = finiteClamp(highDepth, 0f, MAX_DEPTH);
        absorptionDepth = finiteClamp(absorptionDepth, 0f, MAX_DEPTH);
        dominantFamily = dominantFamily != null
                ? dominantFamily : AcousticMaterial.Family.NEUTRAL;
        occluded = occluded && solidLength >= OcclusionAccumulator.MIN_SOLID_LENGTH;
    }

    public static OcclusionPath clear() {
        return new OcclusionPath(
                false, 0f, 0f, 0f, 0f, 0f, AcousticMaterial.Family.NEUTRAL);
    }

    private static float finiteClamp(float value, float min, float max) {
        if (!Float.isFinite(value)) return min;
        return Math.max(min, Math.min(max, value));
    }
}
