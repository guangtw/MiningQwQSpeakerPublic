package com.example.audio.soundfield.debug;

import java.util.List;

public final class RayDebugSnapshot {
    private final double earX, earY, earZ;
    private final List<RayDebugSegment> segments;
    private final long timeMs;

    public RayDebugSnapshot(double earX, double earY, double earZ,
            List<RayDebugSegment> segments, long timeMs) {
        this.earX = earX;
        this.earY = earY;
        this.earZ = earZ;
        this.segments = segments == null ? List.of() : List.copyOf(segments);
        this.timeMs = timeMs;
    }

    public double earX() { return earX; }
    public double earY() { return earY; }
    public double earZ() { return earZ; }
    public List<RayDebugSegment> segments() { return segments; }
    public long timeMs() { return timeMs; }
    public int size() { return segments.size(); }
}
