package com.example.audio.soundfield.propagation;

import net.minecraft.util.math.Direction;
import net.minecraft.util.math.MathHelper;

import java.util.List;

/**
 * 将命中列表归约为 {@link RoomEstimate}（从 ListenerPathTracer 抽出，便于无世界单测）。
 * 公式语义对齐 Channel RayTraceCalculator。
 */
public final class RoomAccumulator {
    private RoomAccumulator() {
    }

    /**
     * @param smoothedDensity 可读写长度≥1；[0] 为进出平滑 density
     */
    public static RoomEstimate accumulate(
            List<HitPoint> hits,
            int rayAmount,
            int maxBounce,
            int maxDist,
            boolean inWater,
            float earlyJourneyMax,
            float lateJourneyMax,
            int firstMisses,
            int firstHits,
            double firstDistSum,
            float[] smoothedDensity) {
        RoomEstimate room = new RoomEstimate();
        int n = hits != null ? hits.size() : 0;
        int totalRays = Math.max(1, rayAmount * 2);
        float firstHitRate = MathHelper.clamp(firstHits / (float) totalRays, 0f, 1f);
        float firstMissRate = MathHelper.clamp(firstMisses / (float) totalRays, 0f, 1f);
        float meanFreePath = firstHits > 0 ? (float) (firstDistSum / firstHits) : maxDist;

        if (n < 2 && firstHitRate < 0.35f) {
            room.copyFrom(RoomEstimate.outdoorish());
            return room;
        }

        double journeySum = 0;
        double weightTotal = 0;
        double roughnessW = 0;
        double absorptionW = 0;
        double hfW = 0;
        double lateTreble = 0, lateTrebleWeight = 0;
        double distanceSum = 0;

        double earlyGainW = 0;
        int earlyCount = 0;
        double earlyWeight = 0;
        double earlyJourneyW = 0;
        double earlyX = 0, earlyY = 0, earlyZ = 0;

        double lateGainW = 0;
        int lateCount = 0;
        double lateWeight = 0;
        double lateJourneyW = 0;
        double lateX = 0, lateY = 0, lateZ = 0;

        double xEnergy = 0, yEnergy = 0, zEnergy = 0;
        double xDistance = 0, yDistance = 0, zDistance = 0;
        int xCount = 0, yCount = 0, zCount = 0;
        double xDistSq = 0, yDistSq = 0, zDistSq = 0;
        double xRough = 0, yRough = 0, zRough = 0;

        float earlyMax = earlyJourneyMax;
        float lateMax = lateJourneyMax;

        if (hits != null) {
            for (HitPoint h : hits) {
                double w = h.weight();
                if (h.round == 0 && h.distance <= earlyMax && h.face != null) {
                    int face = h.face.ordinal();
                    float energy = (float) (w * (1.0 - h.material.absorption())
                            * (1.0 - 0.5 * h.material.roughness()));
                    room.wallEnergy[face] += energy;
                    room.wallDelaySec[face] += energy * h.distance;
                }
                journeySum += h.journey;
                distanceSum += h.distance;
                weightTotal += w;
                roughnessW += h.material.roughness() * w;
                absorptionW += h.material.absorption() * w;
                hfW += h.material.hfReflect() * w;
                if (h.round > 0) {
                    lateTreble += w * h.trebleSurvival;
                    lateTrebleWeight += w;
                }

                if (h.journey <= earlyMax) {
                    earlyGainW += (1.0 - h.material.absorption()) * w;
                    earlyCount++;
                    earlyJourneyW += h.journey * w;
                    earlyWeight += w;
                    earlyX += h.x * w;
                    earlyY += h.y * w;
                    earlyZ += h.z * w;
                } else if (h.journey <= lateMax) {
                    lateGainW += (1.0 - h.material.absorption()) * w;
                    lateCount++;
                    lateJourneyW += h.journey * w;
                    lateWeight += w;
                    lateX += h.x * w;
                    lateY += h.y * w;
                    lateZ += h.z * w;
                }

                double e = w * (1.0 - h.material.absorption());
                Direction face = h.face;
                if (face != null) {
                    switch (face.getAxis()) {
                        case X -> {
                            xEnergy += e;
                            if (h.round > 0) {
                                xDistance += h.distance;
                                xCount++;
                                xDistSq += h.distance * (double) h.distance;
                                xRough += h.material.roughness();
                            }
                        }
                        case Y -> {
                            yEnergy += e;
                            if (h.round > 0) {
                                yDistance += h.distance;
                                yCount++;
                                yDistSq += h.distance * (double) h.distance;
                                yRough += h.material.roughness();
                            }
                        }
                        case Z -> {
                            zEnergy += e;
                            if (h.round > 0) {
                                zDistance += h.distance;
                                zCount++;
                                zDistSq += h.distance * (double) h.distance;
                                zRough += h.material.roughness();
                            }
                        }
                    }
                }
            }
        }

        if (n <= 0) {
            room.copyFrom(RoomEstimate.outdoorish());
            return room;
        }

        float journeyMean = (float) (journeySum / n);
        double jVar = 0;
        for (HitPoint h : hits) {
            double d = h.journey - journeyMean;
            jVar += d * d;
        }
        float journeyStd = (float) Math.sqrt(jVar / n);
        float dens = smoothedDensity != null && smoothedDensity.length > 0 ? smoothedDensity[0] : 0.3f;
        float targetDensity = MathHelper.clamp(journeyStd / (maxDist / 2f) + (inWater ? 0.6f : 0f), 0f, 1f);
        float delta = MathHelper.clamp(targetDensity - dens, -0.01f, 0.01f);
        dens += delta;
        if (smoothedDensity != null && smoothedDensity.length > 0) {
            smoothedDensity[0] = dens;
        }
        room.density = dens;

        room.diffusion = weightTotal > 0
                ? MathHelper.clamp((float) (roughnessW / weightTotal), 0f, 1f)
                : 0.5f;

        // 空气吸收：短路径仍接近 0.99^j；超长自由程用略陡指数，让巨型洞 HF 更快死
        // （对齐真实大洞穴：HF 先没，LF 尾更「闷」而不是亮盘旋）
        double airBase = meanFreePath > 22f ? 0.985 : 0.99;
        double airHf = Math.pow(airBase, journeyMean);
        room.lateTrebleSurvival = lateTrebleWeight > 0 ? (float) (lateTreble / lateTrebleWeight) : 1f;
        room.hfGain = weightTotal > 0
                ? MathHelper.clamp((float) Math.sqrt(airHf * hfW / weightTotal) * (inWater ? 0.15f : 1f), 0f, 2f)
                : 0.85f;

        float absMean = weightTotal > 0 ? (float) (absorptionW / weightTotal) : 0.05f;
        absMean = MathHelper.clamp(absMean, 0.001f, 0.999f);
        double collisionCount = -6.0 / Math.log10(1.0 - absMean);

        float hitDensity = inWater
                ? 1f
                : MathHelper.clamp(n / Math.max(1f, (float) rayAmount * maxBounce * 2f), 0f, 1f);
        if (firstHitRate >= 0.75f) {
            hitDensity = Math.max(hitDensity, 0.35f + 0.45f * firstHitRate);
        }
        room.hitDensity = hitDensity;
        room.meanFreePath = meanFreePath;
        float openSpace = MathHelper.clamp(firstMissRate * 0.70f + (1f - firstHitRate) * 0.30f, 0f, 1f);
        if (firstHitRate >= 0.72f) {
            openSpace = Math.min(openSpace, 0.40f);
        }
        room.openSpace = openSpace;

        float distanceMean = (float) (distanceSum / n);
        double soundSpeed = inWater ? 1500.0 : 340.0;
        float wallSum = 0f;
        for (float energy : room.wallEnergy) wallSum += energy;
        for (int i = 0; i < room.wallEnergy.length; i++) {
            float energy = room.wallEnergy[i];
            if (energy <= 0f) continue;
            room.wallDelaySec[i] = (float) (2.0 * room.wallDelaySec[i] / (energy * soundSpeed));
            // Absolute first-hit coverage leaves open spaces and sparse/noisy estimates quiet.
            room.wallEnergy[i] = energy / wallSum * firstHitRate;
        }
        // 与 Channel 对齐：用 bounce 间距均值；MFP 仅作弱兜底，避免超大洞把 r 再抬一档
        double distForRt = Math.max(distanceMean, meanFreePath * 0.35f);
        double r = collisionCount * distForRt / soundSpeed * hitDensity;
        // 尺寸抬升要软：大厅感来自早期/拍击 + 适度 RT，而不是 10s+ 恒定能量云
        // mfp 10→~1.0，22→~1.25，40+→~1.45（旧版最高 ~2.8 会把巨型洞打成直升机）
        double sizeBoost = 1.0 + MathHelper.clamp((meanFreePath - 10f) / 48f, 0f, 0.55f) * firstHitRate;
        room.rt60 = (float) MathHelper.clamp(
                (20.0 - 400.0 / (r * sizeBoost + 20.0)) * (inWater ? 3.6 : 1.0),
                0.15, 12.0);
        // 石壁低吸收：只在中等洞体额外抬一点；巨型洞 r 已够长，再乘只会堆稳态嗡鸣
        if (absMean < 0.12f && firstHitRate > 0.65f) {
            float stoneLift = meanFreePath < 18f ? 1.22f
                    : (meanFreePath < 28f ? 1.12f : 1.04f);
            room.rt60 = MathHelper.clamp(room.rt60 * stoneLift, 0.4f, 12f);
        }
        // 超大封闭空间：空气吸收主导高频能量，有效 RT 应软饱和（可闻尾 ≠ 永驻直升机）
        if (meanFreePath > 18f && firstHitRate > 0.55f && !inWater) {
            float mega = MathHelper.clamp((meanFreePath - 18f) / 42f, 0f, 1f);
            // 软顶：mfp~18 不动，mfp~60 把极端 RT 压向 ~5.2s 附近
            float softCap = 7.2f - 2.0f * mega;
            if (room.rt60 > softCap) {
                room.rt60 = softCap + (room.rt60 - softCap) * (0.35f - 0.20f * mega);
            }
            room.rt60 = MathHelper.clamp(room.rt60, 0.4f, 8.5f);
        }

        if (earlyCount > 0 && earlyWeight > 0) {
            room.earlyRefGain = MathHelper.clamp(
                    2f * (float) Math.sqrt(earlyGainW / earlyCount) * hitDensity * (inWater ? 1.2f : 1f),
                    0f, 3.16f);
            double earlyJMean = earlyJourneyW / earlyWeight;
            room.earlyRefDelaySec = (float) (earlyJMean / soundSpeed);
            room.earlyX = earlyX / earlyWeight;
            room.earlyY = earlyY / earlyWeight;
            room.earlyZ = earlyZ / earlyWeight;
        } else {
            room.earlyRefGain = firstHitRate > 0.5f ? 0.15f * hitDensity : 0.03f;
            room.earlyRefDelaySec = MathHelper.clamp(meanFreePath / (float) soundSpeed * 0.35f, 0.006f, 0.08f);
        }

        if (lateCount > 0 && lateWeight > 0) {
            room.lateRefGain = MathHelper.clamp(
                    20f * (float) Math.sqrt(lateGainW / lateCount) * hitDensity,
                    0f, 10f);
            double lateJMean = lateJourneyW / lateWeight;
            room.lateRefDelaySec = Math.max(0.001f, (float) (lateJMean / soundSpeed) - room.earlyRefDelaySec);
            room.lateX = lateX / lateWeight;
            room.lateY = lateY / lateWeight;
            room.lateZ = lateZ / lateWeight;
        } else {
            room.lateRefGain = MathHelper.clamp(0.4f + hitDensity * 2.5f + firstHitRate * 1.5f, 0.1f, 8f);
            room.lateRefDelaySec = MathHelper.clamp(meanFreePath / (float) soundSpeed * 0.5f, 0.015f, 0.14f);
        }

        double eSum = xEnergy + yEnergy + zEnergy;
        if (eSum > 1e-9 && (xCount + yCount + zCount) > 0) {
            double nx = xEnergy / eSum;
            double ny = yEnergy / eSum;
            double nz = zEnergy / eSum;
            double avgX = xCount > 0 ? xDistance / xCount : 0;
            double avgY = yCount > 0 ? yDistance / yCount : 0;
            double avgZ = zCount > 0 ? zDistance / zCount : 0;
            double avgDistance = avgX * nx + avgY * ny + avgZ * nz;
            if (!(avgDistance > 1.0) || Double.isNaN(avgDistance)) {
                avgDistance = meanFreePath * 0.85f;
            }
            room.echoTime = (float) MathHelper.clamp(4.0 * avgDistance / 340.0, 0.020, 0.28);

            double echoDepth = 0;
            if (xCount > 1) {
                double var = xDistSq / xCount - avgX * avgX;
                double cv = Math.sqrt(Math.max(0, var)) / Math.max(1e-3, avgX);
                echoDepth += (1.0 / (1.0 + cv)) * (1.0 - xRough / xCount) * nx;
            }
            if (yCount > 1) {
                double var = yDistSq / yCount - avgY * avgY;
                double cv = Math.sqrt(Math.max(0, var)) / Math.max(1e-3, avgY);
                echoDepth += (1.0 / (1.0 + cv)) * (1.0 - yRough / yCount) * ny;
            }
            if (zCount > 1) {
                double var = zDistSq / zCount - avgZ * avgZ;
                double cv = Math.sqrt(Math.max(0, var)) / Math.max(1e-3, avgZ);
                echoDepth += (1.0 / (1.0 + cv)) * (1.0 - zRough / zCount) * nz;
            }
            if (firstHitRate > 0.7f && meanFreePath > 12f) {
                echoDepth = Math.max(echoDepth, 0.25 + Math.min(0.55, (meanFreePath - 12f) / 40f));
            }
            room.echoDepth = (float) MathHelper.clamp(echoDepth, 0f, 1f);
        } else {
            room.echoTime = MathHelper.clamp(4f * meanFreePath / 340f, 0.020f, 0.28f);
            room.echoDepth = firstHitRate > 0.7f && meanFreePath > 14f
                    ? MathHelper.clamp(0.2f + meanFreePath * 0.012f, 0.2f, 0.85f)
                    : 0.05f;
        }

        room.valid = true;
        room.updatedAtMs = System.currentTimeMillis();
        return room;
    }
}
