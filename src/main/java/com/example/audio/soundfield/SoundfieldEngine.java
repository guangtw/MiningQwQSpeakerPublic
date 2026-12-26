package com.example.audio.soundfield;

import com.example.audio.SoundProfile;
import com.example.audio.SpeakerAudibility;
import com.example.audio.SpeakerChannelMode;
import com.example.audio.soundfield.debug.RayDebugCollector;
import com.example.audio.soundfield.debug.RayDebugFlags;
import com.example.audio.soundfield.debug.RayDebugSnapshot;
import com.example.audio.soundfield.dsp.RadiationPattern;
import com.example.audio.soundfield.propagation.DirectPathSolver;
import com.example.audio.soundfield.propagation.HitPoint;
import com.example.audio.soundfield.propagation.ListenerPathTracer;
import com.example.audio.soundfield.propagation.OcclusionPath;
import com.example.audio.soundfield.propagation.RoomEstimate;
import com.example.audio.soundfield.propagation.RoomSemantics;
import com.example.audio.soundfield.propagation.SourceArrival;
import com.example.audio.soundfield.propagation.WallTransmission;
import com.example.audio.soundfield.propagation.WorldProbe;
import com.example.audio.soundfield.propagation.WallReturnSolver;
import com.example.audio.soundfield.render.ParameterBank;
import com.example.audio.soundfield.render.SoundfieldRenderer;
import com.example.block.LineArrayPose;
import com.example.client.ClientPerformanceConfig;
import com.example.client.ClientPerformanceMode;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 声场引擎：辐射体/传播调度 + <b>唯一</b>{@link SoundfieldPipeline}。
 * <p>
 * 音乐会出声只走这一套，无第二架构、无双开设备。
 */
public final class SoundfieldEngine {
    private static final Logger LOGGER = LoggerFactory.getLogger(SoundfieldEngine.class);
    private static volatile SoundfieldEngine INSTANCE;

    private final SoundfieldConfig config = SoundfieldConfig.get();
    private final ParameterBank bank = new ParameterBank();
    private final SoundfieldPipeline pipeline = new SoundfieldPipeline(config, bank);
    private final ListenerState listener = new ListenerState();
    private final Map<BlockPos, RadiatorState> radiators = new ConcurrentHashMap<>();
    private final ListenerPathTracer pathTracer = new ListenerPathTracer(config);

    private final AtomicBoolean propagationRunning = new AtomicBoolean(false);
    private static final int MIX_BLOCK_FRAMES = 512;
    private final Object mixWake = new Object();
    private volatile SoundfieldMixCoordinator mixCoordinator;
    private volatile Thread mixWorker;
    private volatile long lastEnvUpdateMs;
    private volatile List<HitPoint> lastHits = List.of();
    private volatile RoomEstimate lastRoom = RoomEstimate.outdoorish();
    /** 对路径追踪结果做时间平滑，避免 500ms 阶跃 → 湿声硬切 */
    private final RoomEstimate smoothedRoom = RoomEstimate.outdoorish();
    private long lastRoomBlendMs;
    private volatile boolean sessionOpen;
    private volatile RayDebugSnapshot lastRayDebug;

    private SoundfieldEngine() {
        bank.publish(lastRoom, new ParameterBank.RadiatorParams[0]);
    }

    public static SoundfieldEngine get() {
        SoundfieldEngine existing = INSTANCE;
        if (existing == null) {
            synchronized (SoundfieldEngine.class) {
                existing = INSTANCE;
                if (existing == null) {
                    INSTANCE = existing = new SoundfieldEngine();
                }
            }
        }
        return existing;
    }

    public static void endSessionIfPresent(SoundfieldMixCoordinator.Handle handle) {
        SoundfieldEngine engine = INSTANCE;
        if (engine != null && handle != null) engine.endSession(handle);
    }

    public SoundfieldConfig config() {
        return config;
    }

    public SoundfieldPipeline pipeline() {
        return pipeline;
    }

    public ListenerState listener() {
        return listener;
    }

    public void setListener(double x, double y, double z, float yawDeg, float pitchDeg) {
        listener.set(x, y, z, yawDeg, pitchDeg);
    }

    public void upsertRadiator(
            BlockPos pos,
            double x, double y, double z,
            Direction facing,
            RadiatorRole role,
            int volume,
            int range,
            int delayMs,
            SpeakerChannelMode channelMode,
            SoundProfile profile) {
        upsertRadiator(pos, x, y, z, facing, role, volume, range, delayMs, channelMode, profile, null, 0);
    }

    public void upsertRadiator(
            BlockPos pos,
            double x, double y, double z,
            Direction facing,
            RadiatorRole role,
            int volume,
            int range,
            int delayMs,
            SpeakerChannelMode channelMode,
            SoundProfile profile, BlockPos owner, int arrayLayer) {
        if (pos == null) {
            return;
        }
        RadiatorState st = radiators.computeIfAbsent(pos, RadiatorState::new);
        st.owner = owner;
        st.arrayLayer = arrayLayer;
        st.updatePose(x, y, z, facing);
        st.updateParams(role, volume, range, delayMs, channelMode, profile);
        st.active = true;
    }

