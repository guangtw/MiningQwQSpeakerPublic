package com.example.audio.soundfield.debug;

import java.util.ArrayList;
import java.util.List;

public final class RayDebugCollector {
    public static final int DEFAULT_CAP = 8192;

    private final int maxSegments;
    private final List<RayDebugSegment> segments;

    public RayDebugCollector(int maxSegments) {
        this.maxSegments = Math.max(1, maxSegments);
        this.segments = new ArrayList<>(Math.min(256, this.maxSegments));
    }

    public static boolean shouldTraceRay(int rayIndex, int rayCount, boolean sparse) {
        if (!sparse) {
            return true;
        }
        return rayIndex >= 0 && (rayIndex % 4 == 0);
    }

    public static int maxBounceForDensity(boolean sparse, int configMax) {
        int m = Math.max(1, configMax);
        return sparse ? Math.min(3, m) : m;
    }

    public void addAmbient(double x0, double y0, double z0,
            double x1, double y1, double z1, int bounce, boolean hit, boolean visualPass) {
        if (segments.size() >= maxSegments) {
            return;
        }
        segments.add(RayDebugSegment.ambient(x0, y0, z0, x1, y1, z1, bounce, hit, visualPass));
    }

    public void addDirect(double x0, double y0, double z0,
            double x1, double y1, double z1, boolean occluded) {
        if (segments.size() >= maxSegments) {
            return;
        }
        segments.add(RayDebugSegment.direct(x0, y0, z0, x1, y1, z1, occluded));
    }

    public int size() {
        return segments.size();
    }

    public RayDebugSnapshot freeze(double earX, double earY, double earZ) {
        return new RayDebugSnapshot(earX, earY, earZ, segments, System.currentTimeMillis());
    }
}
