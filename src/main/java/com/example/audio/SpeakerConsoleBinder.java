package com.example.audio;

import net.minecraft.util.math.BlockPos;

import java.util.List;

/**
 * 同一维度已加载控制台中，音箱按三维距离选择，巨幕按水平距离选择。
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

    public static BlockPos pickNearest(BlockPos screenPos, List<Candidate> consoles) {
        return pickNearest(screenPos, consoles, false);
    }

    public static BlockPos pickNearestSpeaker(BlockPos speakerPos, List<Candidate> consoles) {
        return pickNearest(speakerPos, consoles, true);
    }

    private static BlockPos pickNearest(BlockPos devicePos, List<Candidate> consoles, boolean includeHeight) {
        if (devicePos == null || consoles == null || consoles.isEmpty()) {
            return null;
        }

        Candidate owner = null;
        long ownerDist = Long.MAX_VALUE;
        for (Candidate candidate : consoles) {
            if (candidate == null || candidate.pos == null) {
                continue;
            }
            long dist = distanceSq(devicePos, candidate.pos, includeHeight);
            if (owner == null || dist < ownerDist || (dist == ownerDist && compare(candidate, owner) < 0)) {
                owner = candidate;
                ownerDist = dist;
            }
        }
        return owner != null ? owner.pos : null;
    }

    private static long distanceSq(BlockPos a, BlockPos b, boolean includeHeight) {
        long dx = (long) a.getX() - b.getX();
        long dz = (long) a.getZ() - b.getZ();
        long dy = includeHeight ? (long) a.getY() - b.getY() : 0L;
        return dx * dx + dy * dy + dz * dz;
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