    public void removeRadiator(BlockPos pos) {
        if (pos == null) {
            return;
        }
        RadiatorState st = radiators.get(pos);
        if (st != null) {
            st.active = false;
        }
        radiators.remove(pos);
        // 立即从混音快照摘掉，避免 500ms 传播周期内的幽灵满增益 + 随后硬切声像
        bank.dropRadiator(pos);
        // 尽快重算舞台中心 / stereoFeed（不阻塞拆除路径）
        requestPropagation(true);
    }

    public void clearRadiators() {
        radiators.clear();
        bank.publish(null, new ParameterBank.RadiatorParams[0]);
    }

    public SoundfieldMixCoordinator.Handle beginSession(BlockPos owner,float sampleRate) {
        return begin(owner,sampleRate,Input.PROGRAM);
    }

    public SoundfieldMixCoordinator.Handle beginMicrophone(BlockPos owner) {
        return begin(owner,48000,Input.VOICE);
    }

    public SoundfieldMixCoordinator.Handle beginScreening(BlockPos owner) {
        return begin(owner,48000,Input.FILM);
    }

    private enum Input { PROGRAM, VOICE, FILM }

    private synchronized SoundfieldMixCoordinator.Handle begin(BlockPos owner,float sampleRate,Input input) {
        if (mixCoordinator == null || mixCoordinator.activeCount() == 0) {
            int capacity = Math.max(2048, Math.round(sampleRate * 0.25f));
            mixCoordinator = new SoundfieldMixCoordinator(sampleRate, capacity);
        }
        SoundfieldMixCoordinator.Handle handle = switch (input) {
            case PROGRAM -> mixCoordinator.open(owner, sampleRate);
            case VOICE -> mixCoordinator.openMicrophone(owner);
            case FILM -> mixCoordinator.openScreening(owner);
        };
        if (mixWorker == null || !mixWorker.isAlive()) {
            mixWorker = new Thread(this::runMixWorker, "SoundfieldOutput");
            mixWorker.setDaemon(true);
            mixWorker.start();
        }
        wakeMixer();
        return handle;
    }

    public int queuedMs(SoundfieldMixCoordinator.Handle handle) {
        var mix = mixCoordinator;
        int input = mix == null ? -1 : mix.pendingMs(handle);
        return input < 0 ? -1 : input + pipeline.queuedMs();
    }

    public void endSession(SoundfieldMixCoordinator.Handle handle) {
        SoundfieldMixCoordinator mix = mixCoordinator;
        if (mix != null) mix.close(handle);
        wakeMixer();
    }

    public void endAllSessions() {
        SoundfieldMixCoordinator mix = mixCoordinator;
        if (mix != null) mix.clear();
        clearRadiators();
        listener.valid = false;
        smoothedRoom.valid = false;
        lastRoomBlendMs = 0L;
        pipeline.end();
        sessionOpen = false;
        clearRayDebug();
        wakeMixer();
    }

    /** Latest frozen ray-debug snapshot from propagation; may be null. */
    public RayDebugSnapshot rayDebugSnapshot() {
        return lastRayDebug;
    }

    public void clearRayDebug() {
        lastRayDebug = null;
    }

    /** 暂停/恢复时排空 JavaSound 缓冲（音乐会音频线程调用）。 */
    public void flushPlayback() {
        SoundfieldMixCoordinator mix = mixCoordinator;
        if (mix != null && mix.activeCount() > 1) {
            return;
        }
        try {
            pipeline.flushPlayback();
        } catch (Throwable t) {
            LOGGER.error("[SoundfieldEngine] flushPlayback: " + t.getClass().getSimpleName());
        }
    }

    public void pauseSession(SoundfieldMixCoordinator.Handle handle) {
        SoundfieldMixCoordinator mix = mixCoordinator;
        if (mix != null) mix.pause(handle);
        wakeMixer();
    }

    public void resumeSession(SoundfieldMixCoordinator.Handle handle) {
        SoundfieldMixCoordinator mix = mixCoordinator;
        if (mix != null) mix.resume(handle);
        wakeMixer();
    }

    public void processPcm(SoundfieldMixCoordinator.Handle handle, byte[] pcm, int frames, Set<BlockPos> voices) {
        SoundfieldMixCoordinator mix = mixCoordinator;
        if (mix != null) mix.submit(handle, pcm, frames, voices);
        if (sessionOpen) maybeSchedulePropagation();
        wakeMixer();
    }

    private void wakeMixer() {
        synchronized (mixWake) { mixWake.notifyAll(); }
    }

