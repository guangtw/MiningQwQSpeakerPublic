package com.example.audio.soundfield.propagation;

import com.example.audio.soundfield.SoundfieldConfig;
import com.example.audio.soundfield.debug.RayDebugCollector;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;

/**
 * 听者中心路径追踪：斐波那契球分布、双趟 clip、镜面弹射。
 * <p>
 * <b>客户端线程</b>：ClientWorld / 区块数据非线程安全。旧实现用后台线程 raycast，
 * 会在移动或退档时与区块卸载竞争。追踪由 {@code MinecraftClient.execute} 调度，
 * 此处禁止再扇出任何世界访问。
 */
public final class ListenerPathTracer {
    private static final Logger LOGGER = LoggerFactory.getLogger(ListenerPathTracer.class);
    private static final double GOLDEN_ANGLE = Math.PI * (3.0 - Math.sqrt(5.0));

    private final SoundfieldConfig config;
    private List<Vec3d> collisionDirections = List.of();
    private List<Vec3d> visualDirections = List.of();

    /** 平滑后的 density（与 Channel 类似的小步平滑）。 */
    private float smoothedDensity = 0.3f;

    public ListenerPathTracer(SoundfieldConfig config) {
        this.config = config != null ? config : SoundfieldConfig.defaults();
    }

    public void shutdown() {
        // 无线程池可关；保留 API 兼容
    }

    public RoomEstimate trace(WorldProbe probe, double earX, double earY, double earZ) {
        TraceResult tr = traceFull(probe, earX, earY, earZ);
        return tr.room;
    }

    /** 返回房间估计与 HitPoint 列表（供虚源计算）。 */
    public List<HitPoint> traceHits(WorldProbe probe, double earX, double earY, double earZ) {
        return traceFull(probe, earX, earY, earZ).hits;
    }

    public TraceResult traceFull(WorldProbe probe, double earX, double earY, double earZ) {
        return traceFull(probe, earX, earY, earZ, null, false);
    }

    /**
     * Full path trace. Audio physics always uses the full ray set and config {@code maxBounce}.
     * When {@code debug != null}, optional segment recording may be sparsified for visualization only
     * (selected rays + bounce cap); non-selected rays still cast fully for RoomEstimate/hits.
     */
    public TraceResult traceFull(WorldProbe probe, double earX, double earY, double earZ,
            RayDebugCollector debug, boolean sparse) {
        return traceFull(probe, earX, earY, earZ, debug, sparse,
                config.quality.rayCount, config.quality.maxBounce, config.quality.maxDistance);
    }

    /**
     * 使用调用方在一次传播更新开始时冻结的预算，保证运行时切换模式不会产生半次高、半次低的追踪。
     */
    public TraceResult traceFull(WorldProbe probe, double earX, double earY, double earZ,
            RayDebugCollector debug, boolean sparse, int requestedRays, int requestedMaxBounce,
            int requestedMaxDistance) {
        TraceResult tr = new TraceResult();
        tr.room = new RoomEstimate();
        tr.hits = List.of();
        if (probe == null || !probe.isReady()) {
            tr.room.copyFrom(RoomEstimate.outdoorish());
            return tr;
        }

        int rays = Math.max(1, requestedRays);
        int maxBounce = Math.max(1, requestedMaxBounce);
        int maxDist = Math.max(1, requestedMaxDistance);
        boolean inWater;
        try {
            inWater = probe.inFluidAt(new Vec3d(earX, earY, earZ));
        } catch (Throwable t) {
            tr.room.copyFrom(RoomEstimate.outdoorish());
            return tr;
        }
        Vec3d ear = new Vec3d(earX, earY, earZ);

        List<HitPoint> hits = new ArrayList<>(Math.max(64, rays * maxBounce));
        if (collisionDirections.size() != rays) {
            collisionDirections = generateFibonacci(rays, 0.0);
            visualDirections = generateFibonacci(rays, 0.5);
        }
        int[] firstStats = new int[2]; // [0]=misses [1]=hits
        double[] firstDistSum = new double[1];

        // Sparse density is visualization only: always cast full maxBounce for audio.
        int recordBounceCap = debug != null
                ? RayDebugCollector.maxBounceForDensity(sparse, maxBounce)
                : 0;

        // 顺序执行：同一 ClientWorld 禁止并行 raycast
        try {
            for (int i = 0; i < collisionDirections.size(); i++) {
                RayDebugCollector rayDebug = debug;
                if (debug != null && !RayDebugCollector.shouldTraceRay(i, rays, sparse)) {
                    rayDebug = null; // no segment write; full physics cast
                }
                castOne(probe, ear, collisionDirections.get(i), maxBounce, maxDist, WorldProbe.ShapeMode.COLLISION, inWater, hits,
                        firstStats, firstDistSum, rayDebug, false, recordBounceCap);
            }
            for (int i = 0; i < visualDirections.size(); i++) {
                RayDebugCollector rayDebug = debug;
                if (debug != null && !RayDebugCollector.shouldTraceRay(i, rays, sparse)) {
                    rayDebug = null;
                }
                castOne(probe, ear, visualDirections.get(i), maxBounce, maxDist, WorldProbe.ShapeMode.VISUAL, inWater, hits,
                        firstStats, firstDistSum, rayDebug, true, recordBounceCap);
            }
        } catch (Throwable t) {
            LOGGER.error("[ListenerPathTracer] raycast aborted: " + t);
            if (hits.isEmpty()) {
                tr.room.copyFrom(RoomEstimate.outdoorish());
                return tr;
            }
        }

        float[] dens = new float[]{smoothedDensity};
        RoomEstimate estimated = RoomAccumulator.accumulate(
                hits, rays, maxBounce, maxDist, inWater,
                config.earlyJourneyMax, config.lateJourneyMax,
                firstStats[0], firstStats[1], firstDistSum[0], dens);
        smoothedDensity = dens[0];
        tr.room.copyFrom(estimated);
        tr.hits = List.copyOf(hits);
        return tr;
    }

