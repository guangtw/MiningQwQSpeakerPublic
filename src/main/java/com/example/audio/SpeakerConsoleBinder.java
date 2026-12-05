package com.example.audio;

import net.minecraft.util.math.BlockPos;

import java.util.List;

/**
 * 音箱/巨幕主权：同一维度已加载控制台里，水平距离最近者获胜。
 * 没有扫描半径，也不互斥禁播。
 */
public final class SpeakerConsoleBinder {

    public record Candidate(BlockPos pos, long placementOrder) {
        public Candidate {
            pos = pos != null ? pos.toImmutable() : BlockPos.ORIGIN;
            placementOrder = placementOrder > 0L ? placementOrder : Long.MAX_VALUE;
        }
    }

    private SpeakerConsoleBinder() {
    }

    public static BlockPos pickNearest(BlockPos devicePos, List<Candidate> consoles) {
        if (devicePos == null || consoles == null || consoles.isEmpty()) {
            return null;
        }

        Candidate owner = null;
        long ownerDist = Long.MAX_VALUE;
        for (Candidate candidate : consoles) {
            if (candidate == null || candidate.pos == null) {
                continue;
            }
            long dist = horizontalDistanceSq(devicePos, candidate.pos);
            if (owner == null || dist < ownerDist || (dist == ownerDist && compare(candidate, owner) < 0)) {
                owner = candidate;
                ownerDist = dist;
            }
        }
        return owner != null ? owner.pos : null;
    }

    private static long horizontalDistanceSq(BlockPos a, BlockPos b) {
        long dx = (long) a.getX() - b.getX();
        long dz = (long) a.getZ() - b.getZ();
        return dx * dx + dz * dz;
    }

    private static int compare(Candidate a, Candidate b) {
        int byOrder = Long.compare(a.placementOrder, b.placementOrder);
        if (byOrder != 0) {
            return byOrder;
        }
        int byX = Integer.compare(a.pos.getX(), b.pos.getX());
        if (byX != 0) {
            return byX;
        }
        int byZ = Integer.compare(a.pos.getZ(), b.pos.getZ());
        if (byZ != 0) {
            return byZ;
        }
        return Integer.compare(a.pos.getY(), b.pos.getY());
    }
}
