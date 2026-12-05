package com.example.audio.soundfield.debug;

public final class RayDebugSegment {
    public enum Kind { AMBIENT, DIRECT }

    private final Kind kind;
    private final double x0, y0, z0, x1, y1, z1;
    private final int bounce;
    private final boolean hit;
    private final boolean visualPass;
    private final boolean occluded;

    public RayDebugSegment(Kind kind, double x0, double y0, double z0,
            double x1, double y1, double z1, int bounce, boolean hit,
            boolean visualPass, boolean occluded) {
        this.kind = kind != null ? kind : Kind.AMBIENT;
        this.x0 = x0; this.y0 = y0; this.z0 = z0;
        this.x1 = x1; this.y1 = y1; this.z1 = z1;
        this.bounce = bounce;
        this.hit = hit;
        this.visualPass = visualPass;
        this.occluded = occluded;
    }

    public static RayDebugSegment ambient(double x0, double y0, double z0,
            double x1, double y1, double z1, int bounce, boolean hit, boolean visualPass) {
        return new RayDebugSegment(Kind.AMBIENT, x0, y0, z0, x1, y1, z1, bounce, hit, visualPass, false);
    }

    public static RayDebugSegment direct(double x0, double y0, double z0,
            double x1, double y1, double z1, boolean occluded) {
        return new RayDebugSegment(Kind.DIRECT, x0, y0, z0, x1, y1, z1, 0, !occluded, false, occluded);
    }

    public Kind kind() { return kind; }
    public double x0() { return x0; }
    public double y0() { return y0; }
    public double z0() { return z0; }
    public double x1() { return x1; }
    public double y1() { return y1; }
    public double z1() { return z1; }
    public int bounce() { return bounce; }
    public boolean hit() { return hit; }
    public boolean visualPass() { return visualPass; }
    public boolean occluded() { return occluded; }
}
