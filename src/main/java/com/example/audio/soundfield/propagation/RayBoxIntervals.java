package com.example.audio.soundfield.propagation;

import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * 计算有限线段穿过一组轴对齐包围盒的并集长度。
 */
public final class RayBoxIntervals {
    private RayBoxIntervals() {
    }

    public static float totalLength(Vec3d from, Vec3d to, List<Box> boxes) {
        if (!finite(from) || !finite(to) || boxes == null || boxes.isEmpty()) return 0f;
        double dx = to.x - from.x;
        double dy = to.y - from.y;
        double dz = to.z - from.z;
        double rayLength = Math.sqrt(dx * dx + dy * dy + dz * dz);
        if (!Double.isFinite(rayLength) || rayLength <= 0.0) return 0f;

        List<Interval> intervals = new ArrayList<>(boxes.size());
        for (Box box : boxes) {
            Interval interval = intersect(from, dx, dy, dz, box);
            if (interval != null) intervals.add(interval);
        }
        if (intervals.isEmpty()) return 0f;

        intervals.sort(Comparator.comparingDouble(Interval::enter));
        double totalT = 0.0;
        double mergedEnter = intervals.getFirst().enter();
        double mergedExit = intervals.getFirst().exit();
        for (int i = 1; i < intervals.size(); i++) {
            Interval next = intervals.get(i);
            if (next.enter() <= mergedExit) {
                mergedExit = Math.max(mergedExit, next.exit());
            } else {
                totalT += mergedExit - mergedEnter;
                mergedEnter = next.enter();
                mergedExit = next.exit();
            }
        }
        totalT += mergedExit - mergedEnter;
        double total = totalT * rayLength;
        return Double.isFinite(total) && total > 0.0 ? (float) total : 0f;
    }

    private static Interval intersect(Vec3d from, double dx, double dy, double dz, Box box) {
        if (box == null || !finite(box)) return null;
        double[] range = {0.0, 1.0};
        if (!clipAxis(from.x, dx, box.minX, box.maxX, range)
                || !clipAxis(from.y, dy, box.minY, box.maxY, range)
                || !clipAxis(from.z, dz, box.minZ, box.maxZ, range)) {
            return null;
        }
        return range[1] > range[0] ? new Interval(range[0], range[1]) : null;
    }

    private static boolean clipAxis(
            double origin, double delta, double min, double max, double[] range) {
        if (delta == 0.0) return origin >= min && origin <= max;
        double a = (min - origin) / delta;
        double b = (max - origin) / delta;
        double enter = Math.min(a, b);
        double exit = Math.max(a, b);
        range[0] = Math.max(range[0], enter);
        range[1] = Math.min(range[1], exit);
        return range[1] >= range[0];
    }

    private static boolean finite(Vec3d value) {
        return value != null
                && Double.isFinite(value.x)
                && Double.isFinite(value.y)
                && Double.isFinite(value.z);
    }

    private static boolean finite(Box box) {
        return Double.isFinite(box.minX) && Double.isFinite(box.minY)
                && Double.isFinite(box.minZ) && Double.isFinite(box.maxX)
                && Double.isFinite(box.maxY) && Double.isFinite(box.maxZ);
    }

    private record Interval(double enter, double exit) {
    }
}
