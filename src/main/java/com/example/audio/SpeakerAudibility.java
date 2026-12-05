package com.example.audio;

/** Listener-distance gain shared by propagation culling and both DSP feeds. */
public final class SpeakerAudibility {
    public static final int DELIVERY_RADIUS = 128;
    private static final double OUTER_FADE_START = 96.0;

    private SpeakerAudibility() {}

    public static float rangeGain(double distance, double configuredRange) {
        if (!Double.isFinite(distance) || distance >= DELIVERY_RADIUS) return 0f;
        double range = configuredRange > 0 ? configuredRange : 32.0;
        double over = Math.max(0.0, distance - range) / Math.max(8.0, 0.65 * range);
        double denominator = 1.0 + over * over;
        double gain = 1.0 / (denominator * denominator);
        if (distance > OUTER_FADE_START) {
            // Both gain and slope approach zero before the existing playback delivery boundary.
            double t = (DELIVERY_RADIUS - distance) / (DELIVERY_RADIUS - OUTER_FADE_START);
            gain *= t * t * t * (10.0 + t * (-15.0 + 6.0 * t));
        }
        return (float) gain;
    }
}
