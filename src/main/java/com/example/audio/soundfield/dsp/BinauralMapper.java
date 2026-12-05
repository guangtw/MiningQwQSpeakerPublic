package com.example.audio.soundfield.dsp;

/** Spherical-head timing and upper-band shadow. Low frequencies retain unity gain at both ears. */
public final class BinauralMapper {
    private static final double HEAD_RADIUS_M = 0.0875;
    private static final double SOUND_SPEED = 340.0;

    private BinauralMapper() {}

    /** Outputs high-band L/R amplitude and signed ITD samples. Positive delays the left ear. */
    public static void map(float azRad, float elRad, float sampleRate, float[] out) {
        double horizontal = Math.cos(elRad);
        double lateral = Math.max(-1.0, Math.min(1.0, Math.sin(azRad) * horizontal));
        double incidence = Math.asin(lateral);
        out[2] = (float) ((incidence + lateral) * HEAD_RADIUS_M / SOUND_SPEED * sampleRate);

        // Energy-normalized upper-band ILD, plus a modest common rear/elevation shelf.
        double ratio = Math.pow(10.0, 10.0 * lateral / 20.0);
        double rear = Math.max(0.0, -Math.cos(azRad) * horizontal);
        double shelf = 1.0 - 0.20 * rear + 0.07 * Math.sin(elRad);
        out[0] = (float) (shelf * Math.sqrt(2.0 / (1.0 + ratio * ratio)));
        out[1] = (float) (out[0] * ratio);
    }
}
