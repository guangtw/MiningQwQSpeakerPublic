package com.example.audio.soundfield.propagation;

/**
 * 把一条传播路径上的多种材料累积为有界、单调的分频损耗。
 */
public final class OcclusionAccumulator {
    static final float MIN_SOLID_LENGTH = 0.08f;
    private static final float MAX_SOLID_LENGTH = 12f;
    private static final float MAX_DEPTH = 8f;

    private float solidLength;
    private float lowDepth;
    private float midDepth;
    private float highDepth;
    private float absorptionDepth;
    private float dominantContribution;
    private AcousticMaterial.Family dominantFamily = AcousticMaterial.Family.NEUTRAL;

    public void add(AcousticMaterial material, float length) {
        if (!Float.isFinite(length) || length <= 0f) return;
        AcousticMaterial safeMaterial = material != null ? material : AcousticMaterial.NEUTRAL;

        solidLength = saturatingAdd(solidLength, length, MAX_SOLID_LENGTH);
        lowDepth = saturatingAdd(lowDepth,
                length * (safeMaterial.lowLoss() + 0.35f * safeMaterial.mass()), MAX_DEPTH);
        midDepth = saturatingAdd(midDepth,
                length * (safeMaterial.midLoss() + 0.20f * safeMaterial.mass()), MAX_DEPTH);
        highDepth = saturatingAdd(highDepth,
                length * (safeMaterial.highLoss() + 0.10f * safeMaterial.mass()), MAX_DEPTH);
        absorptionDepth = saturatingAdd(
                absorptionDepth, length * safeMaterial.absorption(), MAX_DEPTH);

        float contribution = length * (safeMaterial.mass() + safeMaterial.lowLoss()
                + safeMaterial.midLoss() + safeMaterial.highLoss());
        if (Float.isFinite(contribution) && contribution > dominantContribution) {
            dominantContribution = contribution;
            dominantFamily = safeMaterial.family();
        }
    }

    public boolean isSaturated() {
        return solidLength >= MAX_SOLID_LENGTH
                || (lowDepth >= MAX_DEPTH && midDepth >= MAX_DEPTH && highDepth >= MAX_DEPTH);
    }

    public OcclusionPath build() {
        return new OcclusionPath(
                solidLength >= MIN_SOLID_LENGTH,
                solidLength,
                lowDepth,
                midDepth,
                highDepth,
                absorptionDepth,
                dominantFamily);
    }

    private static float saturatingAdd(float current, float increment, float limit) {
        if (!Float.isFinite(increment) || increment <= 0f) return current;
        return Math.min(limit, current + increment);
    }
}
