package com.example.audio.soundfield.propagation;

import net.minecraft.util.math.Vec3d;

/**
 * 有界的三维 DDA 体素遍历；只描述几何，不读取世界。
 */
public final class VoxelRayWalker {
    private static final double TIE_EPSILON = 1.0e-12;

    private VoxelRayWalker() {
    }

    public static int walk(Vec3d from, Vec3d to, int maxCells, CellVisitor visitor) {
        if (!finite(from) || !finite(to) || maxCells <= 0 || visitor == null) return 0;

        double dx = to.x - from.x;
        double dy = to.y - from.y;
        double dz = to.z - from.z;
        if (!Double.isFinite(dx) || !Double.isFinite(dy) || !Double.isFinite(dz)) return 0;

        int stepX = Double.compare(dx, 0.0);
        int stepY = Double.compare(dy, 0.0);
        int stepZ = Double.compare(dz, 0.0);
        int x = initialCell(from.x, stepX);
        int y = initialCell(from.y, stepY);
        int z = initialCell(from.z, stepZ);

        double tDeltaX = stepX != 0 ? Math.abs(1.0 / dx) : Double.POSITIVE_INFINITY;
        double tDeltaY = stepY != 0 ? Math.abs(1.0 / dy) : Double.POSITIVE_INFINITY;
        double tDeltaZ = stepZ != 0 ? Math.abs(1.0 / dz) : Double.POSITIVE_INFINITY;
        double tMaxX = firstBoundaryT(from.x, dx, x, stepX);
        double tMaxY = firstBoundaryT(from.y, dy, y, stepY);
        double tMaxZ = firstBoundaryT(from.z, dz, z, stepZ);

        int visits = 0;
        while (visits < maxCells) {
            visits++;
            if (!visitor.visit(x, y, z)) break;

            double next = Math.min(tMaxX, Math.min(tMaxY, tMaxZ));
            // t=1 处的新单元只有零长度接触，不应被计为材料段。
            if (!Double.isFinite(next) || next >= 1.0) break;

            if (Math.abs(tMaxX - next) <= TIE_EPSILON) {
                x += stepX;
                tMaxX += tDeltaX;
            }
            if (Math.abs(tMaxY - next) <= TIE_EPSILON) {
                y += stepY;
                tMaxY += tDeltaY;
            }
            if (Math.abs(tMaxZ - next) <= TIE_EPSILON) {
                z += stepZ;
                tMaxZ += tDeltaZ;
            }
        }
        return visits;
    }

    private static int initialCell(double coordinate, int step) {
        int cell = (int) Math.floor(coordinate);
        // 从整数边界向负方向出发时，floor 单元只在 t=0 接触。
        if (step < 0 && coordinate == Math.rint(coordinate)) return cell - 1;
        return cell;
    }

    private static double firstBoundaryT(double origin, double delta, int cell, int step) {
        if (step > 0) return (cell + 1.0 - origin) / delta;
        if (step < 0) return (origin - cell) / -delta;
        return Double.POSITIVE_INFINITY;
    }

    private static boolean finite(Vec3d value) {
        return value != null
                && Double.isFinite(value.x)
                && Double.isFinite(value.y)
                && Double.isFinite(value.z);
    }

    @FunctionalInterface
    public interface CellVisitor {
        boolean visit(int x, int y, int z);
    }
}
