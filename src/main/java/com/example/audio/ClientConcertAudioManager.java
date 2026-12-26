package com.example.audio;

import com.example.util.MediaDiagnostics;
import com.example.util.LoadedWorldAccess;
import com.example.audio.soundfield.RadiatorRole;
import com.example.audio.soundfield.SoundfieldEngine;
import com.example.block.LineArraySpeakerBlock;
import com.example.block.MusicConsoleBlockEntity;
import com.example.block.SpeakerBlockEntity;
import com.example.block.SubwooferBlock;
import com.example.block.SurroundSpeakerBlock;
import com.example.block.TweeterBlock;
import net.minecraft.block.BlockState;
import net.minecraft.block.entity.BlockEntity;
import net.minecraft.util.math.BlockPos;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.PlayerListEntry;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.util.math.Direction;
import net.minecraft.state.property.Properties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 客户端演唱会音频管理器 - 多音箱共享主时钟会话管理
 *
 * 职责：
 * 1. 按控制台/epoch 管理 ConcertPlaybackSession（一首歌只解码一次）
 * 2. 音箱注册/注销与会话归属（热加入、同步调度）
 * 3. 网络包处理与预取
 * 4. 向 {@link SoundfieldEngine} 推送听者姿态与辐射体元数据
 */
public class ClientConcertAudioManager {

    private static final Logger LOGGER = LoggerFactory.getLogger(ClientConcertAudioManager.class);

    /** 音箱 → 所属会话 */
    private static final Map<BlockPos, ConcertPlaybackSession> speakerSessions = new ConcurrentHashMap<>();
    /** 控制台 → 当前活跃会话 */
    private static final Map<BlockPos, ConcertPlaybackSession> consoleSessions = new ConcurrentHashMap<>();
    private static final Map<BlockPos, BlockPos> speakerOwnerConsoles = new ConcurrentHashMap<>();
    private static final Map<BlockPos, SpeakerSpatialState> speakerSpatialStates = new ConcurrentHashMap<>();
    private static final Map<BlockPos, Long> speakerSyncEpochs = new ConcurrentHashMap<>();
    private static final Map<BlockPos, AudioSourceArbiter> speakerSourceArbiters = new ConcurrentHashMap<>();
    private static final Map<BlockPos, Long> consolePrecacheEpochs = new ConcurrentHashMap<>();
    private static final Map<EpochKey, Long> epochServerToLocalOffsets = new ConcurrentHashMap<>();
    private static final int MAX_EPOCH_OFFSET_CACHE = 24;
    private static final int HIGH_DENSITY_SPEAKER_THRESHOLD = 20;
    private static final long LARGE_OFFSET_THRESHOLD_MS = 60_000L;
    private static final long SMALL_OFFSET_SYNC_WINDOW_MS = 22_000L;
    private static final long LOCAL_SYNC_HOLDBACK_BASE_MS = 90L;
    private static final long LOCAL_SYNC_HOLDBACK_PER_SPEAKER_MS = 8L;
    private static final long LOCAL_SYNC_HOLDBACK_MAX_MS = 420L;
    private static final long LOCAL_SYNC_LARGE_OFFSET_MIN_HOLDBACK_MS = 180L;
    private static final long LOCAL_SYNC_SMALL_OFFSET_MIN_HOLDBACK_MS = 150L;
    private static final int MAX_LOCAL_ONE_WAY_COMP_MS = 400;

    /** 舞台网页音频专用会话键 / epoch（与网易云会话隔离） */
    private static final BlockPos STAGE_WEB_SESSION_KEY = new BlockPos(0, -32000, 0);
    private static final long STAGE_WEB_EPOCH_BASE = 9_000_000_000L;
    private static final int STAGE_WEB_SCAN_RANGE = 96;

    // 单例实例
    private static ClientConcertAudioManager instance;
    private volatile ConcertPlaybackSession stageWebSession;
    private final AtomicInteger stageWebEpochSeq = new AtomicInteger(1);

    private static final class SpeakerSpatialState {
        volatile int baseVolume;
        volatile int range;
        volatile SoundProfile profile;
        volatile SpeakerChannelMode channelMode;

        SpeakerSpatialState(int baseVolume, int range, SoundProfile profile,
                SpeakerChannelMode channelMode) {
            this.baseVolume = baseVolume;
            this.range = range;
            this.profile = profile;
            this.channelMode = channelMode;
        }
    }

    private static final class EpochKey {
        final long epoch;
        final long timelineStartServerMs;

        EpochKey(long epoch, long timelineStartServerMs) {
            this.epoch = epoch;
            this.timelineStartServerMs = timelineStartServerMs;
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) {
                return true;
            }
            if (!(obj instanceof EpochKey other)) {
                return false;
            }
            return epoch == other.epoch && timelineStartServerMs == other.timelineStartServerMs;
        }