    private void waitForMixer(long millis) {
        synchronized (mixWake) {
            try { mixWake.wait(millis); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        }
    }

    // Submitting PCM normally wakes the worker on every block. Never let
    // those notifications turn an unplugged device into an open/close loop.
    private void waitForDevice(SoundfieldMixCoordinator mix) {
        long start=System.nanoTime();
        synchronized (mixWake) {
            while (mixCoordinator==mix && !Thread.currentThread().isInterrupted()) {
                long remaining=500_000_000L-(System.nanoTime()-start);
                if (remaining<=0) return;
                waitForMixer((remaining+999_999)/1_000_000);
            }
        }
    }

    private void runMixWorker() {
        float openedRate = 0f;
        SoundfieldMixCoordinator openedMix = null;
        boolean primed = false;
        long primeDeadlineNs = 0L;
        while (!Thread.currentThread().isInterrupted()) {
            SoundfieldMixCoordinator mix = mixCoordinator;
            if (mix == null || mix.activeCount() == 0) {
                if (pipeline.isSessionOpen()) pipeline.end();
                sessionOpen = false;
                openedMix = null;
                openedRate = 0f;
                primed = false;
                clearRayDebug();
                // An input can arrive during teardown, before we start waiting.
                synchronized (mixWake) {
                    if (mixCoordinator == mix && (mix == null || mix.activeCount() == 0))
                        waitForMixer(1000L);
                }
                continue;
            }
            if (!pipeline.isSessionOpen() || openedRate != mix.outputRate() || openedMix != mix) {
                boolean active = openedMix == mix ?
                        mix.restoreOutput(SoundfieldPipeline::chooseOutputRate) :
                        mix.prepareOutput(SoundfieldPipeline::chooseOutputRate);
                if (!active || mixCoordinator != mix) continue;
                pipeline.begin(mix.outputRate(), 2);
                if (!pipeline.isSessionOpen()) {
                    sessionOpen = false;
                    waitForDevice(mix);
                    continue;
                }
                if (mixCoordinator != mix || mix.activeCount() == 0) {
                    pipeline.end();
                    sessionOpen = false;
                    continue;
                }
                openedMix = mix;
                openedRate = mix.outputRate();
                primed = false;
                primeDeadlineNs = System.nanoTime() + 120_000_000L;
                sessionOpen = true;
                lastEnvUpdateMs = 0L;
                requestPropagation(true);
                LOGGER.info("[SoundfieldEngine] output sr={} radiators={}", openedRate, radiators.size());
            }
            if (!primed) {
                if (!mix.hasBufferedAudio(1024) && System.nanoTime() < primeDeadlineNs) {
                    waitForMixer(3L);
                    continue;
                }
                primed = true;
            }
            try {
                List<SoundfieldRenderer.PcmBus> buses = mix.render(MIX_BLOCK_FRAMES);
                if (buses.isEmpty()) {
                    buses = List.of(new SoundfieldRenderer.PcmBus(new byte[MIX_BLOCK_FRAMES * 4], Set.of()));
                }
                pipeline.processBuses(buses, MIX_BLOCK_FRAMES, listener);
                if (!pipeline.isSessionOpen()) {
                    sessionOpen = false;
                    waitForDevice(mix);
                    continue;
                }
            } catch (Throwable t) {
                LOGGER.error("[SoundfieldEngine] output failed; retrying ({})", t.getClass().getSimpleName());
                pipeline.end();
                sessionOpen = false;
                waitForDevice(mix);
            }
            waitForMixer(1L);
        }
    }

    public void clientTick() {
        // 无音乐会会话时不做路径追踪：避免进档后空闲射线拖垮主线程/与存盘抢资源
        if (!sessionOpen) {
            return;
        }
        maybeSchedulePropagation();
    }

    public void renderTick() {
        if (!sessionOpen) {
            return;
        }
        MinecraftClient client = MinecraftClient.getInstance();
        if (client == null || client.player == null) {
            return;
        }
        var p = client.player;
        setListener(p.getX(), p.getEyeY(), p.getZ(), p.getYaw(), p.getPitch());
    }

    public String debugLine() {
        return pipeline.debugLine();
    }

    private void maybeSchedulePropagation() {
        if (!config.pathTraceEnabled && radiators.isEmpty()) {
            return;
        }
        long now = System.currentTimeMillis();
        if (now - lastEnvUpdateMs < effectiveEnvironmentUpdateIntervalMs()) {
            return;
        }
        requestPropagation(false);
    }

    private void requestPropagation(boolean force) {
        if (!propagationRunning.compareAndSet(false, true)) {
            return;
        }
        long now = System.currentTimeMillis();
        if (!force && now - lastEnvUpdateMs < effectiveEnvironmentUpdateIntervalMs()) {
            propagationRunning.set(false);
            return;
        }
        lastEnvUpdateMs = now;
        MinecraftClient client = MinecraftClient.getInstance();
        if (client == null) {
            propagationRunning.set(false);
            return;
        }
        // ClientWorld、碰撞形状和方块状态只允许在 Minecraft 客户端线程读取。
        // AtomicBoolean 合并音频线程/客户端 tick 同时发起的请求，避免任务堆积。
        client.execute(() -> {
            try {
                runPropagation();
            } catch (Throwable t) {
                LOGGER.error("[SoundfieldEngine] propagation error: " + t.getClass().getSimpleName());
            } finally {
                propagationRunning.set(false);
            }
        });
    }

    private void runPropagation() {
        MinecraftClient client = MinecraftClient.getInstance();
        // 防御性门禁：未来调用方绕过 requestPropagation 时也不得越线程读世界。
        if (client == null || !client.isOnThread() || !sessionOpen || client.world == null) {
            lastRayDebug = null;
            return;
        }
        try {
            if (client.getServer() != null && client.getServer().isStopping()) {
                return;
            }
        } catch (Throwable ignored) {
            return;
        }
        ClientWorld world = client.world;
        // 一次传播使用一份冻结预算；切换模式从下一次更新完整生效。
        ClientPerformanceMode performanceMode = ClientPerformanceConfig.mode();
        ListenerState lis = new ListenerState();
        lis.copyFrom(listener);
        if (!lis.valid && client.player != null) {
            var p = client.player;
            lis.set(p.getX(), p.getEyeY(), p.getZ(), p.getYaw(), p.getPitch());
        }

        RayDebugCollector collector = null;
        if (RayDebugFlags.isEnabled()) {
            collector = new RayDebugCollector(RayDebugCollector.DEFAULT_CAP);
        }
        boolean sparse = RayDebugFlags.isSparse();

        RoomEstimate room;
        List<HitPoint> hits = List.of();
        WorldProbe probe = world != null ? new WorldProbe(world) : null;
        boolean inWater = probe != null && probe.inFluidAt(new Vec3d(lis.x, lis.y, lis.z));

        if (config.pathTraceEnabled && probe != null && probe.isReady() && lis.valid) {
            HitsAndRoom hr = traceWithHits(probe, lis.x, lis.y, lis.z, collector, sparse, performanceMode);
            room = hr.room;
            hits = hr.hits;
        } else {
            room = RoomEstimate.outdoorish();
        }
        // 500ms 追踪结果 → 约 0.9s 时间常数平滑发布，移动时湿声连续过渡
        long blendNow = System.currentTimeMillis();
        float dtSec = lastRoomBlendMs > 0
                ? MathHelper.clamp((blendNow - lastRoomBlendMs) * 0.001f, 0.05f, 2.5f)
                : 10f;
        lastRoomBlendMs = blendNow;
        // α = 1 - e^{-dt/τ}；τ=0.85s → 500ms 更新约 45% 贴合，1.5s 内基本跟上
        float alpha = 1f - (float) Math.exp(-dtSec / 0.85);
        if (!smoothedRoom.valid || !room.valid) {
            alpha = 1f;
        }
        // 极端跳变（进出洞）略加快，但仍不硬切
        float mfpJump = Math.abs(room.meanFreePath - smoothedRoom.meanFreePath);
        float hitJump = Math.abs(room.hitDensity - smoothedRoom.hitDensity);
        if (mfpJump > 18f || hitJump > 0.45f) {
            alpha = Math.min(1f, alpha * 1.55f + 0.12f);
        }
        smoothedRoom.blendToward(room, alpha);
        // 后续语义 / 发布一律用平滑后的房间，避免 500ms 硬切
        RoomEstimate roomForMix = new RoomEstimate();
        roomForMix.copyFrom(smoothedRoom);
        lastRoom = roomForMix;
        lastHits = hits;

        SoundfieldMixCoordinator coordinator = mixCoordinator;
        Set<BlockPos> playing = coordinator == null ? Set.of() : coordinator.playingOwners();
        List<RadiatorState> active = new ArrayList<>();
        for (RadiatorState r : radiators.values()) {
            if (r != null && r.active && (r.owner == null || playing.contains(r.owner))) {
                active.add(r);
            }
        }

        List<MergedRadiator> merged = mergeLineArrayColumns(active);

        assignStereoFeeds(merged);
        merged = selectAudible(merged, lis, Math.min(48, performanceMode.maxRadiators(config.maxRadiators)));
        int cap = merged.size();

        // Publish ray-debug snapshot after merged sources match the audio mix set
        if (collector != null) {
            Vec3d ear = new Vec3d(lis.x, lis.y, lis.z);
            for (MergedRadiator m : merged) {
                Vec3d src = new Vec3d(m.x, m.y, m.z);
                // Near-skip ~1.25 along src→ear so speaker block self-hit is not treated as occlusion
                // (matches DirectPathSolver.estimateWallThickness)
                boolean clear = false;
                if (probe != null) {
                    final double nearSkip = 1.25;
                    Vec3d dir = ear.subtract(src);
                    double len = dir.length();
                    if (len > 1e-4) {
                        Vec3d restart = src.add(dir.multiply(nearSkip / len));
                        clear = restart.squaredDistanceTo(ear) < 0.25
                                || probe.canSee(restart, ear, WorldProbe.ShapeMode.COLLISION);
                    }
                }
                // If not clear, still draw full src→ear in red (occluded=true)
                collector.addDirect(src.x, src.y, src.z, ear.x, ear.y, ear.z, !clear);
            }
            // Re-check flag so concurrent off does not republish a stale snapshot
            if (RayDebugFlags.isEnabled()) {
                lastRayDebug = collector.freeze(lis.x, lis.y, lis.z);
            } else {
                lastRayDebug = null;
            }
        } else {
            lastRayDebug = null;
        }

        ParameterBank.RadiatorParams[] params = new ParameterBank.RadiatorParams[cap];

        List<HitPoint> sourceHits = DirectPathSolver.sourcePaths(hits, 64);
        Vec3d ear = new Vec3d(lis.x, lis.y, lis.z);
        // A wall can reflect sound in open air. Its two visible legs determine the arrival.
        float support = roomForMix.tracedEnergy ? 0.52f : RoomSemantics.diffuseFieldSupport(roomForMix);
        List<WallReturnSolver.Plane> planes = cap > 0 && probe != null && lis.valid && config.pathTraceEnabled && support > 0.01f
                ? WallReturnSolver.discover(hits) : List.of();
        boolean outdoor = !roomForMix.tracedEnergy && RoomSemantics.isOutdoorDry(roomForMix);
        float enclosure = roomForMix.tracedEnergy ? 0 : RoomSemantics.enclosure(roomForMix);
        // 听者露天只缩放湿送，不硬置 0 → 洞口仍有泄漏尾巴
        float sendScale = roomForMix.tracedEnergy ? 0 : RoomSemantics.reverbSendScale(roomForMix);

        for (int i = 0; i < cap; i++) {
            MergedRadiator m = merged.get(i);
            ParameterBank.RadiatorParams p = new ParameterBank.RadiatorParams();
            p.pos = m.pos;
            p.worldX = m.x;
            p.worldY = m.y;
            p.worldZ = m.z;
            p.active = true;
            p.volume01 = m.volume01;
            p.range = m.range;
            p.delayMs = m.delayMs;
            p.role = m.role;
            p.channelMode = m.channelMode;
            p.facing = m.facing;
            p.profileMul = m.profileMul;
            p.profile = m.profile != null ? m.profile : SoundProfile.FULL;
            p.stackCount = Math.max(1, m.stackCount);
            p.topTilt = m.topTilt;
            p.bottomTilt = m.bottomTilt;
            p.lfe = m.role == RadiatorRole.SUBWOOFER;
            p.stereoFeed = m.stereoFeed;
            p.owner = m.owner;

            RadiatorState probeState = new RadiatorState(m.pos);
            probeState.updatePose(m.x, m.y, m.z, m.facing);
            probeState.updateParams(m.role, Math.round(m.volume01 * 100f), m.range, m.delayMs,
                    m.channelMode, null);

            if (m.role != RadiatorRole.SUBWOOFER) {
                p.wallReturns = WallReturnSolver.solve(probe, planes, ear, new Vec3d(m.x,m.y,m.z), support, inWater);
            }
            SourceArrival arr;
            if (config.pathTraceEnabled && probe != null && lis.valid) {
                arr = DirectPathSolver.solve(probe, lis, probeState, sourceHits, inWater);
            } else {
                arr = DirectPathSolver.solveGeometric(lis, probeState);
            }
            OcclusionPath occlusionPath = OcclusionPath.clear();
            if (arr.valid) {
                occlusionPath = arr.occlusionPath != null
                        ? arr.occlusionPath : OcclusionPath.clear();
                p.wallThickness = occlusionPath.solidLength();
                if (roomForMix.tracedEnergy) {
                    p.directHf = arr.directHf;
                    p.reverbSend = arr.tracedSend;
                } else {
                    p.directHf = outdoor && arr.wallThickness < 0.2f ? 1f : arr.directHf;
                    float base = Math.max(0.45f, arr.reverbSend);
                    float coupled = Math.min(1f, base + 0.55f * enclosure);
                    // 路径仍看到反射场时抬一点（音箱在洞内、听者在洞口）
                    if (arr.reverbSend > 0.2f) {
                        coupled = Math.max(coupled, arr.reverbSend * 0.85f + 0.25f * enclosure);
                    }
                    // 远处听者的路径耦合仍可略抬；renderer 的独立房间总线不再继承直达距离衰减。
                    float dist = Math.max(0.5f, arr.distance);
                    float farLift = 1f + enclosure * Math.min(0.55f, Math.max(0f, (dist - 6f) / 28f));
                    p.reverbSend = Math.min(1f, Math.max(0.10f, coupled * sendScale * farLift));
                }
                // 墙损耗只由下方材料分频目标表达，禁止再用宽带 wallGain 二次削低频。
                p.wallGain = 1f;
                if (!roomForMix.tracedEnergy && (outdoor || !occlusionPath.occluded())) {
                    p.directHf = Math.max(p.directHf, 0.92f);
                }
                p.directGain = arr.directGain;
                p.distance = arr.distance;
                if (occlusionPath.occluded()) {
                    p.arrivalOffsetX = arr.virtualX - m.x;
                    p.arrivalOffsetY = arr.virtualY - m.y;
                    p.arrivalOffsetZ = arr.virtualZ - m.z;
                }
                p.azimuthRad = arr.azimuthRad;
                p.elevationRad = arr.elevationRad;
            } else {
                p.wallGain = 1f;
                p.directHf = 1f;
                p.directGain = 0.8f;
                p.distance = 8f;
                p.reverbSend = Math.min(1f, Math.max(0.08f, (0.55f + 0.5f * enclosure) * sendScale));
            }

            WallTransmission.Params transmission = WallTransmission.evaluate(occlusionPath, roomForMix);
            p.occluded = transmission.occluded();
            p.wallLowGain = transmission.lowGain();
            p.wallMidGain = transmission.midGain();
            p.occlusionCutoffHz = transmission.cutoffHz();
            p.occludedDiffuseScale = transmission.diffuseScale();
            p.wallThickness = occlusionPath.solidLength();
            p.wallFamily = occlusionPath.dominantFamily();

            double dx = lis.x - m.x;
            double dy = lis.y - m.y;
            double dz = lis.z - m.z;
            double len = Math.sqrt(dx * dx + dy * dy + dz * dz);
            if (len > 1e-6) {
                dx /= len;
                dy /= len;
                dz /= len;
            }
            p.radiationGain = RadiationPattern.gain(m.role, m.facing, dx, dy, dz);
            p.fixedDelayMs = Math.max(0f, m.delayMs);
            params[i] = p;
        }

        if (config.pathTraceEnabled && probe != null && lis.valid)
            estimateSeparatedFields(params, roomForMix, probe, performanceMode);
        // 传播计算期间可能有音箱被拆除：发布前再过滤一次，避免幽灵声部被写回 bank
        int liveCount = 0;
        for (int i = 0; i < cap; i++) {
            ParameterBank.RadiatorParams p = params[i];
            if (p == null || p.pos == null) {
                continue;
            }
            RadiatorState live = radiators.get(p.pos);
            if (live == null || !live.active || !java.util.Objects.equals(live.owner, p.owner)) {
                params[i] = null;
                continue;
            }
            liveCount++;
        }
        if (liveCount < cap) {
            ParameterBank.RadiatorParams[] compact = new ParameterBank.RadiatorParams[liveCount];
            int w = 0;
            for (int i = 0; i < cap; i++) {
                if (params[i] != null) {
                    compact[w++] = params[i];
                }
            }
            params = compact;
        }

        bank.publish(roomForMix, params);
    }

    private void estimateSeparatedFields(ParameterBank.RadiatorParams[] params, RoomEstimate listenerRoom,
            WorldProbe probe, ClientPerformanceMode mode) {
        var groups = new java.util.HashMap<BlockPos, List<ParameterBank.RadiatorParams>>();
        for (var p : params) groups.computeIfAbsent(p.owner, key -> new ArrayList<>()).add(p);
        int obstructed = 0;
        for (var group : groups.values())
            if (group.stream().anyMatch(p -> p.occluded))
                obstructed++;
        if (obstructed == 0)
            return;
        int rays = Math.clamp(mode.rayCount(config.quality.rayCount) / (8 * obstructed), 4, 20);
        int reach = mode.maxDistance(config.quality.maxDistance);
        for (var group : groups.values()) {
            ParameterBank.RadiatorParams source = null;
            double total = 0, blocked = 0, best = 0;
            for (var p : group) {
                double strength = Math.pow(p.volume01 / (8.0 + 0.65 * p.distance), 2);
                total += strength;
                if (!p.occluded)
                    continue;
                blocked += strength * Math.min(1.0, p.wallThickness);
                if (strength > best) {
                    best = strength;
                    source = p;
                }
            }
            if (source == null || blocked <= 0)
                continue;
            Direction face = source.facing == null ? Direction.NORTH : source.facing;
            Vec3d origin = new Vec3d(source.worldX + 0.7 * face.getOffsetX(), source.worldY,
                    source.worldZ + 0.7 * face.getOffsetZ());
            BlockPos cell = BlockPos.ofFloored(origin);
            try {
                if (!probe.world().isChunkLoaded(cell)
                        || !probe.world().getBlockState(cell).getCollisionShape(probe.world(), cell).isEmpty()) continue;
            } catch (RuntimeException unavailableShape) {
                continue;
            }
            // Independent small ray fan at the cabinet. A listener-side pillar alone is
            // insufficient reason to substitute another room's decay or wall directions.
            var local = new ListenerPathTracer(config)
                                .traceFull(probe, origin.x, origin.y, origin.z, null, false, rays, 2, reach)
                                .room;
            if (!local.valid)
                continue;
            float coupling = (float) (0.65 * blocked / total);
            var combined = new RoomEstimate();
            combined.copyFrom(listenerRoom);
            if (combined.tracedEnergy && local.tracedEnergy) {
                combined.lateRefGain += coupling * (local.lateRefGain - combined.lateRefGain);
            }
            combined.rt60 += coupling * (local.rt60 - combined.rt60);
            combined.hfGain += coupling * (local.hfGain - combined.hfGain);
            combined.lateTrebleSurvival += coupling * (local.lateTrebleSurvival - combined.lateTrebleSurvival);
            for (var p : group) {
                p.coupledRoom = combined;
                // A fully partitioned source can still excite its own enclosure. Transmission
                // loss is applied once, in the renderer, to this separate path.
                if (p.occluded && combined.tracedEnergy)
                    p.reverbSend = Math.max(p.reverbSend, coupling * local.lateRefGain);
            }
        }
    }

    static void assignStereoFeeds(List<MergedRadiator> cabinets) {
        var stages = new java.util.HashMap<BlockPos, List<MergedRadiator>>();
        for (var cabinet : cabinets) stages.computeIfAbsent(cabinet.owner, key -> new ArrayList<>()).add(cabinet);
        for (var group : stages.values()) {
            StageFrame stage = computeStageFrame(group);
            for (var cabinet : group) cabinet.stereoFeed = resolveStereoFeed(cabinet, stage);
        }
    }

    static List<MergedRadiator> selectAudible(List<MergedRadiator> cabinets, ListenerState ear, int cap) {
        record Ranked(MergedRadiator cabinet, double score) {}
        var ranked = new ArrayList<Ranked>();
        for (var m : cabinets) {
            double dx = m.x - ear.x, dy = m.y - ear.y, dz = m.z - ear.z;
            double distance = Math.sqrt(dx * dx + dy * dy + dz * dz);
            double weight = m.volume01 * SpeakerAudibility.rangeGain(distance, m.range);
            if (weight > 0)
                ranked.add(new Ranked(m, (8 + 0.65 * distance) / weight));
        }
        ranked.sort(Comparator.comparingDouble(Ranked::score).thenComparingLong(r -> r.cabinet.pos.asLong()));
        var selected = new ArrayList<MergedRadiator>();
        var representatives = new java.util.LinkedHashMap<BlockPos, MergedRadiator>();
        for (var item : ranked) {
            var old = representatives.get(item.cabinet.owner);
            if (old == null || (old.role == RadiatorRole.SUBWOOFER && item.cabinet.role != RadiatorRole.SUBWOOFER))
                representatives.put(item.cabinet.owner, item.cabinet);
        }
        var chosen = new java.util.HashSet<MergedRadiator>();
        // Reserve one audible voice per stage before filling the remaining budget by level.
        for (var representative : representatives.values()) {
            if (selected.size() == cap)
                break;
            selected.add(representative);
            chosen.add(representative);
        }
        for (var item : ranked) {
            if (selected.size() == cap)
                break;
            if (!chosen.contains(item.cabinet))
                selected.add(item.cabinet);
        }
        selected.sort(Comparator.comparingLong(m -> m.pos.asLong()));
        return selected;
    }

    private static StageFrame computeStageFrame(List<MergedRadiator> merged) {
        StageFrame f = new StageFrame();
        double sx = 0, sy = 0, sz = 0;
        double fx = 0, fz = 0;
        int n = 0;
        for (MergedRadiator m : merged) {
            if (m.role == RadiatorRole.SUBWOOFER) {
                continue;
            }
            sx += m.x;
            sy += m.y;
            sz += m.z;
            Direction face = m.facing != null ? m.facing : Direction.NORTH;
            fx += face.getOffsetX();
            fz += face.getOffsetZ();
            n++;
        }
        if (n <= 0) {
            for (MergedRadiator m : merged) {
                sx += m.x;
                sy += m.y;
                sz += m.z;
                n++;
            }
            fx = 0;
            fz = -1;
        }
        if (n <= 0) {
            return f;
        }
        f.cx = sx / n;
        f.cy = sy / n;
        f.cz = sz / n;
        double fl = Math.sqrt(fx * fx + fz * fz);
        if (fl < 1e-6) {
            fx = 0;
            fz = -1;
            fl = 1;
        }
        f.fwdX = fx / fl;
        f.fwdZ = fz / fl;
        f.rightX = f.fwdZ;
        f.rightZ = -f.fwdX;
        float maxSide = 0.5f;
        for (MergedRadiator m : merged) {
            if (m.role == RadiatorRole.SUBWOOFER) {
                continue;
            }
            double rx = m.x - f.cx;
            double rz = m.z - f.cz;
            float side = (float) (rx * f.rightX + rz * f.rightZ);
            maxSide = Math.max(maxSide, Math.abs(side));
        }
        f.halfWidth = Math.max(1f, maxSide);
        f.valid = true;
        return f;
    }

    private static float resolveStereoFeed(MergedRadiator m, StageFrame stage) {
        if (m.role == RadiatorRole.SUBWOOFER) {
            return 0f;
        }
        if (m.channelMode == SpeakerChannelMode.LEFT) {
            return -1f;
        }
        if (m.channelMode == SpeakerChannelMode.RIGHT) {
            return 1f;
        }
        if (!stage.valid) {
            return 0f;
        }
        double rx = m.x - stage.cx;
        double rz = m.z - stage.cz;
        float side = (float) (rx * stage.rightX + rz * stage.rightZ);
        float feed = side / stage.halfWidth;
        feed = Math.max(-1f, Math.min(1f, feed));
        feed = (float) Math.copySign(Math.pow(Math.abs(feed), 0.75), feed);
        return feed;
    }

    private static final class StageFrame {
        boolean valid;
        double cx, cy, cz;
        double fwdX, fwdZ;
        double rightX, rightZ;
        float halfWidth = 1f;
    }

    static List<MergedRadiator> mergeLineArrayColumns(List<RadiatorState> active) {
        List<RadiatorState> ordered = new ArrayList<>(active);
        ordered.sort(Comparator.comparingInt((RadiatorState r) -> r.pos.getX())
                .thenComparingInt(r -> r.pos.getZ()).thenComparingInt(r -> r.pos.getY()));
        List<MergedRadiator> merged = new ArrayList<>();
        RadiatorState previous = null;
        MergedRadiator current = null;
        for (RadiatorState r : ordered) {
            float tilt = LineArrayPose.tiltForIndex(r.arrayLayer,
                    LineArrayPose.CURVE_START_LAYER,
                    LineArrayPose.TILT_STEP_DEG);
            if (r.canShareArrayVoice(previous)) {
                current.stackCount++;
                current.y += (r.y - current.y) / current.stackCount;
                current.topTilt = Math.min(current.topTilt, tilt);
                current.bottomTilt = Math.max(current.bottomTilt, tilt);
            } else {
                current = new MergedRadiator();
                current.pos = r.pos;
                current.owner = r.owner;
                current.role = r.role;
                current.facing = r.facing;
                current.channelMode = r.channelMode;
                current.profile = r.profile;
                current.profileMul = r.profile.getVolumeModifier();
                current.x = r.x;
                current.y = r.y;
                current.z = r.z;
                current.volume01 = r.volume / 100f;
                current.range = r.range;
                current.delayMs = r.delayMs;
                current.stackCount = 1;
                current.topTilt = tilt;
                current.bottomTilt = tilt;
                merged.add(current);
            }
            previous = r;
        }
        return merged;
    }

    static final class MergedRadiator {
        BlockPos pos, owner;
        float stereoFeed;
        RadiatorRole role;
        Direction facing;
        SpeakerChannelMode channelMode;
        float profileMul;
        SoundProfile profile = SoundProfile.FULL;
        double x, y, z;
        float topTilt, bottomTilt;
        float volume01;
        int range;
        int delayMs;
        int stackCount;
    }

    /** 用户切换画质后让下一次 tick 立即按新预算发布环境参数。 */
    public void onPerformanceModeChanged() {
        lastEnvUpdateMs = 0L;
        if (sessionOpen) {
            requestPropagation(true);
        }
    }

    private long effectiveEnvironmentUpdateIntervalMs() {
        return ClientPerformanceConfig.mode().environmentUpdateIntervalMs(config.envUpdateIntervalMs);
    }

    private HitsAndRoom traceWithHits(WorldProbe probe, double x, double y, double z,
            RayDebugCollector collector, boolean sparse, ClientPerformanceMode performanceMode) {
        ClientPerformanceMode mode = performanceMode != null
                ? performanceMode : ClientPerformanceMode.QUALITY;
        ListenerPathTracer.TraceResult tr = pathTracer.traceFull(probe, x, y, z, collector, sparse,
                mode.rayCount(config.quality.rayCount),
                mode.maxBounce(config.quality.maxBounce),
                mode.maxDistance(config.quality.maxDistance));
        HitsAndRoom hr = new HitsAndRoom();
        hr.room = tr.room != null ? tr.room : RoomEstimate.outdoorish();
        hr.hits = tr.hits != null ? tr.hits : List.of();
        return hr;
    }

    private static final class HitsAndRoom {
        RoomEstimate room;
        List<HitPoint> hits;
    }
}
