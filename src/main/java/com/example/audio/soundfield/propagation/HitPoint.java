package com.example.audio.soundfield.propagation;

import net.minecraft.util.math.Direction;

/** 路径追踪命中点（环境场）。 */
public final class HitPoint {
    public final int round;
    public final double x, y, z;
    public final float journey;
    public final float distance;
    public final AcousticMaterial material;
    public final Direction face;
    /** Upper-band amplitude relative to midband, accumulated along this actual ray. */
    public final float trebleSurvival;

    public HitPoint(int round, double x, double y, double z, float journey, float distance,
            AcousticMaterial material, Direction face) {
        this(round, x, y, z, journey, distance, material, face, 1f);
    }

    public HitPoint(int round, double x, double y, double z, float journey, float distance,
            AcousticMaterial material, Direction face, float trebleSurvival) {
        this.trebleSurvival = trebleSurvival;
        this.round = round;
        this.x = x;
        this.y = y;
        this.z = z;
        this.journey = journey;
        this.distance = distance;
        this.material = material != null ? material : AcousticMaterial.NEUTRAL;
        this.face = face != null ? face : Direction.UP;
    }

    public double weight() {
        float j = Math.max(1f, journey);
        return 1.0 / (j * j);
    }
}
