package com.example.audio.soundfield.propagation;

import com.example.audio.soundfield.ListenerState;
import com.example.audio.soundfield.RadiatorState;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;

import java.util.ArrayList;
import java.util.List;

/**
 * 每辐射体直达 + 材料遮挡路径 + 虚源方位（独立实现）。
 */
public final class DirectPathSolver {
    public static final float DISTANCE_COMPENSATE = 2f;

    private DirectPathSolver() {
    }

    public static SourceArrival solve(
            WorldProbe probe,
            ListenerState listener,
            RadiatorState radiator,
            List<HitPoint> envHits,
            boolean inWater) {
        SourceArrival a = new SourceArrival();
        if (listener == null || !listener.valid || radiator == null) {
            a.valid = false;
            return a;
        }

        Vec3d ear = new Vec3d(listener.x, listener.y, listener.z);
        Vec3d src = new Vec3d(radiator.x, radiator.y, radiator.z);
        double dist = ear.distanceTo(src);
        a.distance = (float) dist;

        OcclusionPath path = probe != null
                ? probe.traceOcclusion(src, ear) : OcclusionPath.clear();
        a.occlusionPath = path;
        a.wallThickness = path.solidLength();

        // 演唱会/PA 电平：参考距离衰减（非语音 1/(d-2) 的极陡曲线）。
        // 近场 ≤ ref → ~1；16 格 ≈ 0.5；32 格 ≈ 0.25；并设下限避免“听不到”。
        final float refDist = 8f;
        float distGain = refDist / Math.max(refDist * 0.35f, (float) dist);
        distGain = MathHelper.clamp(distGain, 0.18f, 1.6f);

        // 材料透射稍后结合房间 RT 统一求值；这里仅保留距离和水下直达衰减。
        a.directGain = distGain;
        a.directHf = inWater ? 0.25f : 1f;

        // virtual direction from env hits (first-order visibility)
        VirtualBlend blend = blendVirtual(envHits, probe, src);
        double meanReverbWeight = blend.meanWeight;
        a.tracedSend = pressure(meanReverbWeight);
        Vec3d virtualPos = blend.pos;
        // Compare energies in like units: inverse square path spreading times material transmission.
        double directEnergy = Math.exp(-2.0 * path.midDepth()) / Math.max(1.0, dist * dist);
        double reflectedShare = path.occluded() ? meanReverbWeight / (directEnergy + meanReverbWeight) : 0.0;
        double fx = src.x + reflectedShare * (virtualPos.x - src.x);
        double fy = src.y + reflectedShare * (virtualPos.y - src.y);
        double fz = src.z + reflectedShare * (virtualPos.z - src.z);
        a.virtualX = fx;
        a.virtualY = fy;
        a.virtualZ = fz;

        a.reverbSend = (float) Math.sqrt(Math.min(1.0, 1.0 - Math.pow(0.001, Math.max(0.0, meanReverbWeight))));
        if (inWater) {
            a.reverbSend = MathHelper.clamp(a.reverbSend * 1.3f, 0f, 1f);
        }

        // head-relative azimuth/elevation from virtual position
        double dx = fx - ear.x;
        double dy = fy - ear.y;
        double dz = fz - ear.z;
        float[] azEl = worldToHeadAzEl(dx, dy, dz, listener.yawDeg, listener.pitchDeg);
        a.azimuthRad = azEl[0];
        a.elevationRad = azEl[1];

        a.updatedAtMs = System.currentTimeMillis();
        a.valid = true;
        return a;
    }

    /** Fallback without path-trace hits: pure geometric. */
    public static SourceArrival solveGeometric(ListenerState listener, RadiatorState radiator) {
        SourceArrival a = new SourceArrival();
        if (listener == null || !listener.valid || radiator == null) {
            a.valid = false;
            return a;
        }
        double dx = radiator.x - listener.x;
        double dy = radiator.y - listener.y;
        double dz = radiator.z - listener.z;
        double dist = Math.sqrt(dx * dx + dy * dy + dz * dz);
        a.distance = (float) dist;
        a.wallThickness = 0f;
        a.occlusionPath = OcclusionPath.clear();
        final float refDist = 8f;
        float distGain = refDist / Math.max(refDist * 0.35f, (float) dist);
        a.directGain = MathHelper.clamp(distGain, 0.18f, 1.6f);
        a.directHf = 1f;
        a.reverbSend = 0.25f;
        a.virtualX = radiator.x;
        a.virtualY = radiator.y;
        a.virtualZ = radiator.z;
        float[] azEl = worldToHeadAzEl(dx, dy, dz, listener.yawDeg, listener.pitchDeg);
        a.azimuthRad = azEl[0];
        a.elevationRad = azEl[1];
        a.updatedAtMs = System.currentTimeMillis();
        a.valid = true;
        return a;
    }