    public static final class TraceResult {
        public RoomEstimate room;
        public List<HitPoint> hits;
    }

    /**
     * @param missHitOut [0]=首跳 miss 数增量, [1]=首跳 hit 数增量（可为 null）
     * @param firstDistAcc 首跳距离累加（可为 null）
     * @param debug optional segment collector; null = no debug allocation/recording
     * @param visualPass true for VISUAL shape pass, false for COLLISION
     * @param recordBounceCap only record segments for rounds {@code < recordBounceCap}
     */
    private void castOne(
            WorldProbe probe,
            Vec3d ear,
            Vec3d initialDir,
            int maxBounce,
            int maxDist,
            WorldProbe.ShapeMode mode,
            boolean inWater,
            List<HitPoint> out,
            int[] missHitOut,
            double[] firstDistAcc,
            RayDebugCollector debug,
            boolean visualPass,
            int recordBounceCap) {
        double dx = initialDir.x;
        double dy = initialDir.y;
        double dz = initialDir.z;
        Vec3d start = ear;
        float journey = 0f;
        float trebleSurvival = 1f;

        for (int round = 0; round < maxBounce; round++) {
            if (journey >= maxDist) {
                break;
            }
            double remaining = maxDist - journey;
            Vec3d end = start.add(dx * remaining, dy * remaining, dz * remaining);
            BlockHitResult hit;
            try {
                hit = probe.clipBlocks(start, end, mode);
            } catch (Throwable t) {
                if (round == 0 && missHitOut != null) {
                    missHitOut[0]++;
                }
                break;
            }
            if (hit.getType() == HitResult.Type.MISS) {
                if (round == 0 && missHitOut != null) {
                    missHitOut[0]++;
                }
                if (debug != null && round < recordBounceCap) {
                    double remain = Math.max(0.0, maxDist - journey);
                    Vec3d endMiss = start.add(dx * remain, dy * remain, dz * remain);
                    debug.addAmbient(start.x, start.y, start.z, endMiss.x, endMiss.y, endMiss.z,
                            round, false, visualPass);
                }
                break;
            }
            Vec3d hitPos = hit.getPos();
            float distance = (float) hitPos.distanceTo(start);
            if (distance <= 1e-4f) {
                break;
            }
            if (round == 0) {
                if (missHitOut != null) {
                    missHitOut[1]++;
                }
                if (firstDistAcc != null) {
                    firstDistAcc[0] += distance;
                }
            }
            journey += distance;
            if (debug != null && round < recordBounceCap) {
                debug.addAmbient(start.x, start.y, start.z, hitPos.x, hitPos.y, hitPos.z,
                        round, true, visualPass);
            }
            AcousticMaterial material;
            try {
                material = probe.materialAt(hit.getBlockPos());
            } catch (Throwable t) {
                material = AcousticMaterial.NEUTRAL;
            }
            // Material profiles are relative spectral weights. Air loss here is a game-scale
            // approximation for the upper octave, not a humidity/temperature measurement.
            trebleSurvival *= Math.min(1f, material.hfReflect()) / (1f + 0.002f * distance);
            out.add(new HitPoint(round, hitPos.x, hitPos.y, hitPos.z, journey, distance, material, hit.getSide(),
                    trebleSurvival));

            // axis-aligned mirror bounce
            Direction side = hit.getSide();
            if (side == Direction.UP || side == Direction.DOWN) {
                dy = -dy;
            } else if (side == Direction.NORTH || side == Direction.SOUTH) {
                dz = -dz;
            } else {
                dx = -dx;
            }
            start = hitPos.add(0.001 * side.getOffsetX(), 0.001 * side.getOffsetY(),
                    0.001 * side.getOffsetZ());
        }
    }

    /** Samples equal-height bands, rotating the horizontal direction by one golden angle per band. */
    public static List<Vec3d> generateFibonacci(int count, double offset) {
        int samples = Math.max(1, count);
        double lastBand = Math.max(1e-6, samples - 1.0 + offset);
        double turnCos = Math.cos(GOLDEN_ANGLE);
        double turnSin = Math.sin(GOLDEN_ANGLE);
        double horizontalX = Math.cos(offset * GOLDEN_ANGLE);
        double horizontalZ = Math.sin(offset * GOLDEN_ANGLE);
        List<Vec3d> directions = new ArrayList<>(samples);
        for (int band = 0; band < samples; band++) {
            double height = 1.0 - 2.0 * (band + offset) / lastBand;
            double radius = Math.sqrt(Math.max(0.0, (1.0 - height) * (1.0 + height)));
            directions.add(new Vec3d(radius * horizontalX, height, radius * horizontalZ));
            double rotatedX = horizontalX * turnCos - horizontalZ * turnSin;
            horizontalZ = horizontalX * turnSin + horizontalZ * turnCos;
            horizontalX = rotatedX;
        }
        return directions;
    }
}
