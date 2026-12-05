package com.example.audio.soundfield.propagation;

/**
 * 与几何无关的不可变声学材料配置。
 */
public record AcousticMaterial(
        Family family,
        float absorption,
        float roughness,
        float hfReflect,
        float mass,
        float lowLoss,
        float midLoss,
        float highLoss) {

    public enum Family {
        NEUTRAL("neutral"),
        DENSE_CRYSTAL("crystal"),
        VOLCANIC_ROCK("volcanic"),
        METAL("metal"),
        GLASS_ICE("glass_ice"),
        HARD_STONE("stone"),
        MASONRY("masonry"),
        POROUS_STONE("porous_stone"),
        WOOD("wood"),
        BAMBOO("bamboo"),
        WOOL("wool"),
        GRANULAR("granular"),
        VEGETATION("vegetation"),
        SNOW_SPONGE("snow_sponge"),
        ELASTIC("elastic");

        private final String id;

        Family(String id) {
            this.id = id;
        }

        public String id() {
            return id;
        }
    }

    public static final AcousticMaterial NEUTRAL = new AcousticMaterial(
            Family.NEUTRAL, 0.05f, 0.50f, 0.80f,
            0.60f, 0.50f, 0.90f, 0.70f);

    public AcousticMaterial {
        family = family != null ? family : Family.NEUTRAL;
        absorption = finiteClamp(absorption, 0f, 0.999f, 0.05f);
        roughness = finiteClamp(roughness, 0f, 1f, 0.50f);
        hfReflect = finiteClamp(hfReflect, 0f, 1.20f, 0.80f);
        mass = finiteClamp(mass, 0f, 2f, 0.60f);
        lowLoss = finiteClamp(lowLoss, 0f, 4f, 0.50f);
        midLoss = finiteClamp(midLoss, 0f, 4f, 0.90f);
        highLoss = finiteClamp(highLoss, 0f, 4f, 0.70f);
    }

    private static float finiteClamp(float value, float min, float max, float fallback) {
        return Math.max(min, Math.min(max, Float.isFinite(value) ? value : fallback));
    }
}
