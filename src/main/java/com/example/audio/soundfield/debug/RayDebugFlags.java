package com.example.audio.soundfield.debug;

/**
 * Authoritative client ray-debug toggles (engine/tracer must not depend on {@code com.example.client}).
 */
public final class RayDebugFlags {
    public enum Density { SPARSE, FULL }

    private static volatile boolean enabled;
    private static volatile Density density = Density.FULL;

    private RayDebugFlags() {}

    public static boolean isEnabled() {
        return enabled;
    }

    public static void setEnabled(boolean on) {
        enabled = on;
    }

    public static boolean toggle() {
        enabled = !enabled;
        return enabled;
    }

    public static Density getDensity() {
        return density;
    }

    public static void setDensity(Density d) {
        density = d != null ? d : Density.FULL;
    }

    public static boolean isSparse() {
        return density == Density.SPARSE;
    }
}