        @Override
        public int hashCode() {
            return Objects.hash(epoch, timelineStartServerMs);
        }
    }

    public static ClientConcertAudioManager getInstance() {
        if (instance == null) {
            instance = new ClientConcertAudioManager();
        }
        return instance;
    }

    private ClientConcertAudioManager() {
        // 私有构造器
    }

    public boolean isStageWebAudioActive() {
        return stageWebSession != null;
    }

    /**
     * 播放指定音箱的声音（核心方法）
     *
     * @param speakerPos         音箱位置
     * @param audioSource        音频源标识
     * @param sourceUrl          音频URL
     * @param scheduledStartTime 服务器调度好的开播时间戳
     * @param timelineStartTime  曲目时间轴起点（用于追平播放偏移）
     * @param packetSentTime     服务器发送该播放包的时间戳
     * @param packetReceivedAtMs 客户端接收该包时的本地时间戳（在网络线程记录）
     * @param syncGroupSize      本次同步批次中的音箱总数
     * @param volume             音量 0-100
     * @param pitch              音高调整
     * @param profile            音效配置
     */
    public synchronized void playSpeaker(BlockPos consolePos, BlockPos speakerPos, String audioSource, String sourceUrl,
            long scheduledStartTime, long timelineStartTime,
            long packetSentTime, long packetReceivedAtMs,
            long syncEpoch, int syncGroupSize,
            int volume, float pitch, int range, SoundProfile profile, SpeakerChannelMode channelMode) {
        if ("local".equalsIgnoreCase(audioSource) && !MinecraftClient.getInstance().isInSingleplayer()) return;
        long normalizedEpoch = Math.max(1L, syncEpoch);
        int normalizedGroupSize = Math.max(1, syncGroupSize);
        BlockPos previousConsoleOwner = speakerOwnerConsoles.get(speakerPos);
        if (consolePos != null && previousConsoleOwner != null && !STAGE_WEB_SESSION_KEY.equals(previousConsoleOwner) && !previousConsoleOwner.equals(consolePos)) {
            speakerSyncEpochs.remove(speakerPos);
            speakerSourceArbiters.remove(speakerPos);
        }
        AudioSourceArbiter arbiter = speakerSourceArbiters.computeIfAbsent(
                speakerPos, ignored -> new AudioSourceArbiter());
        AudioSourceArbiter.Owner previousOwner = arbiter.owner();
        AudioSourceArbiter.Decision sourceDecision = arbiter.onMusic(normalizedEpoch);
        if (sourceDecision == AudioSourceArbiter.Decision.REJECT_STALE) {
            LOGGER.info("[ClientConcertAudioManager] 忽略被较晚音源操作覆盖的播放包: speaker=" + speakerPos
                    + "，packetEpoch=" + normalizedEpoch
                    + "，musicEpoch=" + arbiter.latestMusicEpoch()
                    + "，owner=" + arbiter.owner());
            return;
        }
        if (previousOwner == AudioSourceArbiter.Owner.STAGE_WEB) {
            stopStageWebAudio();
        }

        Long currentEpoch = speakerSyncEpochs.get(speakerPos);
        if (currentEpoch != null && normalizedEpoch < currentEpoch) {
            LOGGER.info("[ClientConcertAudioManager] 忽略过期播放包: speaker=" + speakerPos +
                    "，packetEpoch=" + normalizedEpoch + "，currentEpoch=" + currentEpoch);
            return;
        }
        speakerSyncEpochs.put(speakerPos, normalizedEpoch);

        // 停止该位置已有的独立播放（旧会话声部）
        stopSpeakerInternal(speakerPos, false);

        long safePacketReceiveAt = packetReceivedAtMs > 0L ? packetReceivedAtMs : System.currentTimeMillis();
        int localOneWayLatencyCompMs = estimateLocalOneWayLatencyCompMs();
        EpochKey epochKey = new EpochKey(normalizedEpoch, timelineStartTime);
        long serverToLocalOffsetMs = resolveEpochServerToLocalOffset(
                epochKey,
                packetSentTime,
                safePacketReceiveAt,
                localOneWayLatencyCompMs);
        long localScheduledStartTime = translateServerTimestampToLocal(scheduledStartTime, serverToLocalOffsetMs);
        long localTimelineStartTime = translateServerTimestampToLocal(timelineStartTime, serverToLocalOffsetMs);

        long expectedOffsetAtStartMs = Math.max(0L, localScheduledStartTime - localTimelineStartTime);
        long localCoherenceHoldbackMs = computeLocalCoherenceHoldbackMs(normalizedGroupSize, expectedOffsetAtStartMs);
        if (localCoherenceHoldbackMs > 0L && localScheduledStartTime < Long.MAX_VALUE - localCoherenceHoldbackMs) {
            localScheduledStartTime += localCoherenceHoldbackMs;
        }

        long now = System.currentTimeMillis();
        long waitMs = localScheduledStartTime - now;

        SoundProfile safeProfile = profile != null ? profile : SoundProfile.FULL;
        SpeakerChannelMode safeChannelMode = channelMode != null ? channelMode : SpeakerChannelMode.BOTH;

        boolean verboseSpeakerLog = normalizedGroupSize <= 12;
        if (verboseSpeakerLog) {
            LOGGER.info("[ClientConcertAudioManager] 注册音箱到共享会话 " + speakerPos +
                    "，音量=" + volume +
                    "，范围=" + range +
                    "，等待=" + Math.max(0, waitMs) + "ms" +
                    "，预计起播偏移=" + expectedOffsetAtStartMs + "ms" +
                    "，本地稳态预留=" + localCoherenceHoldbackMs + "ms" +
                    "，epoch=" + normalizedEpoch + "，group=" + normalizedGroupSize);
        } else {
            LOGGER.info("[ClientConcertAudioManager] 批量注册音箱 " + speakerPos +
                    "，targetOffset=" + expectedOffsetAtStartMs + "ms" +
                    "，epoch=" + normalizedEpoch + "，group=" + normalizedGroupSize);
        }

        SpeakerSpatialState spatialState = new SpeakerSpatialState(volume, range, safeProfile, safeChannelMode);
        speakerSpatialStates.put(speakerPos, spatialState);
        speakerOwnerConsoles.put(speakerPos, consolePos != null ? consolePos : BlockPos.ORIGIN);
        pushRadiatorToSoundfield(speakerPos, spatialState);

        ConcertPlaybackSession session = resolveOrCreateSession(
                consolePos,
                normalizedEpoch,
                audioSource,
                sourceUrl,
                localTimelineStartTime,
                normalizedGroupSize);

        if (session.isRunning()) {
            // 热加入：挂到已在跑的主时钟，内容位置由会话当前 sample 决定
            session.hotJoinVoice(speakerPos);
        } else {
            session.addOrUpdateVoice(
                    speakerPos,
                    localScheduledStartTime);
        }

        speakerSessions.put(speakerPos, session);
        triggerNextSongPrecache(consolePos, normalizedEpoch, sourceUrl);
        LOGGER.info("[ClientConcertAudioManager] 音箱 " + speakerPos + " 已挂入共享会话 epoch="
                + normalizedEpoch + " voices=" + session.getVoiceCount());
    }

    private ConcertPlaybackSession resolveOrCreateSession(
            BlockPos consolePos,
            long syncEpoch,
            String audioSource,
            String sourceUrl,
            long localTimelineStartMs,
            int expectedGroupSize) {
        BlockPos sessionKey = consolePos != null ? consolePos : BlockPos.ORIGIN;
        ConcertPlaybackSession existing = consoleSessions.get(sessionKey);
        // 同一控制台 + 同一 epoch：装配中或已在播都复用（热加入 / 同批注册）
        if (existing != null && existing.getSyncEpoch() == syncEpoch) {
            return existing;
        }
        if (existing != null) {
            existing.stop();
            consoleSessions.remove(sessionKey, existing);
        }

        ConcertPlaybackSession session = new ConcertPlaybackSession(
                consolePos,
                syncEpoch,
                audioSource,
                sourceUrl,
                localTimelineStartMs,
                expectedGroupSize,
                ended -> {
                    synchronized (this) {
                        consoleSessions.remove(sessionKey, ended);
                        for (Map.Entry<BlockPos, ConcertPlaybackSession> e : new ConcurrentHashMap<>(speakerSessions)
                                .entrySet()) {
                            if (e.getValue() == ended && speakerSessions.remove(e.getKey(), ended)) {
                                SoundfieldEngine.get().removeRadiator(e.getKey());
                                speakerSpatialStates.remove(e.getKey());
                                speakerOwnerConsoles.remove(e.getKey());
                            }
                        }
                    }
                });
        consoleSessions.put(sessionKey, session);
        return session;
    }

    private long translateServerTimestampToLocal(long targetTimeServerMs, long serverToLocalOffsetMs) {
        if (targetTimeServerMs <= 0L) {
            return 0L;
        }

        if (serverToLocalOffsetMs > 0L && targetTimeServerMs > Long.MAX_VALUE - serverToLocalOffsetMs) {
            return Long.MAX_VALUE;
        }
        if (serverToLocalOffsetMs < 0L && targetTimeServerMs < Long.MIN_VALUE - serverToLocalOffsetMs) {
            return Long.MIN_VALUE;
        }

        return targetTimeServerMs + serverToLocalOffsetMs;
    }

    private long resolveEpochServerToLocalOffset(EpochKey epochKey,
            long packetSentTimeServerMs,
            long packetReceivedLocalMs,
            int localOneWayLatencyCompMs) {
        long estimatedOffset = estimateServerToLocalOffset(packetSentTimeServerMs,
                packetReceivedLocalMs,
                localOneWayLatencyCompMs);

        Long measured = com.example.stagelink.StageClient.clockOffset();
        if (measured != null) estimatedOffset = measured;
        if (epochKey == null || epochKey.epoch <= 0L || epochKey.timelineStartServerMs <= 0L) {
            return estimatedOffset;
        }

        Long existingOffset = epochServerToLocalOffsets.putIfAbsent(epochKey, estimatedOffset);
        long resolvedOffset = existingOffset != null ? existingOffset.longValue() : estimatedOffset;
        cleanupEpochOffsetCache(epochKey.epoch);
        return resolvedOffset;
    }

    private long computeLocalCoherenceHoldbackMs(int syncGroupSize, long expectedOffsetAtStartMs) {
        int safeGroupSize = Math.max(1, syncGroupSize);
        long holdback = LOCAL_SYNC_HOLDBACK_BASE_MS +
                Math.min(LOCAL_SYNC_HOLDBACK_MAX_MS - LOCAL_SYNC_HOLDBACK_BASE_MS,
                        (long) (safeGroupSize - 1) * LOCAL_SYNC_HOLDBACK_PER_SPEAKER_MS);

        if (expectedOffsetAtStartMs < SMALL_OFFSET_SYNC_WINDOW_MS) {
            holdback = Math.max(holdback, LOCAL_SYNC_SMALL_OFFSET_MIN_HOLDBACK_MS);
        }

        if (safeGroupSize >= HIGH_DENSITY_SPEAKER_THRESHOLD) {
            holdback = Math.max(holdback, LOCAL_SYNC_HOLDBACK_MAX_MS);
        }

        if (expectedOffsetAtStartMs >= LARGE_OFFSET_THRESHOLD_MS) {
            holdback = Math.max(holdback, LOCAL_SYNC_LARGE_OFFSET_MIN_HOLDBACK_MS);
        }

        return Math.max(0L, Math.min(LOCAL_SYNC_HOLDBACK_MAX_MS, holdback));
    }

    private long estimateServerToLocalOffset(long packetSentTimeServerMs,
            long packetReceivedLocalMs,
            int localOneWayLatencyCompMs) {
        if (packetSentTimeServerMs <= 0L) {
            return 0L;
        }

        long safeReceive = packetReceivedLocalMs > 0L ? packetReceivedLocalMs : System.currentTimeMillis();
        long safeCompensation = Math.max(0L, Math.min(1000L, localOneWayLatencyCompMs));

        long adjustedReceive;
        if (safeCompensation > 0L && safeReceive <= Long.MIN_VALUE + safeCompensation) {
            adjustedReceive = Long.MIN_VALUE;
        } else {
            adjustedReceive = safeReceive - safeCompensation;
        }

        return adjustedReceive - packetSentTimeServerMs;
    }

    private int estimateLocalOneWayLatencyCompMs() {
        MinecraftClient client = MinecraftClient.getInstance();
        if (client == null || client.player == null || client.getNetworkHandler() == null) {
            return 0;
        }

        PlayerListEntry entry = client.getNetworkHandler().getPlayerListEntry(client.player.getUuid());
        if (entry == null) {
            return 0;
        }

        int rttMs = Math.max(0, entry.getLatency());
        int oneWay = (int) Math.round(rttMs * 0.5);
        return Math.max(0, Math.min(MAX_LOCAL_ONE_WAY_COMP_MS, oneWay));
    }

    private void cleanupEpochOffsetCache(long latestEpoch) {
        if (epochServerToLocalOffsets.size() <= MAX_EPOCH_OFFSET_CACHE) {
            return;
        }

        long minEpochToKeep = Math.max(1L, latestEpoch - MAX_EPOCH_OFFSET_CACHE);
        epochServerToLocalOffsets.keySet().removeIf(epochKey -> epochKey.epoch < minEpochToKeep);
    }

    /**
     * 停止指定音箱的播放
     */
    public void stopSpeaker(BlockPos speakerPos) {
        stopSpeakerInternal(speakerPos, true);
    }

    private void stopSpeakerInternal(BlockPos speakerPos, boolean clearEpoch) {
        speakerSpatialStates.remove(speakerPos);
        speakerOwnerConsoles.remove(speakerPos);
        if (clearEpoch) {
            speakerSyncEpochs.remove(speakerPos);
            speakerSourceArbiters.remove(speakerPos);
        }
        SoundfieldEngine.get().removeRadiator(speakerPos);
        ConcertPlaybackSession session = speakerSessions.remove(speakerPos);
        if (session != null) {
            session.removeVoice(speakerPos);
            LOGGER.info("[ClientConcertAudioManager] 音箱 " + speakerPos + " 已从共享会话移除");
        }
    }

    /**
     * 停止所有音箱的播放
     */
    public synchronized void stopAll() {
        LOGGER.info("[ClientConcertAudioManager] 停止所有共享会话，音箱数=" + speakerSessions.size()
                + "，会话数=" + consoleSessions.size());

        activeWorld = null;
        stageWebSession = null;
        StageEnvelope.routeWeb(null,null);
        for (ConcertPlaybackSession session : new ConcurrentHashMap<>(consoleSessions).values()) {
            session.stop();
        }
        consoleSessions.clear();
        speakerSessions.clear();
        speakerOwnerConsoles.clear();
        speakerSpatialStates.clear();
        speakerSyncEpochs.clear();
        speakerSourceArbiters.clear();
        consolePrecacheEpochs.clear();
        epochServerToLocalOffsets.clear();
        SoundfieldEngine.get().clearRadiators();
        SoundfieldEngine.get().endAllSessions();
    }

    public void updateSpeakerSettings(BlockPos speakerPos, int volume, float pitch,
            int range, SoundProfile profile, SpeakerChannelMode channelMode) {
        SpeakerChannelMode safeChannelMode = channelMode != null ? channelMode : SpeakerChannelMode.BOTH;
        SoundProfile safeProfile = profile != null ? profile : SoundProfile.FULL;
        SpeakerSpatialState spatialState = speakerSpatialStates.computeIfAbsent(
                speakerPos,
                key -> new SpeakerSpatialState(volume, range, safeProfile, safeChannelMode));

        spatialState.baseVolume = volume;
        spatialState.range = range;
        spatialState.profile = safeProfile;
        spatialState.channelMode = safeChannelMode;
        pushRadiatorToSoundfield(speakerPos, spatialState);

        ConcertPlaybackSession session = speakerSessions.get(speakerPos);
        if (session != null) {
            LOGGER.info("[ClientConcertAudioManager] 更新音箱 " + speakerPos +
                    " 设置：音量=" + volume +
                    "，范围=" + range +
                    "，声道=" + safeChannelMode);
        }
    }

    /**
     * 客户端每 tick：刷新辐射体并触发声场传播调度。
     */
    private Object activeWorld;

    public void clientTick() {
        var currentWorld = MinecraftClient.getInstance().world;
        if (currentWorld != activeWorld) {
            if (activeWorld != null) {
                stopAll();
                StageCefAudioBridge.get().stopAll();
            }
            activeWorld = currentWorld;
        }
        // 无共享会话时不刷新辐射体 / 不调度声场（进档空白期零开销）
        if (speakerSessions.isEmpty() && consoleSessions.isEmpty() && micOnly.isEmpty()) {
            return;
        }
        refreshActiveRadiatorsFromWorld();
        SoundfieldEngine.get().clientTick();
    }

    /**
     * 渲染帧：更新听者姿态（位置/朝向）。
     */
    public void renderTick() {
        if (speakerSessions.isEmpty() && consoleSessions.isEmpty() && micOnly.isEmpty()) {
            return;
        }
        SoundfieldEngine.get().renderTick();
    }

    private java.util.Set<BlockPos> micOnly=java.util.Set.of();

    // Called on the client thread. A microphone never takes over a music session.
    public BlockPos micOwner(BlockPos desk,java.util.Set<BlockPos> boxes) {
        for (var pos:boxes) if (STAGE_WEB_SESSION_KEY.equals(speakerOwnerConsoles.get(pos))) return STAGE_WEB_SESSION_KEY;
        return desk;
    }

    public void patchMicrophones(java.util.Map<BlockPos,BlockPos> patch) {
        var world=MinecraftClient.getInstance().world;
        var current=new java.util.HashSet<BlockPos>();
        if(world!=null) patch.forEach((pos,desk)->{
            if(speakerSessions.containsKey(pos)) return;
            if(!(LoadedWorldAccess.getBlockEntity(world,pos) instanceof SpeakerBlockEntity s)) return;
            if(s.getConsolePos()!=null && !desk.equals(s.getConsolePos())) return;
            var state=new SpeakerSpatialState(s.getVolume(),s.getRange(),s.getSoundProfile(),s.getChannelMode());
            pushRadiatorToSoundfield(pos,state,desk);
            current.add(pos);
        });
        for(var old:micOnly) if(!current.contains(old) && !speakerSessions.containsKey(old))
            SoundfieldEngine.get().removeRadiator(old);
        micOnly=current;
    }

    private void pushRadiatorToSoundfield(BlockPos speakerPos, SpeakerSpatialState spatial) {
        pushRadiatorToSoundfield(speakerPos,spatial,speakerOwnerConsoles.get(speakerPos));
    }

    private void pushRadiatorToSoundfield(BlockPos speakerPos, SpeakerSpatialState spatial,BlockPos owner) {
        if (speakerPos == null || spatial == null) {
            return;
        }
        MinecraftClient client = MinecraftClient.getInstance();
        ClientWorld world = client != null ? client.world : null;

        RadiatorRole role = RadiatorRole.SURROUND;
        Direction facing = Direction.NORTH;
        int delayMs = 0;
        int arrayLayer = 0;
        double x = speakerPos.getX() + 0.5;
        double y = speakerPos.getY() + 0.5;
        double z = speakerPos.getZ() + 0.5;

        if (world != null) {
            BlockEntity be = LoadedWorldAccess.getBlockEntity(world, speakerPos);
            if (be instanceof SpeakerBlockEntity speaker) {
                role = RadiatorRole.fromSpeakerType(speaker.getSpeakerType());
                delayMs = Math.max(0, speaker.getDelay());
                try {
                    delayMs = Math.max(delayMs, speaker.getEffectiveDelayMs());
                } catch (Throwable ignored) {
                }
            }
            BlockState state = world.getBlockState(speakerPos);
            if (state.contains(LineArraySpeakerBlock.LAYER)) arrayLayer = state.get(LineArraySpeakerBlock.LAYER);
            if (state.contains(Properties.HORIZONTAL_FACING)) {
                facing = state.get(Properties.HORIZONTAL_FACING);
            } else if (state.contains(LineArraySpeakerBlock.FACING)) {
                facing = state.get(LineArraySpeakerBlock.FACING);
            } else if (state.contains(SurroundSpeakerBlock.FACING)) {
                facing = state.get(SurroundSpeakerBlock.FACING);
            } else if (state.contains(SubwooferBlock.FACING)) {
                facing = state.get(SubwooferBlock.FACING);
            } else if (state.contains(TweeterBlock.FACING)) {
                facing = state.get(TweeterBlock.FACING);
            }
        }

        SoundfieldEngine.get().upsertRadiator(
                speakerPos,
                x, y, z,
                facing,
                role,
                spatial.baseVolume,
                spatial.range,
                delayMs,
                spatial.channelMode,
                spatial.profile, owner, arrayLayer);
    }

    private void refreshActiveRadiatorsFromWorld() {
        if (speakerSpatialStates.isEmpty()) {
            return;
        }
        for (Map.Entry<BlockPos, SpeakerSpatialState> e : speakerSpatialStates.entrySet()) {
            if (speakerSessions.containsKey(e.getKey())) {
                pushRadiatorToSoundfield(e.getKey(), e.getValue());
            }
        }
    }

    /**
     * 舞台网页 CEF 流开始：挂入与音乐相同的 ConcertPlaybackSession 链路。
     */
    public synchronized void startStageWebAudio(int sampleRate, BlockPos owner) {
        stopStageWebAudio();

        MinecraftClient client = MinecraftClient.getInstance();
        if (client == null || client.world == null || client.player == null) {
            LOGGER.error("[ClientConcertAudioManager] STAGE WEB：无客户端世界，跳过");
            return;
        }

        List<SpeakerBlockEntity> speakers = scanClientSpeakers(
                client.world, client.player.getBlockPos(), STAGE_WEB_SCAN_RANGE);
        speakers.removeIf(s -> !java.util.Objects.equals(owner,s.getConsolePos()));
        if (speakers.isEmpty()) {
            LOGGER.info("[ClientConcertAudioManager] STAGE WEB：附近无音箱");
            return;
        }

        long epoch = STAGE_WEB_EPOCH_BASE + stageWebEpochSeq.getAndIncrement();
        int group = Math.max(1, speakers.size());
        int sr = sampleRate > 0 ? sampleRate : 48000;

        ConcertPlaybackSession session = ConcertPlaybackSession.createLiveCef(
                STAGE_WEB_SESSION_KEY,
                epoch,
                group,
                sr,
                ended -> {
                    synchronized (this) {
                        if (stageWebSession == ended) {
                            stageWebSession = null;
                            StageEnvelope.routeWeb(null,null);
                        }
                        consoleSessions.remove(STAGE_WEB_SESSION_KEY, ended);
                        for (Map.Entry<BlockPos, ConcertPlaybackSession> e
                                : new ConcurrentHashMap<>(speakerSessions).entrySet()) {
                            if (e.getValue() == ended && speakerSessions.remove(e.getKey(), ended)) {
                                SoundfieldEngine.get().removeRadiator(e.getKey());
                                speakerSpatialStates.remove(e.getKey());
                                speakerOwnerConsoles.remove(e.getKey());
                                AudioSourceArbiter arbiter = speakerSourceArbiters.get(e.getKey());
                                if (arbiter != null) {
                                    arbiter.clearStageIfOwned();
                                }
                            }
                        }
                    }
                });

        consoleSessions.put(STAGE_WEB_SESSION_KEY, session);
        stageWebSession = session;
        StageEnvelope.routeWeb(owner==null ? null : owner.asLong(), STAGE_WEB_SESSION_KEY.asLong());

        long now = System.currentTimeMillis();
        for (SpeakerBlockEntity speaker : speakers) {
            BlockPos sp = speaker.getPos();
            // 若该音箱正在播网易云，先摘掉旧会话声部，避免双响
            ConcertPlaybackSession old = speakerSessions.get(sp);
            if (old != null && old != session) {
                try {
                    old.removeVoice(sp);
                } catch (Throwable ignored) {
                }
            }

            int volume = Math.max(0, Math.min(100, speaker.getVolume()));
            int range = Math.max(8, speaker.getRange());
            SoundProfile profile = speaker.getSoundProfile() != null
                    ? speaker.getSoundProfile() : SoundProfile.FULL;
            SpeakerChannelMode channelMode = speaker.getChannelMode() != null
                    ? speaker.getChannelMode() : SpeakerChannelMode.BOTH;

            SpeakerSpatialState spatialState = new SpeakerSpatialState(
                    volume, range, profile, channelMode);
            speakerSpatialStates.put(sp, spatialState);
            speakerOwnerConsoles.put(sp, STAGE_WEB_SESSION_KEY);
            speakerSourceArbiters.computeIfAbsent(sp, ignored -> new AudioSourceArbiter())
                    .onAuthorizedStage();
            pushRadiatorToSoundfield(sp, spatialState);

            session.addOrUpdateVoice(sp, now);
            speakerSessions.put(sp, session);
        }

        LOGGER.info("[ClientConcertAudioManager] STAGE WEB 会话启动 voices="
                + session.getVoiceCount() + " rate=" + sr);
    }

    /**
     * 舞台网页 CEF 流结束。
     */
    public synchronized void stopStageWebAudio() {
        ConcertPlaybackSession session = stageWebSession;
        stageWebSession = null;
        StageEnvelope.routeWeb(null,null);
        if (session != null) {
            try {
                session.stop();
            } catch (Throwable t) {
                LOGGER.error("[ClientConcertAudioManager] stop STAGE WEB: " + MediaDiagnostics.failure(t));
            }
        }
        ConcertPlaybackSession mapped = consoleSessions.remove(STAGE_WEB_SESSION_KEY);
        if (mapped != null && mapped != session) {
            try {
                mapped.stop();
            } catch (Throwable ignored) {
            }
        }
        try {
            com.example.client.render.StagePresentationDelay.get().release();
        } catch (Throwable ignored) {
        }
    }

    private static List<SpeakerBlockEntity> scanClientSpeakers(
            ClientWorld world, BlockPos center, int range) {
        List<SpeakerBlockEntity> result = new ArrayList<>();
        if (world == null || center == null) {
            return result;
        }
        int chunkR = (range >> 4) + 1;
        int cx = center.getX() >> 4;
        int cz = center.getZ() >> 4;
        long rangeSq = (long) range * range;
        Set<BlockPos> lineRoots = new HashSet<>();

        for (int dx = -chunkR; dx <= chunkR; dx++) {
            for (int dz = -chunkR; dz <= chunkR; dz++) {
                int chunkX = cx + dx;
                int chunkZ = cz + dz;
                if (!world.isChunkLoaded(chunkX, chunkZ)) {
                    continue;
                }
                var chunk = LoadedWorldAccess.getChunk(world, chunkX, chunkZ);
                if (chunk == null) {
                    continue;
                }
                for (var be : chunk.getBlockEntities().values()) {
                    if (!(be instanceof SpeakerBlockEntity speaker) || speaker.isRemoved()) {
                        continue;
                    }
                    if (speaker.isLineArrayType()) {
                        BlockPos root = speaker.getLineArrayRootPos();
                        if (center.getSquaredDistance(root) > rangeSq) {
                            continue;
                        }
                        if (!lineRoots.add(root)) {
                            continue;
                        }
                        if (LoadedWorldAccess.getBlockEntity(world, root) instanceof SpeakerBlockEntity rootBe
                                && !rootBe.isRemoved()) {
                            result.add(rootBe);
                        }
                        continue;
                    }
                    if (center.getSquaredDistance(speaker.getPos()) <= rangeSq) {
                        result.add(speaker);
                    }
                }
            }
        }
        return result;
    }

    /**
     * 暂停所有播放
     */
    public void pauseAll() {
        for (ConcertPlaybackSession session : consoleSessions.values()) {
            session.pause();
        }
        LOGGER.info("[ClientConcertAudioManager] 暂停所有共享会话");
    }

    /**
     * 按控制台暂停其所属音箱。
     */
    public void pauseConsole(BlockPos consolePos) {
        if (consolePos == null) {
            pauseAll();
            return;
        }

        BlockPos key = consolePos;
        ConcertPlaybackSession session = consoleSessions.get(key);
        if (session != null) {
            session.pause();
            return;
        }

        // 兜底：按归属表暂停
        for (Map.Entry<BlockPos, BlockPos> entry : speakerOwnerConsoles.entrySet()) {
            if (!consolePos.equals(entry.getValue())) {
                continue;
            }
            ConcertPlaybackSession s = speakerSessions.get(entry.getKey());
            if (s != null) {
                s.pause();
            }
        }
    }

    /**
     * 按控制台停止其所属音箱。
     */
    public void stopConsole(BlockPos consolePos) {
        if (consolePos == null) {
            stopAll();
            return;
        }
        consolePrecacheEpochs.remove(consolePos);

        for (Map.Entry<BlockPos, BlockPos> entry : new ConcurrentHashMap<>(speakerOwnerConsoles).entrySet()) {
            if (!consolePos.equals(entry.getValue())) {
                continue;
            }

            stopSpeakerInternal(entry.getKey(), true);
        }
    }

    /**
     * 处理服务器播放状态广播。
     *
     * 当前多音箱体系以 SpeakerPlayPacket 为主进行逐音箱调度；
     * 该回调用于保留兼容性与调试可观测性，避免客户端初始化器编译失败。
     */
    public void onServerPlayingState(String audioSource,
            long startTime, int progressMs, long serverTimestamp) {
        long timelineStart = serverTimestamp - Math.max(0L, progressMs);
        LOGGER.info("[ClientConcertAudioManager] 收到服务器播放状态，source=" + audioSource +
                "，start=" + startTime + "，progress=" + progressMs + "ms，timeline=" + timelineStart +
                "，activeSpeakers=" + speakerSessions.size());
    }

    private void triggerNextSongPrecache(BlockPos consolePos, long syncEpoch, String currentSourceUrl) {
        if (consolePos == null || syncEpoch <= 0L) {
            return;
        }

        Long previousEpoch = consolePrecacheEpochs.put(consolePos, syncEpoch);
        if (previousEpoch != null && previousEpoch.longValue() == syncEpoch) {
            return;
        }

        String currentUrl = currentSourceUrl != null ? currentSourceUrl.trim() : "";
        MinecraftClient client = MinecraftClient.getInstance();
        if (client == null || client.world == null) {
            return;
        }

        BlockEntity blockEntity = LoadedWorldAccess.getBlockEntity(client.world, consolePos);
        if (!(blockEntity instanceof MusicConsoleBlockEntity console)) {
            return;
        }

        List<String> queue = console.getPlayQueue();
        if (queue.isEmpty()) {
            return;
        }

        int currentIndex = resolveCurrentQueueIndexForPrecache(console, queue, currentUrl);
        if (currentIndex < 0 || currentIndex >= queue.size()) {
            return;
        }

        int nextIndex = (currentIndex + 1) % queue.size();
        if (nextIndex == currentIndex) {
            return;
        }

        String nextSongId = queue.get(nextIndex);
        if (nextSongId == null || nextSongId.isBlank()) {
            return;
        }

        NeteaseMusicAPI.SongInfo nextSong = console.getSongInfo(nextSongId);
        if (nextSong == null) {
            return;
        }

        String nextUrl = nextSong.playUrl != null ? nextSong.playUrl.trim() : "";
        if (!com.example.stagelink.Asset.valid(nextUrl)) AudioPlayer.preCacheNeteaseSongAsync(nextSong.id, nextUrl);
    }

    private int resolveCurrentQueueIndexForPrecache(MusicConsoleBlockEntity console, List<String> queue,
            String currentSourceUrl) {
        int index = console.getCurrentQueueIndex();
        if (index >= 0 && index < queue.size()) {
            String songId = queue.get(index);
            NeteaseMusicAPI.SongInfo info = songId != null ? console.getSongInfo(songId) : null;
            String playUrl = info != null && info.playUrl != null ? info.playUrl.trim() : "";
            if (!playUrl.isBlank() && urlsProbablySame(playUrl, currentSourceUrl)) {
                return index;
            }
        }

        for (int i = 0; i < queue.size(); i++) {
            String songId = queue.get(i);
            if (songId == null || songId.isBlank()) {
                continue;
            }
            NeteaseMusicAPI.SongInfo info = console.getSongInfo(songId);
            if (info == null || info.playUrl == null || info.playUrl.isBlank()) {
                continue;
            }
            if (urlsProbablySame(info.playUrl.trim(), currentSourceUrl)) {
                return i;
            }
        }

        return index >= 0 && index < queue.size() ? index : -1;
    }

    private boolean urlsProbablySame(String a, String b) {
        if (a == null || b == null || a.isBlank() || b.isBlank()) {
            return false;
        }
        if (Objects.equals(a, b)) {
            return true;
        }

        String songIdA = extractSongIdFromUrl(a);
        String songIdB = extractSongIdFromUrl(b);
        if (songIdA != null && !songIdA.isBlank() && Objects.equals(songIdA, songIdB)) {
            return true;
        }

        return false;
    }

    private String extractSongIdFromUrl(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }

        String normalized = value.trim();
        int idMarker = normalized.indexOf("id=");
        if (idMarker < 0) {
            return null;
        }

        int start = idMarker + 3;
        int end = start;
        while (end < normalized.length() && Character.isDigit(normalized.charAt(end))) {
            end++;
        }
        if (end <= start) {
            return null;
        }
        return normalized.substring(start, end);
    }

}