    /** Select evenly spaced complete rays once per listener update. Higher orders stay with their first hit. */
    public static List<HitPoint> sourcePaths(List<HitPoint> hits, int limit) {
        if (limit <= 0) return List.of();
        int paths = 0;
        for (HitPoint hit : hits) if (hit.round == 0) paths++;
        if (paths <= limit) return hits;
        List<HitPoint> selected = new ArrayList<>(limit * 4);
        int index = 0;
        int next = 0;
        boolean keep = false;
        for (HitPoint hit : hits) {
            if (hit.round == 0) {
                keep = next < limit && index == (2 * next + 1) * paths / (2 * limit);
                if (keep) next++;
                index++;
            }
            if (keep) selected.add(hit);
        }
        return selected;
    }

    // Match the direct reference pressure at eight blocks. No visible return means zero injection.
    private static float pressure(double meanEnergy) {
        return (float)Math.min(1, 8 * Math.sqrt(Math.max(0, meanEnergy)));
    }

    static float tracedSend(List<HitPoint> hits, RayEnvironment probe, Vec3d source) {
        return pressure(blendVirtual(hits, probe, source).meanWeight);
    }

    private static VirtualBlend blendVirtual(List<HitPoint> hits, RayEnvironment probe, Vec3d sourcePos) {
        VirtualBlend b = new VirtualBlend();
        if (hits == null || hits.isEmpty()) {
            b.pos = sourcePos;
            b.meanWeight = 0;
            return b;
        }
        double wX = 0, wY = 0, wZ = 0, total = 0;
        int sampledPaths = 0;
        int size = hits.size();
        outer:
        for (int i = 0; i < size; i++) {
            HitPoint hp = hits.get(i);
            if (hp.round != 0) {
                continue;
            }
            HitPoint sub = null;
            sampledPaths++;
            double journeyDecay = 1.0 - hp.material.absorption();
            if (probe != null && probe.visibleFromSurface(hp, sourcePos)) {
                sub = hp;
            } else {
                for (int j = 1; j < 5; j++) {
                    if (i + j >= size) {
                        break;
                    }
                    HitPoint p = hits.get(i + j);
                    if (p.round == 0) {
                        continue outer;
                    }
                    journeyDecay *= (1.0 - p.material.absorption());
                    if (probe == null || probe.visibleFromSurface(p, sourcePos)) {
                        sub = p;
                        break;
                    }
                }
                if (sub == null) {
                    continue;
                }
            }
            double distance = sourcePos.distanceTo(new Vec3d(sub.x, sub.y, sub.z));
            double journey = distance + sub.journey;
            double weight = journeyDecay / Math.max(1e-6, journey * journey);
            // weight first-bounce position for direction from ear field
            wX += weight * hp.x;
            wY += weight * hp.y;
            wZ += weight * hp.z;
            total += weight;
        }
        if (total <= 0 || sampledPaths == 0) {
            b.pos = sourcePos;
            b.meanWeight = 0;
            return b;
        }
        b.pos = new Vec3d(wX / total, wY / total, wZ / total);
        b.meanWeight = total / sampledPaths;
        return b;
    }

    /**
     * 世界方向 → 头相对方位/仰角。
     * Minecraft yaw：0 南，+90 西；pitch：+ 向下。
     * 输出 az：0 前，+ 右；el：0 水平，+ 上。
     */
    public static float[] worldToHeadAzEl(double dx, double dy, double dz, float yawDeg, float pitchDeg) {
        // look vector from yaw/pitch
        double yaw = Math.toRadians(yawDeg);
        double pitch = Math.toRadians(pitchDeg);
        // MC: yaw 0 = +Z south? Actually in MC yaw 0 looks south (+Z), yaw 90 looks west (-X)
        double lookX = -Math.sin(yaw) * Math.cos(pitch);
        double lookY = -Math.sin(pitch);
        double lookZ = Math.cos(yaw) * Math.cos(pitch);
        double rightX = -Math.cos(yaw);
        double rightY = 0;
        double rightZ = -Math.sin(yaw);
        // Minecraft world up is right × look for this yaw convention.
        double upX = rightY * lookZ - rightZ * lookY;
        double upY = rightZ * lookX - rightX * lookZ;
        double upZ = rightX * lookY - rightY * lookX;

        double len = Math.sqrt(dx * dx + dy * dy + dz * dz);
        if (len < 1e-8) {
            return new float[]{0f, 0f};
        }
        double nx = dx / len;
        double ny = dy / len;
        double nz = dz / len;

        double f = nx * lookX + ny * lookY + nz * lookZ;
        double r = nx * rightX + ny * rightY + nz * rightZ;
        double u = nx * upX + ny * upY + nz * upZ;

        float az = (float) Math.atan2(r, f);
        float el = (float) Math.atan2(u, Math.sqrt(f * f + r * r));
        return new float[]{az, el};
    }

    private static final class VirtualBlend {
        Vec3d pos = Vec3d.ZERO;
        double meanWeight;
    }
}
