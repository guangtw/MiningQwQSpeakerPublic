package com.example.block;

import com.example.audio.soundfield.MicDucking;
import com.example.util.SafeUrlPolicy;
import com.example.audio.AudioPlayer;
import com.example.audio.AudioOutputMode;
import com.example.audio.ConcertAudioManager;
import com.example.audio.NeteasePlaylistClient;
import com.example.audio.NeteaseMusicAPI;
import com.example.audio.SpeakerConsoleBinder;
import com.example.audio.StageAudioResolver;
import com.example.audio.queue.ConsolePlaybackQueue;
import com.example.audio.queue.PlaybackMode;
import com.example.audio.queue.QueueEntry;
import com.example.data.WorldMusicLibraryService;
import com.example.data.WorldMusicLibraryState;
import com.example.data.WorldPlaylist;
import com.example.data.WorldSong;
import com.example.network.AudioStatePacket;
import com.example.network.SpeakerPlayPacket;
import com.example.network.StopSpeakerPacket;
import com.example.network.SongListUpdatePacket;
import com.example.network.StageLyricsSyncPacket;
import com.example.network.StagePlaybackSyncPacket;
import com.example.network.UpdateSpeakerSettingsPacket;
import com.example.screen.MusicConsoleScreenHandler;
import com.example.screen.ScreenDisplayMode;
import com.example.util.GenerationGate;
import com.example.util.LoadedWorldAccess;
import com.example.util.SaveSafety;
import com.example.util.StageLyricsUrls;
import net.fabricmc.fabric.api.screenhandler.v1.ExtendedScreenHandlerFactory;
import net.minecraft.block.BlockState;
import net.minecraft.block.entity.BlockEntity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.nbt.NbtElement;
import net.minecraft.nbt.NbtList;
import net.minecraft.network.listener.ClientPlayPacketListener;
import net.minecraft.network.packet.Packet;
import net.minecraft.network.packet.s2c.play.BlockEntityUpdateS2CPacket;
import net.minecraft.server.network.ServerPlayerEntity;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import net.minecraft.screen.NamedScreenHandlerFactory;
import net.minecraft.screen.ScreenHandler;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.text.Text;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;

import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;

/**
 * 音乐控制台 - 音乐会音频系统
 * 
 * 职责：
 * 1. 保存当前播放歌曲、URL、进度、播放状态
 * 2. 自动获取范围内音箱（无需配对/扫描）
 * 3. 管理播放列表
 * 4. 服务器权威：所有播放控制由服务器处理
 */
public class MusicConsoleBlockEntity extends BlockEntity
        implements NamedScreenHandlerFactory, ExtendedScreenHandlerFactory<BlockPos> {
    private static final Logger LOGGER = LoggerFactory.getLogger(MusicConsoleBlockEntity.class);

    private static final AtomicLong PLACEMENT_SEQUENCE = new AtomicLong(System.currentTimeMillis());

    private static final long SCHEDULE_BASE_LEAD_MS = 160L;
    private static final long HOT_JOIN_LEAD_MS = 90L;
    private static final long EXTRA_LEAD_PER_SPEAKER_MS = 16L;
    private static final long MAX_DYNAMIC_EXTRA_LEAD_MS = 520L;
    private static final int HIGH_DENSITY_SPEAKER_THRESHOLD = 20;
    private static final long HIGH_DENSITY_MIN_SCHEDULE_LEAD_MS = 520L;
    private static final int LARGE_OFFSET_THRESHOLD_MS = 60_000;
    private static final long LARGE_OFFSET_BASE_EXTRA_LEAD_MS = 1_200L;
    private static final long LARGE_OFFSET_EXTRA_DIVISOR_MS = 40L;
    private static final long LARGE_OFFSET_MAX_EXTRA_LEAD_MS = 2_800L;
    private static final long HIGH_DENSITY_LARGE_OFFSET_MIN_LEAD_MS = 1_700L;
    private static final int EARLY_OFFSET_SYNC_WINDOW_MS = 22_000;
    private static final long EARLY_OFFSET_BASE_EXTRA_LEAD_MS = 420L;
    private static final long EARLY_OFFSET_EXTRA_DIVISOR_MS = 28L;
    private static final long EARLY_OFFSET_MAX_EXTRA_LEAD_MS = 1_100L;
    private static final long EARLY_OFFSET_MIN_SCHEDULE_LEAD_MS = 760L;
    private static final int CONTROL_HALF_SPAN_BLOCKS = 128;
    private static final String CONSOLE_NAME_PREFIX = "控制台";
    private static final String CONSOLE_CONFLICT_MESSAGE = "此处已有另一个控制器";
    private static final float SYNC_TIMEBASE_PITCH = 1.0f;
    private static final int MAX_STAGE_URL_LENGTH = 2048;
    private static final Pattern DIRECT_AUDIO_URL_PATTERN = Pattern.compile(
            "^https?://.+\\.(mp3|wav|ogg|flac|aac|m4a|wma)(?:\\?.*)?$",
            Pattern.CASE_INSENSITIVE);

    /** 默认"单曲"歌单 ID（由 playlistSongIds 派生，不可删除） */
    public static final String SINGLES_PLAYLIST_ID = "pl_imported_singles";

    /**
     * 歌单数据。trackSongIds 为该歌单的歌曲 ID 集合。
     * playlistId 为 null 时表示内部占位，快照会跳过。
     */
    public record Playlist(String playlistId, String name, String source, Set<String> trackSongIds) {
        public Playlist {
            trackSongIds = trackSongIds != null ? new LinkedHashSet<>(trackSongIds) : new LinkedHashSet<>();
        }
    }

    // 播放状态
    private String currentAudioSource = "";
    private String sourceUrl = "";
    private boolean isPlaying = false;
    private int playProgress = 0;
    private int totalDuration = 0;
    private long playbackStartTime = 0;
    private long playbackTimelineStartTime = 0;
    private long playbackSyncEpoch = 0;
    private long placementOrder = 0;
    private String consoleDisplayName = "";

    // 舞台屏幕控制（与音频系统深度融合）
    private String stageScreenUrl = "";
    private transient String stageLyricsSongId = "";
    private transient String stageLyricsLrc = "";
    private transient String stageLyricsTlyric = "";
    private transient String stagePlaybackUrl = "";
    private transient boolean stagePlaybackPlaying;
    private transient double stagePlaybackPositionSec;
    private transient long stagePlaybackReportedAtMs;
    private transient long stagePlaybackLastBroadcastMs;
    private String stageAudioUrl = "";
    private boolean stageAudioUrlPlayerSet = false;
    private boolean screenAutoResumePending = false;
    private AudioOutputMode audioOutputMode = AudioOutputMode.MUSIC;
    private ScreenDisplayMode screenDisplayMode = ScreenDisplayMode.CINEMA;

    // 歌曲列表
    private List<String> importedSongs = new ArrayList<>();
    private List<String> playQueue = new ArrayList<>();
    private int currentQueueIndex = -1;
    private ConsolePlaybackQueue playbackQueue;
    private Map<String, NeteaseMusicAPI.SongInfo> songInfoCache = new HashMap<>();
    /** 默认「单曲」歌单曲目；用 LinkedHashSet 保持导入顺序，避免列表乱序跳动 */
    private Set<String> playlistSongIds = new LinkedHashSet<>();

    // 歌单（不含默认单曲歌单；默认单曲歌单由 playlistSongIds 派生）
    private Map<String, Playlist> playlists = new LinkedHashMap<>();
    private String currentPlaylistId = "";

    // 自动连接范围（控制台只驱动范围内音箱）
    private int scanRadius = CONTROL_HALF_SPAN_BLOCKS;

    // 读档阶段尽量保持轻量，等玩家进入后再做一次全局歌库补齐。
    private boolean songLibraryRestorePending = true;

    // 设置选项
    private boolean loopPlaybackEnabled = true;
    private MicDucking ducking = MicDucking.SPEECH;
    public MicDucking micDucking() { return ducking; }
    public void micDucking(MicDucking mode) {
        if (mode == null || mode == ducking || world == null || world.isClient()) return;
        ducking = mode;
        markDirty();
    }

    // Four 7-bit receiver faders, independent of music or playback state.
    private int micLevels=com.example.stagelink.MicMeter.UNITY;
    public int micLevels() { return micLevels; }
    public void previewMicLevels(int gains) {
        if (world != null && world.isClient()) micLevels=gains;
    }
    public int micGain(int channel) { return Math.min(100,(micLevels>>>(7*channel))&127); }
    public void micGain(int channel,int level) {
        if (channel<0 || channel>=4) return;
        int shift=7*channel;
        int next=micLevels & ~(127<<shift) | Math.clamp(level,0,100)<<shift;
        if (micLevels==next) return;
        micLevels=next;
        if (this.world!=null && !this.world.isClient()) com.example.stagelink.MicDirectory.moved(this);
        markDirty();
    }

    private int masterVolume = 100;
    private final StageScenes scenes = new StageScenes();
    private final ShowTimeline timeline = new ShowTimeline();

    public ShowTimeline timeline() { return timeline; }
    private int fadeStart, fadeTicks;

    public StageScenes scenes() { return scenes; }

    private int outputVolume() {
        return fadeTicks==0 ? masterVolume : masterVolume+(fadeStart-masterVolume)*fadeTicks/20;
    }

    public boolean recallLook(StageScenes.Look look) {
        if (look.lyrics()) activateStageLyricsMode();
        else if (isStageLyricsMode() || !Objects.equals(stageScreenUrl,look.page()) || !Objects.equals(independentStageAudio(),look.audio())) {
            if (!pushStage(look.page(),look.audio())) return false;
        }
        setScreenDisplayMode(look.display());
        fadeStart=outputVolume();
        masterVolume=look.volume();
        fadeTicks=fadeStart==masterVolume ? 0 : 20;
        if (fadeTicks==0) broadcastSpeakerSettingsToClients();
        syncToClients();
        markDirty();
        return true;
    }
    private int syncTickCounter = 0;

    // 加载状态（用于客户端显示"正在加载中"）
    private boolean isLoadingSong = false;
    private String loadingSongName = "";

    // 后台请求只能提交到发起它的同一世界会话，并且同类请求只接受最后一项。
    private final GenerationGate worldSessionGeneration = new GenerationGate();
    private final GenerationGate playRequestGeneration = new GenerationGate();
    private final GenerationGate playlistImportGeneration = new GenerationGate();

    public MusicConsoleBlockEntity(BlockPos pos, BlockState state) {
        super(ModBlocks.MUSIC_CONSOLE_BLOCK_ENTITY, pos, state);
        playbackQueue = new ConsolePlaybackQueue(queueSeed(pos));
    }

    @Override
    public void setWorld(World world) {
        worldSessionGeneration.advance();
        super.setWorld(world);
        if (world != null && !world.isClient()) {
            ConcertAudioManager.registerConsole(this);
            songLibraryRestorePending = true;
        }
    }

    @Override
    public void cancelRemoval() {
        worldSessionGeneration.advance();
        super.cancelRemoval();
        if (world != null && !world.isClient()) {
            ConcertAudioManager.registerConsole(this);
        }
    }

    /**
     * 退档/区块卸载也会走这里：只注销索引，禁止 stopPlayback（会发包+markDirty 写盘）。
     * 真正拆方块的停播在 {@link MusicConsoleBlock#onStateReplaced}。
     */
    @Override
    public void markRemoved() {
        worldSessionGeneration.advance();
        playRequestGeneration.advance();
        playlistImportGeneration.advance();
        if (world != null && !world.isClient()) {
            com.example.stagelink.ShowDirectory.unload(this);
            ConcertAudioManager.unregisterConsole(this);
        }
        super.markRemoved();
    }

    /**
     * 关服/退档专用：静默清播放态，不发包、不 markDirty，避免存盘中途改 chunk。
     */
    public void silenceForShutdown() {
        com.example.stagelink.ShowDirectory.unload(this);
        isPlaying = false;
        isLoadingSong = false;
        loadingSongName = "";
        screenAutoResumePending = false;
        playProgress = 0;
        playbackStartTime = 0;
        playbackTimelineStartTime = 0;
    }

    /**
     * 存盘/关服窗口禁止脏写：否则半截 region → 再进空世界。
     * 见 {@link SaveSafety}、docs/save-corruption-lessons.md §3.2；
     * 播放进度等运行时态不要走此路径刷盘。
     */
    @Override
    public void markDirty() {
        if (!SaveSafety.isDirtyWriteAllowed(world)) {
            return;
        }
        super.markDirty();
    }

    /**
     * 服务器tick更新
     */
    private long lastLibraryRevision = -1;

    public void serverTick() {
        if (world != null && !SaveSafety.isDirtyWriteAllowed(world)) {
            return;
        }
        ensurePlacementOrderInitialized();
        ensureConsoleNameInitialized();
        if (fadeTicks>0 && --fadeTicks%4==0) broadcastSpeakerSettingsToClients();

        if (songLibraryRestorePending && world instanceof ServerWorld serverWorld
                && !serverWorld.getPlayers().isEmpty()) {
            ensureSongLibraryRestored();
        } else if (!songLibraryRestorePending && world instanceof ServerWorld serverWorld
                && (serverWorld.getTime() + pos.asLong()) % 20 == 0
                && lastLibraryRevision != WorldMusicLibraryService.get(serverWorld).getRevision()) {
            restoreSongsFromWorldLibrary();
        }

        com.example.stagelink.ShowDirectory.tick(this);

        // 如果正在播放，更新进度
        if (isPlaying) {
            playProgress = calculateRealtimeProgress(System.currentTimeMillis());

            // 检查是否播放完成
            if (totalDuration > 0 && playProgress >= totalDuration) {
                onPlaybackComplete();
            }

            // 每20tick（约1秒）同步一次到所有音箱
            syncTickCounter++;
            if (syncTickCounter >= 20) {
                syncTickCounter = 0;
                syncPlayStateToAllSpeakers();
                // 播放中热加入：新放置/重新连接的音箱立即加入当前播放（无需暂停重播）
                hotJoinNewSpeakers();
            }
        }
    }

    /**
     * 播放中热加入：扫描已连接音箱中「未在播且未调度」的（播放中放置/重新配对），
     * 立即为其调度并广播播放包——客户端走 hotJoin 从当前样本位置发声，无需暂停重播。
     */
    private void hotJoinNewSpeakers() {
        if (!isPlaying || world == null || world.isClient()) {
            return;
        }
        if (currentAudioSource == null || currentAudioSource.isEmpty()
                || sourceUrl == null || sourceUrl.isEmpty()) {
            return;
        }
        for (SpeakerBlockEntity speaker : getAutoConnectedSpeakers()) {
            if (speaker == null || speaker.isRemoved()) {
                continue;
            }
            // 归属已由 filterSpeakersForThisConsole 保证；未在播且未调度 → 热加入
            if (speaker.isPlaying() || speaker.isScheduled()) {
                continue;
            }
            hotJoinSpeakerPlayback(speaker);
        }
    }

    /**
     * 单只音箱热加入播放（复用与批量调度一致的参数整形与发包路径）。
     */
    private void hotJoinSpeakerPlayback(SpeakerBlockEntity speaker) {
        long now = System.currentTimeMillis();
        // 短 lead：立即调度，客户端会话已运行 → hotJoin 从当前样本位置加入
        long globalStartTime = now + 250L;
        speaker.setConsolePos(pos);
        speaker.schedulePlayback(currentAudioSource, sourceUrl, globalStartTime, totalDuration);

        int shapedVolume = computeShapedVolume(speaker);
        float shapedPitch = computeSyncPitchForSpeaker(speaker);
        int shapedRange = speaker.getEffectiveRange();

        if (world instanceof ServerWorld serverWorld) {
            SpeakerPlayPacket.sendToNearbyPlayers(
                    serverWorld,
                    speaker.getPos(),
                    pos,
                    speaker.getPos(),
                    currentAudioSource,
                    sourceUrl,
                    globalStartTime,
                    playbackTimelineStartTime,
                    getActivePlaybackSyncEpoch(),
                    1,
                    shapedVolume,
                    shapedPitch,
                    shapedRange,
                    speaker.getSoundProfile(),
                    speaker.getChannelMode());
        }
        LOGGER.info("[MusicConsole] 播放中热加入音箱 " + speaker.getPos()
                + "（progress=" + playProgress + "ms）");
    }

    /**
     * 同步播放状态到所有连接的音箱
     */
    public void syncPlayStateToAllSpeakers() {
        if (world == null || world.isClient())
            return;
        // 关服/存盘窗口：绝不触碰 BE 脏标记与音箱 NBT
        if (!SaveSafety.isDirtyWriteAllowed(world)) {
            return;
        }

        if (isPlaying) {
            playProgress = calculateRealtimeProgress(System.currentTimeMillis());
        }

        long serverTimestamp = System.currentTimeMillis();

        for (SpeakerBlockEntity speaker : getAutoConnectedSpeakers()) {
            // 仅同步运行时字段；进度每秒写盘会在 pause autosave 时炸掉 region
            speaker.syncPlayStateFromServer(isPlaying, playProgress, totalDuration, serverTimestamp);
        }

        // 进度是运行时态，不 markDirty / 不 markForUpdate（避免每秒刷脏 chunk）
    }

    // ==================== 播放控制 ====================

    /**
     * Start or locate a saved song against the show anchor. A missing entry never falls
     * through to a different queue item. Replaying a show does not duplicate the song.
     */
    public boolean locateShowSong(String id, int offset, long when, boolean play) {
        playRequestGeneration.advance();
        if (getSongInfo(id) == null) return false;
        prepareMusicIntent();
        syncQueueMirror();
        int index = playQueue.indexOf(id);
        if (index < 0) {
            if (playbackQueue.append(id) == null) return false;
            syncQueueMirror();
            index = playQueue.indexOf(id);
        }
        if (!loadSongFromQueue(index,true)) return false;
        if (totalDuration > 0 && offset >= totalDuration) {
            stopPlayback();
            return true;
        }
        playProgress = offset;
        if (play) startPlayback(when);
        else {
            if (isPlaying) pausePlayback();
            seekPlayback(offset);
            SongListUpdatePacket.broadcast(this);
        }
        return true;
    }

    public void startPlayback() {
        startPlayback(0);
    }

    private void startPlayback(long anchor) {
        if (audioOutputMode == AudioOutputMode.SCREEN) {
            applyStageScreenToNearbyScreens();
        }

        if (!ensurePlayableSource()) {
            return;
        }

        // 兜底注册，避免活跃控制台索引被清空后影响热加入音箱。
        ConcertAudioManager.registerConsole(this);

        List<SpeakerBlockEntity> speakers = getAutoConnectedSpeakers();
        long scheduleLeadMs = computeScheduleLeadMs(speakers.size(), playProgress);

        long now = System.currentTimeMillis();
        long globalStartTime = anchor > 0 ? anchor : now + scheduleLeadMs;
        isPlaying = true;
        screenAutoResumePending = false;
        playbackStartTime = globalStartTime - playProgress;
        playbackTimelineStartTime = globalStartTime - playProgress;
        long syncEpoch = advancePlaybackSyncEpoch();

        if (world instanceof ServerWorld serverWorld) {
            ConcertAudioManager.prepareSharedPlayUrlForPlayback(serverWorld, sourceUrl);
        }

        // 核心功能：为每个音箱调度播放（带delay）
        schedulePlaybackToAllSpeakers(globalStartTime, speakers, syncEpoch);

        if (world instanceof ServerWorld serverWorld) {
            AudioStatePacket.broadcastPlaying(
                    serverWorld,
                    pos,
                    currentAudioSource,
                    sourceUrl,
                    globalStartTime,
                    totalDuration,
                    playProgress);
        }

        syncPlayStateToAllSpeakers();
        // 仅持久化曲目/队列指针；不因运行态每秒脏写。长会话靠 slim NBT 降低 region 重写体积。
        markDirty();
        syncToClients();
        // 刷新客户端队列下标/曲名（播放页依赖 SongListUpdate + BE 运行态）
        SongListUpdatePacket.broadcast(this);
        if (audioOutputMode == AudioOutputMode.SCREEN) {
            applyStageScreenToNearbyScreens();
        }
        broadcastStageLyricsIfActive();
        LOGGER.info("[MusicConsole] Started playback: " + sourceUrl);
    }

    public boolean canResumePlayback() {
        if (isPlaying) {
            return false;
        }
        if (currentAudioSource == null || currentAudioSource.isEmpty()) {
            return false;
        }
        if (sourceUrl == null || sourceUrl.isEmpty()) {
            return false;
        }
        if (playProgress <= 0) {
            return false;
        }
        return totalDuration <= 0 || playProgress < totalDuration;
    }

    public void resumePlayback() {
        if (!canResumePlayback()) {
            startPlayback();
            return;
        }

        // 兜底注册，避免活跃控制台索引被清空后影响热加入音箱。
        ConcertAudioManager.registerConsole(this);

        List<SpeakerBlockEntity> speakers = getAutoConnectedSpeakers();
        long scheduleLeadMs = computeScheduleLeadMs(speakers.size(), playProgress);

        long now = System.currentTimeMillis();
        long globalStartTime = now + scheduleLeadMs;
        isPlaying = true;
        playbackStartTime = globalStartTime - playProgress;
        playbackTimelineStartTime = globalStartTime - playProgress;
        long syncEpoch = advancePlaybackSyncEpoch();

        if (world instanceof ServerWorld serverWorld) {
            ConcertAudioManager.prepareSharedPlayUrlForPlayback(serverWorld, sourceUrl);
        }

        // 恢复播放时重新调度所有音箱，确保暂停后可恢复且按统一时间轴精确开播。
        schedulePlaybackToAllSpeakers(globalStartTime, speakers, syncEpoch);

        if (world instanceof ServerWorld serverWorld) {
            AudioStatePacket.broadcastPlaying(
                    serverWorld,
                    pos,
                    currentAudioSource,
                    sourceUrl,
                    globalStartTime,
                    totalDuration,
                    playProgress);
        }

        syncPlayStateToAllSpeakers();
        markDirty();
        syncToClients();
        if (audioOutputMode == AudioOutputMode.SCREEN) {
            applyStageScreenToNearbyScreens();
        }
        broadcastStageLyricsIfActive();
        LOGGER.info("[MusicConsole] Resumed playback with precision sync at " + playProgress +
                "ms, speakers=" + speakers.size() + ", epoch=" + syncEpoch + ": " + sourceUrl);
    }

    private boolean ensurePlayableSource() {
        ensureSongLibraryRestored();

        if (audioOutputMode == AudioOutputMode.SCREEN) {
            return ensureScreenPlayableSource(false);
        }

        if (!sourceUrl.isEmpty() && !currentAudioSource.isEmpty()) {
            return true;
        }

        if (playQueue.isEmpty() && !importedSongs.isEmpty()) {
            populateQueueFromImportedSongs();
        }

        if (playQueue.isEmpty()) {
            return false;
        }

        int candidateIndex = currentQueueIndex;
        if (candidateIndex < 0 || candidateIndex >= playQueue.size()) {
            candidateIndex = 0;
        }

        if (loadSongFromQueue(candidateIndex, false)) {
            return true;
        }

        for (int i = 0; i < playQueue.size(); i++) {
            if (i == candidateIndex) {
                continue;
            }
            if (loadSongFromQueue(i, false)) {
                return true;
            }
        }

        return false;
    }

    private boolean ensureScreenPlayableSource(boolean resetProgress) {
        String candidateAudioUrl = resolveStageAudioCandidate();
        if (candidateAudioUrl == null || candidateAudioUrl.isBlank()) {
            return false;
        }

        currentAudioSource = inferAudioSource(candidateAudioUrl);
        sourceUrl = candidateAudioUrl;
        totalDuration = 0;
        if (resetProgress) {
            playProgress = 0;
        }
        return true;
    }

    @Nullable
    private String resolveStageAudioCandidate() {
        if (stageAudioUrl != null && !stageAudioUrl.isBlank()) {
            return stageAudioUrl;
        }

        if (stageScreenUrl != null && DIRECT_AUDIO_URL_PATTERN.matcher(stageScreenUrl).matches()) {
            return stageScreenUrl;
        }

        return null;
    }

    private boolean loadSongFromQueue(int index, boolean resetProgress) {
        if (index < 0 || index >= playQueue.size()) {
            return false;
        }

        if (playbackQueue.currentIndex() != index) {
            playbackQueue.selectIndex(index);
            syncQueueMirror();
        }

        String songId = playQueue.get(index);
        NeteaseMusicAPI.SongInfo song = songInfoCache.get(songId);
        if (song == null) {
            return false;
        }

        // 老数据兼容：若歌单只剩网易云 songId 而 playUrl 丢失，则自动修复后继续播放。
        if (repairMissingSongPlayUrl(songId, song)) {
            song = songInfoCache.get(songId);
        }

        if (song == null) {
            return false;
        }

        currentQueueIndex = playbackQueue.currentIndex();
        // 网易云：下发 outer URL（含 id），由客户端按音源方案实时取链。
        // 避免把带时效的 CDN 直链广播出去后客户端 403 无声（见 latest.log）。
        if (isNumericSongId(song.id)) {
            sourceUrl = NeteaseMusicAPI.buildOuterPlayUrl(song.id.trim());
            currentAudioSource = "netease";
            if (song.playUrl == null || song.playUrl.isBlank()
                    || song.playUrl.contains("music.126.net")
                    || song.playUrl.contains("jdymusic")) {
                song.playUrl = sourceUrl;
                songInfoCache.put(songId, copySong(song));
            }
        } else if (song.playUrl != null && !song.playUrl.isBlank()) {
            currentAudioSource = inferAudioSource(song.playUrl);
            sourceUrl = song.playUrl;
        } else {
            return false;
        }
        totalDuration = (int) Math.max(0L, song.duration);
        if (resetProgress) {
            playProgress = 0;
        }
        return true;
    }

    private boolean populateQueueFromImportedSongs() {
        return populateQueueFromImportedSongs(true);
    }

    private boolean populateQueueFromImportedSongs(boolean syncClients) {
        if (importedSongs.isEmpty()) {
            return false;
        }

        List<String> availableSongs = new ArrayList<>();
        for (String songId : importedSongs) {
            if (songInfoCache.containsKey(songId)) {
                availableSongs.add(songId);
            }
        }

        if (availableSongs.isEmpty()) {
            currentQueueIndex = -1;
            return false;
        }

        playbackQueue.replaceContext(availableSongs,
                Math.max(0, Math.min(currentQueueIndex, availableSongs.size() - 1)));
        syncQueueMirror();
        markDirty();
        if (syncClients) {
            syncToClients();
            SongListUpdatePacket.broadcast(this);
        }
        return true;
    }

    /**
     * 为所有配对的音箱调度播放（核心声场功能）
     * 每个音箱根据自身的 delay 参数在不同时间开始播放
     */
    private void schedulePlaybackToAllSpeakers(long globalStartTime, List<SpeakerBlockEntity> speakers,
            long syncEpoch) {
        if (world == null || world.isClient())
            return;

        if (speakers == null || speakers.isEmpty()) {
            return;
        }

        int syncGroupSize = Math.max(1, speakers.size());
        boolean verboseSpeakerLog = syncGroupSize <= 12;

        for (SpeakerBlockEntity speaker : speakers) {
            BlockPos speakerPos = speaker.getPos();

            // 每个音箱拥有独立开播时间：统一时间轴 + 音箱延迟
            long speakerStartTime = globalStartTime + speaker.getEffectiveDelayMs();
            speaker.schedulePlayback(currentAudioSource, sourceUrl, speakerStartTime, totalDuration);
            speaker.setConsolePos(pos);

            int shapedVolume = computeShapedVolume(speaker);
            float shapedPitch = computeSyncPitchForSpeaker(speaker);
            int shapedRange = speaker.getEffectiveRange();

            if (world instanceof ServerWorld serverWorld) {
                SpeakerPlayPacket.sendToNearbyPlayers(
                        serverWorld,
                        speakerPos,
                        pos,
                        speakerPos,
                        currentAudioSource,
                        sourceUrl,
                        speakerStartTime,
                        playbackTimelineStartTime,
                        syncEpoch,
                        syncGroupSize,
                        shapedVolume,
                        shapedPitch,
                        shapedRange,
                        speaker.getSoundProfile(),
                        speaker.getChannelMode());
            }

            if (verboseSpeakerLog) {
                LOGGER.info("[MusicConsole] 调度音箱 " + speakerPos +
                        " 播放时间=" + speakerStartTime +
                        "，delay=" + speaker.getEffectiveDelayMs() + "ms" +
                        "，volume=" + shapedVolume + "，pitch=" + shapedPitch +
                        "，epoch=" + syncEpoch +
                        "，group=" + syncGroupSize +
                        "，range=" + shapedRange);
            }
        }

        if (!verboseSpeakerLog) {
            LOGGER.info("[MusicConsole] 已批量调度 " + syncGroupSize +
                    " 个音箱，epoch=" + syncEpoch +
                    "，globalStart=" + globalStartTime +
                    "，timelineStart=" + playbackTimelineStartTime);
        }
    }

    private long advancePlaybackSyncEpoch() {
        if (playbackSyncEpoch >= Long.MAX_VALUE - 1L) {
            playbackSyncEpoch = 1L;
            return playbackSyncEpoch;
        }

        playbackSyncEpoch = Math.max(1L, playbackSyncEpoch + 1L);
        return playbackSyncEpoch;
    }

    public long getActivePlaybackSyncEpoch() {
        if (playbackSyncEpoch <= 0L) {
            playbackSyncEpoch = 1L;
        }
        return playbackSyncEpoch;
    }

    private long computeScheduleLeadMs(int speakerCount, int targetProgressMs) {
        int safeSpeakerCount = Math.max(1, speakerCount);
        int safeProgressMs = Math.max(0, targetProgressMs);
        int extraCount = Math.max(0, safeSpeakerCount - 1);
        long extraLead = Math.min(MAX_DYNAMIC_EXTRA_LEAD_MS, (long) extraCount * EXTRA_LEAD_PER_SPEAKER_MS);
        long leadMs = SCHEDULE_BASE_LEAD_MS + extraLead;

        // 经验规律：前段进度比后段更容易出现解码/开线抖动，主动拉长同步窗口。
        if (safeProgressMs < EARLY_OFFSET_SYNC_WINDOW_MS) {
            long remainingEarlyWindow = EARLY_OFFSET_SYNC_WINDOW_MS - safeProgressMs;
            long earlyExtra = EARLY_OFFSET_BASE_EXTRA_LEAD_MS +
                    Math.min(EARLY_OFFSET_MAX_EXTRA_LEAD_MS - EARLY_OFFSET_BASE_EXTRA_LEAD_MS,
                            remainingEarlyWindow / EARLY_OFFSET_EXTRA_DIVISOR_MS);
            leadMs += earlyExtra;
            leadMs = Math.max(leadMs, EARLY_OFFSET_MIN_SCHEDULE_LEAD_MS);
        }

        if (safeSpeakerCount >= HIGH_DENSITY_SPEAKER_THRESHOLD) {
            leadMs = Math.max(leadMs, HIGH_DENSITY_MIN_SCHEDULE_LEAD_MS);
        }

        // 大偏移跳播（例如拖到1分钟以后）时，每个音箱都需要更多预处理时间。
        if (safeProgressMs >= LARGE_OFFSET_THRESHOLD_MS) {
            long progressOverThreshold = safeProgressMs - LARGE_OFFSET_THRESHOLD_MS;
            long variableExtra = progressOverThreshold / LARGE_OFFSET_EXTRA_DIVISOR_MS;
            long cappedVariableExtra = Math.min(
                    LARGE_OFFSET_MAX_EXTRA_LEAD_MS - LARGE_OFFSET_BASE_EXTRA_LEAD_MS,
                    variableExtra);
            long largeOffsetExtra = LARGE_OFFSET_BASE_EXTRA_LEAD_MS + Math.max(0L, cappedVariableExtra);
            leadMs += largeOffsetExtra;

            if (safeSpeakerCount >= HIGH_DENSITY_SPEAKER_THRESHOLD) {
                leadMs = Math.max(leadMs, HIGH_DENSITY_LARGE_OFFSET_MIN_LEAD_MS);
            }
        }

        return leadMs;
    }

    private int getSpeakerLookupRadius() {
        return (int) Math.ceil(scanRadius * Math.sqrt(2.0D));
    }

    private void ensurePlacementOrderInitialized() {
        if (placementOrder > 0L || world == null || world.isClient()) {
            return;
        }
        // 存盘窗口绝不因初始化顺序写脏 chunk
        if (!SaveSafety.isDirtyWriteAllowed(world)) {
            return;
        }

        placementOrder = Math.max(1L, PLACEMENT_SEQUENCE.incrementAndGet());
        markDirty();
    }

    private void ensureConsoleNameInitialized() {
        if (world == null || world.isClient()) {
            return;
        }
        if (!SaveSafety.isDirtyWriteAllowed(world)) {
            return;
        }

        if (consoleDisplayName != null && !consoleDisplayName.isBlank()) {
            return;
        }

        Set<String> existingNames = new HashSet<>();
        for (MusicConsoleBlockEntity console : ConcertAudioManager.getLoadedConsoles(world)) {
            if (console == null || console.isRemoved() || console.getPos().equals(pos)) {
                continue;
            }

            String name = console.consoleDisplayName;
            if (name != null && !name.isBlank()) {
                existingNames.add(name);
            }
        }

        int index = 0;
        while (true) {
            String candidate = CONSOLE_NAME_PREFIX + toAlphabetLabel(index);
            if (!existingNames.contains(candidate)) {
                consoleDisplayName = candidate;
                markDirty();
                // 存盘窗口不 sync；名称可下一 tick 再推
                if (SaveSafety.isDirtyWriteAllowed(world)) {
                    syncToClients();
                }
                return;
            }
            index++;
        }
    }

    private String toAlphabetLabel(int zeroBasedIndex) {
        int current = Math.max(0, zeroBasedIndex) + 1;
        StringBuilder builder = new StringBuilder();
        while (current > 0) {
            current--;
            int value = current % 26;
            builder.append((char) ('A' + value));
            current /= 26;
        }
        return builder.reverse().toString();
    }

    private static boolean isInsideHorizontalSquare(BlockPos center, BlockPos target, int halfSpan) {
        if (center == null || target == null || halfSpan < 0) {
            return false;
        }

        return Math.abs(target.getX() - center.getX()) <= halfSpan
                && Math.abs(target.getZ() - center.getZ()) <= halfSpan;
    }

    private static long horizontalDistanceSq(BlockPos a, BlockPos b) {
        long dx = (long) a.getX() - b.getX();
        long dz = (long) a.getZ() - b.getZ();
        return dx * dx + dz * dz;
    }

    private static int compareBlockPos(BlockPos a, BlockPos b) {
        int byX = Integer.compare(a.getX(), b.getX());
        if (byX != 0) {
            return byX;
        }

        int byZ = Integer.compare(a.getZ(), b.getZ());
        if (byZ != 0) {
            return byZ;
        }

        return Integer.compare(a.getY(), b.getY());
    }

    private int compareConsolePriority(MusicConsoleBlockEntity a, MusicConsoleBlockEntity b) {
        long aOrder = a.placementOrder > 0L ? a.placementOrder : Long.MAX_VALUE;
        long bOrder = b.placementOrder > 0L ? b.placementOrder : Long.MAX_VALUE;
        int byOrder = Long.compare(aOrder, bOrder);
        if (byOrder != 0) {
            return byOrder;
        }

        return compareBlockPos(a.getPos(), b.getPos());
    }

    private List<MusicConsoleBlockEntity> findConsolesAround(BlockPos center, int horizontalRange) {
        if (world == null || center == null) {
            return Collections.emptyList();
        }

        List<MusicConsoleBlockEntity> result = new ArrayList<>();
        int chunkRange = Math.max(1, (horizontalRange >> 4) + 1);
        int centerChunkX = center.getX() >> 4;
        int centerChunkZ = center.getZ() >> 4;

        for (int chunkX = centerChunkX - chunkRange; chunkX <= centerChunkX + chunkRange; chunkX++) {
            for (int chunkZ = centerChunkZ - chunkRange; chunkZ <= centerChunkZ + chunkRange; chunkZ++) {
                if (!world.isChunkLoaded(chunkX, chunkZ)) {
                    continue;
                }

                var chunk = LoadedWorldAccess.getChunk(world, chunkX, chunkZ);
                if (chunk == null) {
                    continue;
                }
                for (var blockEntity : chunk.getBlockEntities().values()) {
                    if (!(blockEntity instanceof MusicConsoleBlockEntity console) || console.isRemoved()) {
                        continue;
                    }

                    if (!isInsideHorizontalSquare(center, console.getPos(), horizontalRange)) {
                        continue;
                    }

                    result.add(console);
                }
            }
        }

        return result;
    }

    private List<WebScreenBlockEntity> getManagedWebScreens() {
        if (world == null) {
            return Collections.emptyList();
        }

        List<WebScreenBlockEntity> candidates = new ArrayList<>();
        for (BlockPos location : ScreenClusterRegistry.loaded(world)) {
            var screen = LoadedWorldAccess.getBlockEntity(world, location, WebScreenBlockEntity.class);
            if (screen != null && !screen.isRemoved()) candidates.add(screen);
        }

        if (candidates.isEmpty()) {
            return candidates;
        }

        List<MusicConsoleBlockEntity> nearbyConsoles = loadedConsolesForBinding();
        if (nearbyConsoles.stream().noneMatch(console -> console != null && console.getPos().equals(pos))) {
            nearbyConsoles.add(this);
        }

        List<WebScreenBlockEntity> result = new ArrayList<>();
        for (WebScreenBlockEntity screen : candidates) {
            MusicConsoleBlockEntity owner = pickDeviceOwner(screen.getPos(), nearbyConsoles, false);
            if (owner != null && owner.getPos().equals(pos)) {
                result.add(screen);
            }
        }
        return result;
    }

    private List<MusicConsoleBlockEntity> getConsolesOverlappingWith(BlockPos center, int halfSpan) {
        List<MusicConsoleBlockEntity> nearby = findConsolesAround(center, halfSpan);
        List<MusicConsoleBlockEntity> overlapped = new ArrayList<>();

        for (MusicConsoleBlockEntity console : nearby) {
            if (console == null || console.isRemoved()) {
                continue;
            }

            if (isInsideHorizontalSquare(center, console.getPos(), halfSpan)) {
                overlapped.add(console);
            }
        }

        return overlapped;
    }

    @Nullable
    private MusicConsoleBlockEntity pickPrimaryConsole(List<MusicConsoleBlockEntity> consoles) {
        MusicConsoleBlockEntity primary = null;

        for (MusicConsoleBlockEntity candidate : consoles) {
            if (candidate == null || candidate.isRemoved()) {
                continue;
            }

            candidate.ensurePlacementOrderInitialized();

            if (primary == null || compareConsolePriority(candidate, primary) < 0) {
                primary = candidate;
            }
        }

        return primary;
    }

    @Nullable
    private MusicConsoleBlockEntity pickDeviceOwner(BlockPos devicePos, List<MusicConsoleBlockEntity> consoles,
            boolean speaker) {
        if (devicePos == null || consoles == null || consoles.isEmpty()) {
            return null;
        }
        List<SpeakerConsoleBinder.Candidate> candidates = new ArrayList<>();
        Map<BlockPos, MusicConsoleBlockEntity> byPos = new HashMap<>();
        for (MusicConsoleBlockEntity candidate : consoles) {
            if (candidate == null || candidate.isRemoved()) {
                continue;
            }
            BlockPos candidatePos = candidate.getPos();
            byPos.put(candidatePos, candidate);
            candidates.add(new SpeakerConsoleBinder.Candidate(
                    candidatePos, candidate.binderPlacementOrder()));
        }
        BlockPos ownerPos = speaker
                ? SpeakerConsoleBinder.pickNearestSpeaker(devicePos, candidates)
                : SpeakerConsoleBinder.pickNearest(devicePos, candidates);
        return ownerPos != null ? byPos.get(ownerPos) : null;
    }

    private List<SpeakerBlockEntity> filterSpeakersForThisConsole(List<SpeakerBlockEntity> speakers) {
        if (speakers == null || speakers.isEmpty() || world == null) {
            return Collections.emptyList();
        }

        List<MusicConsoleBlockEntity> nearbyConsoles = loadedConsolesForBinding();
        if (nearbyConsoles.stream().noneMatch(console -> console != null && console.getPos().equals(pos))) {
            nearbyConsoles.add(this);
        }

        List<SpeakerBlockEntity> filtered = new ArrayList<>();
        for (SpeakerBlockEntity speaker : speakers) {
            if (speaker == null) {
                continue;
            }

            BlockPos speakerPos = speaker.getPos();
            MusicConsoleBlockEntity owner = pickDeviceOwner(speakerPos, nearbyConsoles, true);
            if (owner != null && owner.getPos().equals(pos)) {
                filtered.add(speaker);
            }
        }

        return dedupeLineArraySpeakers(filtered);
    }

    private List<SpeakerBlockEntity> dedupeLineArraySpeakers(List<SpeakerBlockEntity> speakers) {
        if (speakers == null || speakers.isEmpty() || world == null) {
            return Collections.emptyList();
        }

        List<SpeakerBlockEntity> deduped = new ArrayList<>();
        Set<BlockPos> lineArrayRoots = new HashSet<>();
        for (SpeakerBlockEntity speaker : speakers) {
            if (speaker == null || speaker.isRemoved()) {
                continue;
            }
            if (!speaker.isLineArrayType()) {
                deduped.add(speaker);
                continue;
            }

            BlockPos rootPos = speaker.getLineArrayRootPos();
            if (!lineArrayRoots.add(rootPos)) {
                continue;
            }
            if (LoadedWorldAccess.getBlockEntity(world, rootPos) instanceof SpeakerBlockEntity rootSpeaker
                    && !rootSpeaker.isRemoved()) {
                deduped.add(rootSpeaker);
            }
        }
        return deduped;
    }

    public String getControllerConflictMessage() {
        return CONSOLE_CONFLICT_MESSAGE;
    }

    public boolean hasAnotherConsoleInControlRange() {
        if (world == null) {
            return false;
        }

        return getConsolesOverlappingWith(pos, scanRadius).size() > 1;
    }

    public boolean isPrimaryConsoleInControlRange() {
        if (world == null) {
            return true;
        }

        List<MusicConsoleBlockEntity> overlapped = getConsolesOverlappingWith(pos, scanRadius);
        if (overlapped.size() <= 1) {
            return true;
        }

        MusicConsoleBlockEntity primary = pickPrimaryConsole(overlapped);
        return primary != null && primary.getPos().equals(pos);
    }

    public boolean hasControllerConflict() {
        return false;
    }

    public long binderPlacementOrder() {
        return placementOrder > 0L ? placementOrder : Long.MAX_VALUE;
    }

    private List<MusicConsoleBlockEntity> loadedConsolesForBinding() {
        if (world != null && !world.isClient()) {
            List<MusicConsoleBlockEntity> consoles = new ArrayList<>(ConcertAudioManager.getLoadedConsoles(world));
            if (consoles.stream().noneMatch(console -> console != null && console.getPos().equals(pos))) {
                consoles.add(this);
            }
            return consoles;
        }
        List<MusicConsoleBlockEntity> visible = findConsolesAround(pos, 384);
        if (visible.stream().noneMatch(console -> console != null && console.getPos().equals(pos))) {
            visible.add(this);
        }
        return visible;
    }

    public boolean isSpeakerInScanRadius(BlockPos speakerPos) {
        return isInsideHorizontalSquare(pos, speakerPos, scanRadius);
    }

    public boolean isWebScreenInScanRadius(BlockPos screenPos) {
        return isInsideHorizontalSquare(pos, screenPos, scanRadius);
    }

    public ScreenDisplayMode getScreenDisplayMode() {
        return screenDisplayMode != null ? screenDisplayMode : ScreenDisplayMode.CINEMA;
    }

    public void setScreenDisplayMode(ScreenDisplayMode mode) {
        ScreenDisplayMode safe = mode != null ? mode : ScreenDisplayMode.CONCERT;
        if (this.screenDisplayMode == safe) {
            return;
        }
        this.screenDisplayMode = safe;
        if (world != null && !world.isClient()) {
            applyStageScreenToNearbyScreens();
            syncToClients();
        }
        markDirty();
    }

    /**
     * 接收探针发现的媒体直链：仅在玩家未手填 stageAudioUrl 时采纳。
     */
    public void onScreenMediaDiscovered(BlockPos screenOrigin, String discoveredUrl) {
        if (world == null || world.isClient()) {
            return;
        }
        if (audioOutputMode != AudioOutputMode.SCREEN) {
            return;
        }
        if (stageAudioUrlPlayerSet && stageAudioUrl != null && !stageAudioUrl.isBlank()) {
            return;
        }
        if (discoveredUrl == null || discoveredUrl.isBlank()) {
            return;
        }
        if (!StageAudioResolver.looksLikeMediaUrl(discoveredUrl)) {
            return;
        }
        if (Objects.equals(stageAudioUrl, discoveredUrl)) {
            return;
        }

        stageAudioUrl = discoveredUrl;
        stageAudioUrlPlayerSet = false;
        if (audioOutputMode == AudioOutputMode.SCREEN) {
            restartScreenAudioIfNeeded();
        }
        syncToClients();
        markDirty();
    }

    public boolean tryAttachSpeakerDuringPlayback(SpeakerBlockEntity speaker) {
        if (speaker == null || world == null || world.isClient()) {
            return false;
        }

        if (speaker.isLineArrayType() && !speaker.isLineArrayRoot()) {
            return false;
        }
        speaker = speaker.resolveLineArrayRootEntityOrSelf();
        if (speaker == null) {
            return false;
        }

        if (!isPlaying || currentAudioSource.isEmpty() || sourceUrl.isEmpty()) {
            return false;
        }

        BlockPos speakerPos = speaker.getPos();
        List<MusicConsoleBlockEntity> nearbyConsoles = loadedConsolesForBinding();
        MusicConsoleBlockEntity ownerConsole = pickDeviceOwner(speakerPos, nearbyConsoles, true);
        if (ownerConsole == null || !ownerConsole.getPos().equals(pos)) {
            return false;
        }

        long now = System.currentTimeMillis();
        long timelineStart = playbackTimelineStartTime;
        if (timelineStart <= 0L) {
            timelineStart = now - Math.max(0, playProgress);
        }

        long speakerStartTime = now + HOT_JOIN_LEAD_MS + speaker.getEffectiveDelayMs();
        speaker.schedulePlayback(currentAudioSource, sourceUrl, speakerStartTime, totalDuration);
        speaker.setConsolePos(pos);
        long syncEpoch = getActivePlaybackSyncEpoch();

        int shapedVolume = computeShapedVolume(speaker);
        float shapedPitch = computeSyncPitchForSpeaker(speaker);
        int shapedRange = speaker.getEffectiveRange();

        if (world instanceof ServerWorld serverWorld) {
            SpeakerPlayPacket.sendToNearbyPlayers(
                    serverWorld,
                    speakerPos,
                    pos,
                    speakerPos,
                    currentAudioSource,
                    sourceUrl,
                    speakerStartTime,
                    timelineStart,
                    syncEpoch,
                    1,
                    shapedVolume,
                    shapedPitch,
                    shapedRange,
                    speaker.getSoundProfile(),
                    speaker.getChannelMode());
        }

        speaker.syncPlayStateFromServer(true, playProgress, totalDuration, now);
        markDirty();

        LOGGER.info("[MusicConsole] 热加入音箱 " + speakerPos +
                " 播放时间=" + speakerStartTime +
                "，timelineStart=" + timelineStart +
                "，epoch=" + syncEpoch +
                "，progress=" + playProgress + "ms");
        return true;
    }

    private List<SpeakerBlockEntity> getAutoConnectedSpeakers() {
        if (world == null) {
            return Collections.emptyList();
        }

        if (world.isClient()) {
            return getClientVisibleSpeakers();
        }

        List<SpeakerBlockEntity> serverCandidates = ConcertAudioManager.getLoadedSpeakers(world);
        return filterSpeakersForThisConsole(serverCandidates);
    }

    private List<SpeakerBlockEntity> getClientVisibleSpeakers() {
        List<SpeakerBlockEntity> result = new ArrayList<>();
        int lookupRadius = getSpeakerLookupRadius();
        int chunkRange = Math.max(1, (lookupRadius >> 4) + 1);
        int centerChunkX = pos.getX() >> 4;
        int centerChunkZ = pos.getZ() >> 4;

        for (int chunkX = centerChunkX - chunkRange; chunkX <= centerChunkX + chunkRange; chunkX++) {
            for (int chunkZ = centerChunkZ - chunkRange; chunkZ <= centerChunkZ + chunkRange; chunkZ++) {
                if (!world.isChunkLoaded(chunkX, chunkZ)) {
                    continue;
                }
                var chunk = LoadedWorldAccess.getChunk(world, chunkX, chunkZ);
                if (chunk == null) {
                    continue;
                }
                for (var blockEntity : chunk.getBlockEntities().values()) {
                    if (blockEntity instanceof SpeakerBlockEntity speaker) {
                        result.add(speaker);
                    }
                }
            }
        }

        return filterSpeakersForThisConsole(result);
    }

    private int computeShapedVolume(SpeakerBlockEntity speaker) {
        float consoleVolume = outputVolume() / 100.0f;
        float speakerVolume = speaker.getVolume() / 100.0f;
        float shaped = consoleVolume * speakerVolume * speaker.getComputedVolumeScale();
        return Math.max(0, Math.min(100, Math.round(shaped * 100.0f)));
    }

    private String inferAudioSource(String playUrl) {
        if (playUrl == null || playUrl.isBlank()) {
            return "netease";
        }

        if (com.example.stagelink.Asset.valid(playUrl)) return "asset";
        String normalized = playUrl.trim().toLowerCase(Locale.ROOT);
        if (normalized.startsWith("http://") || normalized.startsWith("https://")) {
            return "netease";
        }

        return "local";
    }

    private boolean repairMissingSongPlayUrl(String queueSongId, NeteaseMusicAPI.SongInfo song) {
        if (song == null || (song.playUrl != null && !song.playUrl.isBlank())) {
            return false;
        }

        String candidateId = song.id;
        if (candidateId == null || candidateId.isBlank()) {
            candidateId = queueSongId;
        }

        if (!isNumericSongId(candidateId)) {
            return false;
        }

        String normalizedId = candidateId.trim();
        song.id = normalizedId;
        song.playUrl = NeteaseMusicAPI.buildOuterPlayUrl(normalizedId);

        songInfoCache.put(queueSongId, copySong(song));
        persistSongToWorldCatalog(song, false);
        markDirty();
        syncToClients();
        SongListUpdatePacket.broadcast(this);

        LOGGER.info("[MusicConsole] 修复缺失播放链接: id=" + normalizedId + " name=" + song.getDisplayName());
        return true;
    }

    private boolean isNumericSongId(String value) {
        if (value == null || value.isBlank()) {
            return false;
        }
        for (int i = 0; i < value.length(); i++) {
            if (!Character.isDigit(value.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    public int getShapedVolumeForSpeaker(SpeakerBlockEntity speaker) {
        if (speaker == null) {
            return 0;
        }
        return computeShapedVolume(speaker);
    }

    public float getSyncPitchForSpeaker(SpeakerBlockEntity speaker) {
        return computeSyncPitchForSpeaker(speaker);
    }

    private float computeSyncPitchForSpeaker(SpeakerBlockEntity speaker) {
        // 同步优先：全音箱共用同一时间基准（pitch=1.0），
        // 音色差异通过 EQ/音量/范围/声像来表达，避免因变速播放导致时间轴持续漂移。
        return SYNC_TIMEBASE_PITCH;
    }

    private void broadcastSpeakerSettingsToClients() {
        if (!(world instanceof ServerWorld serverWorld)) {
            return;
        }

        for (SpeakerBlockEntity speaker : getAutoConnectedSpeakers()) {
            int shapedVolume = computeShapedVolume(speaker);
            float shapedPitch = computeSyncPitchForSpeaker(speaker);
            int shapedRange = speaker.getEffectiveRange();

            UpdateSpeakerSettingsPacket.sendToNearbyPlayers(
                    serverWorld,
                    speaker.getPos(),
                    speaker.getPos(),
                    shapedVolume,
                    shapedPitch,
                    shapedRange,
                    speaker.getSoundProfile(),
                    speaker.getChannelMode());
        }
    }

    public void pausePlayback() {
        if (isPlaying) {
            playProgress = calculateRealtimeProgress(System.currentTimeMillis());
        }
        isPlaying = false;
        screenAutoResumePending = false;

        if (world instanceof ServerWorld serverWorld) {
            AudioStatePacket.broadcastPaused(
                    serverWorld,
                    pos,
                    currentAudioSource,
                    sourceUrl,
                    totalDuration,
                    playProgress);
            for (SpeakerBlockEntity speaker : getAutoConnectedSpeakers()) {
                StopSpeakerPacket.sendToNearbyPlayers(serverWorld, speaker.getPos(), speaker.getPos());
            }
        }

        syncPlayStateToAllSpeakers();
        markDirty();
        syncToClients();
        broadcastStageLyricsIfActive();
        LOGGER.info("[MusicConsole] Paused playback");
    }

    public void stopPlayback() {
        isPlaying = false;
        isLoadingSong = false;
        loadingSongName = "";
        screenAutoResumePending = false;
        playProgress = 0;
        playbackStartTime = 0;
        playbackTimelineStartTime = 0;

        if (world instanceof ServerWorld serverWorld) {
            AudioStatePacket.broadcastStopped(serverWorld, pos);
            for (SpeakerBlockEntity speaker : getAutoConnectedSpeakers()) {
                StopSpeakerPacket.sendToNearbyPlayers(serverWorld, speaker.getPos(), speaker.getPos());
            }
        }

        syncPlayStateToAllSpeakers();
        markDirty();
        syncToClients();
        broadcastStageLyricsIfActive();
        LOGGER.info("[MusicConsole] Stopped playback");
    }

    public void onPlaybackComplete() {
        if (!isPlaying)
            return;

        isPlaying = false;
        playProgress = 0;
        playbackStartTime = 0;
        playbackTimelineStartTime = 0;

        if (com.example.stagelink.ShowDirectory.controlsMusic(this)) {
            stopPlayback();
            return;
        }
        QueueEntry next = playbackQueue.onTrackCompleted();
        syncQueueMirror();
        if (next != null) {
            playFromQueue(currentQueueIndex);
        } else {
            stopPlayback();
        }
    }

    public void playFromQueue(int index) {
        if (loadSongFromQueue(index, true)) {
            startPlayback();
        }
    }

    public void playFromQueueAsync(int index, Runnable onComplete) {
        long worldSessionToken = worldSessionGeneration.capture();
        long playRequestToken = playRequestGeneration.advance();
        if (loadSongFromQueue(index, true)) {
            startPlayback();
            if (onComplete != null) {
                onComplete.run();
            }
            return;
        }

        if (index < 0 || index >= playQueue.size()) {
            if (onComplete != null) {
                onComplete.run();
            }
            return;
        }

        String songId = playQueue.get(index);
        NeteaseMusicAPI.SongInfo song = songInfoCache.get(songId);
        if (song == null) {
            if (onComplete != null) {
                onComplete.run();
            }
            return;
        }

        String candidateId = song.id;
        if (candidateId == null || candidateId.isBlank()) {
            candidateId = songId;
        }

        if (!isNumericSongId(candidateId)) {
            if (onComplete != null) {
                onComplete.run();
            }
            return;
        }

        final int finalIndex = index;
        final String fetchSongId = candidateId.trim();
        final String songName = song.name != null ? song.name : "未知歌曲";

        isLoadingSong = true;
        loadingSongName = songName;
        markDirty();
        syncToClients();

        if (!(world instanceof ServerWorld requestWorld)) {
            isLoadingSong = false;
            loadingSongName = "";
            return;
        }
        AudioStatePacket.broadcastLoading(requestWorld, pos, songName);

        LOGGER.info("[MusicConsole] 异步播放-获取直链: " + fetchSongId + " (" + songName + ")");

        NeteaseMusicAPI.resolvePlayUrlAsync(fetchSongId).whenComplete((url, error) -> {
            requestWorld.getServer().execute(() -> {
                    if (!canApplyAsyncResult(requestWorld, worldSessionToken,
                            playRequestGeneration, playRequestToken)) {
                        return;
                    }
                    if (error != null) {
                        LOGGER.error("[MusicConsole] 解析播放链接异常: " + songName + " - " + error.getMessage());
                    }

                    if (url != null && !url.isBlank()) {
                        song.id = fetchSongId;
                        // 曲库只存可复用的 outer URL（含 songId）；真正 CDN 由客户端播放时再取
                        song.playUrl = NeteaseMusicAPI.buildOuterPlayUrl(fetchSongId);
                        songInfoCache.put(songId, copySong(song));
                        persistSongToWorldCatalog(song, false);
                        markDirty();
                        syncToClients();
                        SongListUpdatePacket.broadcast(this);

                        isLoadingSong = false;
                        loadingSongName = "";
                        syncToClients();

                        if (loadSongFromQueue(finalIndex, true)) {
                            startPlayback();
                        }

                        if (onComplete != null) {
                            onComplete.run();
                        }
                    } else {
                        LOGGER.error("[MusicConsole] 无法获取歌曲播放链接，自动跳过: " + songName);
                        isLoadingSong = false;
                        loadingSongName = "";
                        markDirty();
                        syncToClients();

                        AudioStatePacket.broadcastPaused(requestWorld, pos, "", "", 0, 0);

                        if (onComplete != null) {
                            onComplete.run();
                        }

                        if (playQueue.size() > 1) {
                            playNextAsync(null);
                        }
                    }
                });
        });
    }

    public void playNext() {
        if (playQueue.isEmpty() && !populateQueueFromImportedSongs()) {
            return;
        }
        QueueEntry next = playbackQueue.nextManual();
        syncQueueMirror();
        if (next != null) {
            playFromQueue(currentQueueIndex);
        }
    }

    public void playNextAsync(Runnable onComplete) {
        if (playQueue.isEmpty() && !populateQueueFromImportedSongs()) {
            if (onComplete != null) {
                onComplete.run();
            }
            return;
        }

        QueueEntry next = playbackQueue.nextManual();
        syncQueueMirror();
        if (next != null) {
            playFromQueueAsync(currentQueueIndex, onComplete);
        } else if (onComplete != null) {
            onComplete.run();
        }
    }

    public void playPrevious() {
        if (playQueue.isEmpty() && !populateQueueFromImportedSongs()) {
            return;
        }

        QueueEntry previous = playbackQueue.previousManual();
        syncQueueMirror();
        if (previous != null) {
            playFromQueue(currentQueueIndex);
        }
    }

    // ==================== 歌曲管理 ====================

    public void addImportedSong(NeteaseMusicAPI.SongInfo song) {
        addImportedSong(song, false, true);
    }

    public void addImportedSong(NeteaseMusicAPI.SongInfo song, boolean fromPlaylist) {
        addImportedSong(song, fromPlaylist, true);
    }

    /**
     * @param fromPlaylist 来自命名歌单导入（不再写入「单曲」集合，避免多歌单曲目互串）
     * @param syncClients  是否立刻同步客户端；批量导入时应传 false，结束后统一广播
     * @return 是否有数据变更
     */
    public boolean addImportedSong(NeteaseMusicAPI.SongInfo song, boolean fromPlaylist, boolean syncClients) {
        if (song == null || song.id == null || song.id.isEmpty()) {
            return false;
        }

        boolean changed = false;
        if (!songInfoCache.containsKey(song.id) || !isSameSong(songInfoCache.get(song.id), song)) {
            songInfoCache.put(song.id, copySong(song));
            changed = true;
        }
        // 仅非歌单导入的「真正单曲」进入默认单曲集合；命名歌单曲目只进各自 trackSongIds
        if (!fromPlaylist) {
            if (playlistSongIds.add(song.id)) {
                changed = true;
            }
        }
        if (importedSongs.remove(song.id)) {
            changed = true;
        }
        if (!importedSongs.contains(song.id)) {
            importedSongs.add(0, song.id);
            changed = true;
        } else if (changed) {
            // 已存在但元数据有更新：保持位置，仅刷新缓存
        }

        if (changed) {
            persistSongToWorldCatalog(song, true);
            if (syncClients) {
                markDirty();
                syncToClients();
                SongListUpdatePacket.broadcast(this);
            }
            LOGGER.info("[MusicConsole] 添加歌曲: " + song.getDisplayName());
        }
        return changed;
    }

    public void removeImportedSong(String songId) {
        if (songId == null || songId.isBlank()) {
            return;
        }

        removeImportedSongs(java.util.Set.of(songId));
    }

    public void removeImportedSongs(java.util.Set<String> ids) {
        boolean stop = playbackQueue.current() != null && ids.contains(playbackQueue.current().songId());
        if (playbackQueue.removeSongs(ids)) syncQueueMirror();
        if (stop) {
            stopPlayback();
            currentAudioSource = "";
            sourceUrl = "";
            totalDuration = 0;
        }
        for (String id : ids) {
            var song = songInfoCache.get(id);
            removeSongFromWorldLibrary(id);
            if (song != null) AudioPlayer.deleteCachedSongFiles(id, song.playUrl);
        }
        refreshFromWorldLibrary();
        markDirty();
        syncToClients();
        SongListUpdatePacket.broadcast(this);
    }

    public void playSongNow(NeteaseMusicAPI.SongInfo song) {
        if (song == null || song.id == null || song.id.isBlank()) return;
        addImportedSong(song, false);
        insertOnlineSong(WorldSong.fromSongInfo(song), true);
    }

    public void insertOnlineSong(WorldSong song, boolean play) {
        if (!song.isValid()) return;
        QueueEntry entry = playbackQueue.insertNext(song.id());
        if (entry == null) return;
        songInfoCache.put(song.id(), song.toSongInfo());
        persistSongToWorldCatalog(song.toSongInfo(), false);
        if (play) jumpToEntry(entry.entryId(), playbackQueue.revision());
        else onQueueMutated();
    }

    public boolean jumpToEntry(long id, long revision) {
        if (playbackQueue.jump(id, revision) == null) return false;
        prepareMusicIntent();
        onQueueMutated();
        playFromQueueAsync(currentQueueIndex, null);
        return true;
    }

    public void appendCatalogSongs(List<WorldSong> songs) {
        for (var song : songs) {
            if (playbackQueue.append(song.id()) == null) break;
            songInfoCache.put(song.id(), song.toSongInfo());
        }
        onQueueMutated();
    }

    public void renameImportedSong(String songId, String newName) {
        if (songId == null || songId.isBlank() || newName == null) {
            return;
        }

        String trimmed = newName.trim();
        if (trimmed.isEmpty()) {
            return;
        }

        NeteaseMusicAPI.SongInfo current = songInfoCache.get(songId);
        if (current == null) {
            return;
        }

        String safeName = trimmed.length() > 80 ? trimmed.substring(0, 80) : trimmed;
        if (Objects.equals(current.name, safeName)) {
            return;
        }

        current.name = safeName;
        renameSongInWorldLibrary(songId, safeName);

        markDirty();
        syncToClients();
        SongListUpdatePacket.broadcast(this);
    }

    // ==================== 歌单管理 ====================

    /**
     * 获取所有歌单快照（含默认"单曲"歌单）。
     * 返回的新列表不会被原歌单影响，但 trackSongIds 集合是快照副本。
     */
    public List<Playlist> getPlaylistsSnapshot() {
        ensureSongLibraryRestored();
        List<Playlist> result = new ArrayList<>();
        // 「单曲」= 非命名歌单导入的曲目；若历史数据为空则回退到整库，避免空白
        Set<String> singlesTracks = new LinkedHashSet<>();
        if (playlistSongIds != null && !playlistSongIds.isEmpty()) {
            singlesTracks.addAll(playlistSongIds);
        } else {
            singlesTracks.addAll(importedSongs);
        }
        result.add(new Playlist(SINGLES_PLAYLIST_ID, "单曲", "local", singlesTracks));
        for (Playlist playlist : playlists.values()) {
            if (playlist == null || playlist.playlistId() == null || playlist.playlistId().isBlank()) {
                continue;
            }
            result.add(playlist);
        }
        return result;
    }

    public String getCurrentPlaylistId() {
        if (currentPlaylistId == null || currentPlaylistId.isBlank()) {
            return "";
        }
        return currentPlaylistId;
    }

    public String getCurrentPlaylistName() {
        if (currentPlaylistId == null || currentPlaylistId.isBlank()) {
            return "";
        }
        if (SINGLES_PLAYLIST_ID.equals(currentPlaylistId)) {
            return "单曲";
        }
        Playlist playlist = playlists.get(currentPlaylistId);
        return playlist != null && playlist.name() != null ? playlist.name() : currentPlaylistId;
    }

    /** 切换当前歌单（不会自动开始播放，仅记录当前歌单上下文） */
    public void setCurrentPlaylist(String playlistId) {
        setCurrentPlaylist(playlistId, true);
    }

    public void setCurrentPlaylist(String playlistId, boolean syncClients) {
        if (playlistId == null || playlistId.isBlank()) {
            return;
        }
        if (!SINGLES_PLAYLIST_ID.equals(playlistId) && !playlists.containsKey(playlistId)) {
            return;
        }
        if (Objects.equals(currentPlaylistId, playlistId)) {
            return;
        }
        currentPlaylistId = playlistId;
        markDirty();
        if (syncClients) {
            syncToClients();
            SongListUpdatePacket.broadcast(this);
        }
    }

    /** 删除一个非默认歌单 */
    public void removePlaylist(String playlistId) {
        if (playlistId == null || playlistId.isBlank() || SINGLES_PLAYLIST_ID.equals(playlistId)) {
            return;
        }
        if (playlists.remove(playlistId) == null) {
            return;
        }
        removePlaylistFromWorldLibrary(playlistId);
        if (Objects.equals(currentPlaylistId, playlistId)) {
            currentPlaylistId = "";
        }
        markDirty();
        syncToClients();
        SongListUpdatePacket.broadcast(this);
    }

    /** 新建/覆盖一个命名歌单（source 如 "netease" / "local"） */
    public void upsertPlaylist(String playlistId, String name, String source, Collection<String> trackIds,
            boolean syncClients) {
        if (playlistId == null || playlistId.isBlank() || SINGLES_PLAYLIST_ID.equals(playlistId)) {
            return;
        }
        String safeName = (name == null || name.isBlank()) ? "未命名歌单" : name;
        if (safeName.length() > 80) {
            safeName = safeName.substring(0, 80);
        }
        String safeSource = (source == null || source.isBlank()) ? "local" : source;
        // LinkedHashSet 保序，客户端按此顺序展示，避免两歌单曲目混在一起
        Playlist updated = new Playlist(playlistId, safeName, safeSource,
                trackIds != null ? new LinkedHashSet<>(trackIds) : new LinkedHashSet<>());
        playlists.put(playlistId, updated);
        persistPlaylistToWorldLibrary(updated);
        markDirty();
        if (syncClients) {
            syncToClients();
            SongListUpdatePacket.broadcast(this);
        }
    }

    /**
     * 网易云歌单导入。shareInput 可为分享链接 / 歌单链接 / 纯歌单ID。
     * 解析成功后建立命名歌单，并把导入歌曲加入 importedSongs 单曲库与歌单 trackSongIds。
     */
    public void importPlaylistFromNeteaseShare(String shareInput, PlayerEntity player) {
        if (shareInput == null || shareInput.isBlank() || world == null || world.isClient()) {
            return;
        }
        final String input = shareInput.trim();
        if (player != null && world instanceof ServerWorld requestWorld) {
            final ServerPlayerEntity serverPlayer = (ServerPlayerEntity) player;
            final long worldSessionToken = worldSessionGeneration.capture();
            if (!com.example.network.ConsoleAccessControl.allow(serverPlayer, "playlist", 3000)) return;
            final long importRequestToken = playlistImportGeneration.advance();
            serverPlayer.sendMessage(Text.literal("§7[MiningQwQ] 正在解析网易云歌单..."), false);
            try {
                MEDIA_WORKERS.execute(() -> {
                try {
                    NeteasePlaylistClient.PlaylistImportData data = NeteasePlaylistClient.resolvePlaylist(input);
                    requestWorld.getServer().execute(() -> {
                            if (!canApplyAsyncResult(requestWorld, worldSessionToken,
                                    playlistImportGeneration, importRequestToken)) {
                                return;
                            }
                            if (data == null || data.meta() == null || data.tracks() == null || data.tracks().isEmpty()) {
                                serverPlayer.sendMessage(Text.literal("§c[MiningQwQ] 歌单解析失败或为空"), false);
                                return;
                            }
                            String playlistId = "netease:" + data.meta().sourcePlaylistId();
                            String name = data.meta().name() != null ? data.meta().name() : "网易云歌单";
                            List<String> trackIds = new ArrayList<>();
                            // 批量入库：逐首不广播，避免 UI 列表乱跳、歌单互串观感
                            for (NeteaseMusicAPI.SongInfo track : data.tracks()) {
                                if (track == null || track.id == null || track.id.isBlank()) {
                                    continue;
                                }
                                addImportedSong(track, true, false);
                                // 去重但保序：同歌单内重复 id 只保留首次出现
                                if (!trackIds.contains(track.id)) {
                                    trackIds.add(track.id);
                                }
                            }
                            // 命名歌单只写入本批 trackIds，绝不写入其它歌单
                            upsertPlaylist(playlistId, name, "netease", trackIds, false);
                            // 切到刚导入的歌单；无论是否已是当前歌单，都做一次最终广播
                            setCurrentPlaylist(playlistId, false);
                            currentPlaylistId = playlistId;
                            markDirty();
                            syncToClients();
                            SongListUpdatePacket.broadcast(this);
                            serverPlayer.sendMessage(Text.literal("§a[MiningQwQ] 歌单导入完成: " + name
                                    + " (" + trackIds.size() + " 首)"), false);
                        });
                } catch (Exception e) {
                    requestWorld.getServer().execute(() -> {
                        if (canApplyAsyncResult(requestWorld, worldSessionToken,
                                playlistImportGeneration, importRequestToken)) {
                            serverPlayer.sendMessage(
                                    Text.literal("§c[MiningQwQ] 歌单导入失败: " + e.getMessage()), false);
                        }
                    });
                }
                });
            } catch (java.util.concurrent.RejectedExecutionException busy) {
                serverPlayer.sendMessage(Text.literal("歌单任务繁忙，请稍后再试"), false);
            }
        }
    }

    private boolean canApplyAsyncResult(ServerWorld expectedWorld, long worldSessionToken,
            GenerationGate requestGeneration, long requestToken) {
        if (expectedWorld == null
                || expectedWorld.getServer().isStopping()
                || world != expectedWorld
                || isRemoved()
                || !worldSessionGeneration.isCurrent(worldSessionToken)
                || !requestGeneration.isCurrent(requestToken)
                || !SaveSafety.isDirtyWriteAllowed(expectedWorld)) {
            return false;
        }
        return LoadedWorldAccess.getBlockEntity(expectedWorld, pos) == this;
    }

    /** Add only newly audible voices at the original server timeline, with current speaker settings. */
    public void syncSpeakersToPlayer(ServerPlayerEntity player, List<SpeakerBlockEntity> playerSpeakers) {
        if (!isPlaying || player == null || player.getWorld() != world || playerSpeakers.isEmpty()) return;
        int progress = calculateRealtimeProgress(System.currentTimeMillis());
        long now = System.currentTimeMillis();
        long timelineStart = playbackTimelineStartTime > 0L
                ? playbackTimelineStartTime
                : now - Math.max(0, progress);
        long scheduleLeadMs = computeScheduleLeadMs(playerSpeakers.size(), progress);
        int syncGroupSize = Math.max(1, playerSpeakers.size());
        long syncEpoch = getActivePlaybackSyncEpoch();
        for (SpeakerBlockEntity speaker : playerSpeakers) {
            SpeakerPlayPacket.sendToPlayer(
                    player,
                    pos,
                    speaker.getPos(),
                    currentAudioSource,
                    sourceUrl,
                    now + scheduleLeadMs + speaker.getEffectiveDelayMs(),
                    timelineStart,
                    syncEpoch,
                    syncGroupSize,
                    computeShapedVolume(speaker),
                    computeSyncPitchForSpeaker(speaker),
                    speaker.getEffectiveRange(),
                    speaker.getSoundProfile(),
                    speaker.getChannelMode());
        }
    }

    /**
     * 玩家加入时同步当前播放状态（热加入）：向该玩家单独发送当前播放状态，
     * 让其立即感知控制台正在播放的内容与进度。
     */
    public void syncPlaybackToPlayer(ServerPlayerEntity player) {
        if (player == null || world == null || world.isClient() || !(world instanceof ServerWorld serverWorld)) {
            return;
        }
        if (isLoadingSong) {
            AudioStatePacket packet = new AudioStatePacket(
                    pos,
                    loadingSongName != null ? loadingSongName : "",
                    sourceUrl != null ? sourceUrl : "",
                    0L,
                    totalDuration,
                    playProgress,
                    System.currentTimeMillis(),
                    AudioStatePacket.State.LOADING);
            net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking.send(player, packet);
            return;
        }
        if (isPlaying) {
            playProgress = calculateRealtimeProgress(System.currentTimeMillis());
            List<SpeakerBlockEntity> playerSpeakers = new ArrayList<>();
            for (SpeakerBlockEntity speaker : getAutoConnectedSpeakers()) {
                if (speaker != null && !speaker.isRemoved()
                        && SpeakerPlayPacket.isWithinDeliveryRadius(player, speaker.getPos())) {
                    playerSpeakers.add(speaker);
                }
            }

            syncSpeakersToPlayer(player, playerSpeakers);
            // startTime 与 startPlayback/resumePlayback 一致：全局开播时刻（= playbackStartTime + progress）
            long globalStartTime = playbackStartTime > 0L
                    ? playbackStartTime + Math.max(0, playProgress)
                    : System.currentTimeMillis();
            AudioStatePacket packet = new AudioStatePacket(
                    pos,
                    currentAudioSource != null ? currentAudioSource : "",
                    sourceUrl != null ? sourceUrl : "",
                    globalStartTime,
                    totalDuration,
                    playProgress,
                    System.currentTimeMillis(),
                    AudioStatePacket.State.PLAYING);
            net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking.send(player, packet);
        } else if (canResumePlayback() || (sourceUrl != null && !sourceUrl.isEmpty())) {
            AudioStatePacket packet = new AudioStatePacket(
                    pos,
                    currentAudioSource != null ? currentAudioSource : "",
                    sourceUrl != null ? sourceUrl : "",
                    0L,
                    totalDuration,
                    playProgress,
                    System.currentTimeMillis(),
                    AudioStatePacket.State.PAUSED);
            net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking.send(player, packet);
        } else {
            AudioStatePacket packet = new AudioStatePacket(
                    pos,
                    "",
                    "",
                    0L,
                    0,
                    0,
                    System.currentTimeMillis(),
                    AudioStatePacket.State.STOPPED);
            net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking.send(player, packet);
        }
        if (isStageLyricsMode()) {
            StageLyricsSyncPacket lyrics = buildStageLyricsSyncPacket(true);
            if (lyrics != null) {
                StageLyricsSyncPacket.sendToPlayer(player, lyrics);
            }
        } else {
            StagePlaybackSyncPacket playback = currentStagePlaybackPacket();
            if (playback != null) {
                StagePlaybackSyncPacket.sendToPlayer(player, playback);
            }
        }
    }

    public void acceptStagePlaybackReport(String url, boolean playing, double positionSec) {
        if (world == null || world.isClient() || !(world instanceof ServerWorld serverWorld)) {
            return;
        }
        if (stageAudioUrlPlayerSet || stageScreenUrl.isBlank() || !Objects.equals(stageScreenUrl,url)) return;
        String shareable = url != null ? url.trim() : "";
        String reportedUrl = !shareable.isEmpty() ? shareable : (stageScreenUrl != null ? stageScreenUrl : "");
        double reportedPosition = Math.max(0.0, positionSec);
        long now = System.currentTimeMillis();
        // The preview can report one browser sample over several ticks. Preserve its time origin.
        if (stagePlaybackReportedAtMs == 0 || !Objects.equals(stagePlaybackUrl, reportedUrl)
                || stagePlaybackPlaying != playing || stagePlaybackPositionSec != reportedPosition) {
            stagePlaybackUrl = reportedUrl;
            stagePlaybackPlaying = playing;
            stagePlaybackPositionSec = reportedPosition;
            stagePlaybackReportedAtMs = now;
        }
        StagePlaybackSyncPacket packet = currentStagePlaybackPacket();
        if (packet == null) {
            return;
        }
        if (now - stagePlaybackLastBroadcastMs < 400L) {
            return;
        }
        stagePlaybackLastBroadcastMs = now;
        StagePlaybackSyncPacket.broadcast(serverWorld, packet);
    }

    @Nullable
    private StagePlaybackSyncPacket currentStagePlaybackPacket() {
        if (stageAudioUrlPlayerSet || stageScreenUrl.isBlank()) return null;
        String url = stagePlaybackUrl != null && !stagePlaybackUrl.isBlank()
                ? stagePlaybackUrl
                : stageScreenUrl;
        if (url == null || url.isBlank() || StageLyricsUrls.isLyricsUrl(url)) {
            return null;
        }
        return new StagePlaybackSyncPacket(
                pos,
                url,
                stagePlaybackPlaying,
                stagePlaybackPositionSec,
                stagePlaybackReportedAtMs > 0L ? stagePlaybackReportedAtMs : System.currentTimeMillis());
    }

    /**
     * 客户端应用服务器权威播放态（AudioStatePacket）。
     * 注意：writeNbt 为存盘安全会清零 IsPlaying，客户端 UI 必须以本方法/toInitialChunkDataNbt 为准。
     */
    public void applyClientAudioState(
            String audioSource,
            String url,
            long startTime,
            int durationMs,
            int progressMs,
            long serverTimestamp,
            AudioStatePacket.State state) {
        if (world != null && !world.isClient()) {
            return;
        }

        switch (state) {
            case LOADING -> {
                isLoadingSong = true;
                loadingSongName = audioSource != null ? audioSource : "";
                isPlaying = false;
                if (url != null && !url.isEmpty()) {
                    sourceUrl = url;
                }
                if (durationMs > 0) {
                    totalDuration = durationMs;
                }
                playProgress = Math.max(0, progressMs);
                playbackStartTime = 0L;
                playbackTimelineStartTime = 0L;
            }
            case PLAYING -> {
                isLoadingSong = false;
                loadingSongName = "";
                isPlaying = true;
                if (audioSource != null && !audioSource.isEmpty()) {
                    currentAudioSource = audioSource;
                }
                if (url != null) {
                    sourceUrl = url;
                }
                totalDuration = Math.max(0, durationMs);
                playProgress = Math.max(0, progressMs);
                // startTime = 全局开播时刻（与 startPlayback 的 globalStartTime 一致）
                if (startTime > 0L) {
                    playbackStartTime = startTime - playProgress;
                    playbackTimelineStartTime = playbackStartTime;
                } else {
                    long base = serverTimestamp > 0L ? serverTimestamp : System.currentTimeMillis();
                    playbackStartTime = base - playProgress;
                    playbackTimelineStartTime = playbackStartTime;
                }
            }
            case PAUSED -> {
                isLoadingSong = false;
                loadingSongName = "";
                isPlaying = false;
                if (audioSource != null && !audioSource.isEmpty()) {
                    currentAudioSource = audioSource;
                }
                if (url != null) {
                    sourceUrl = url;
                }
                totalDuration = Math.max(0, durationMs);
                playProgress = Math.max(0, progressMs);
                playbackStartTime = 0L;
                playbackTimelineStartTime = 0L;
            }
            case STOPPED -> {
                isLoadingSong = false;
                loadingSongName = "";
                isPlaying = false;
                playProgress = 0;
                playbackStartTime = 0L;
                playbackTimelineStartTime = 0L;
                // 保留 sourceUrl/曲库信息，便于 UI 仍显示上一首；彻底清空仅在服务端 stop 后的下次 chunk 同步
            }
        }
    }

    public void seekPlayback(int targetProgressMs) {
        if (!ensurePlayableSource()) {
            return;
        }

        int clamped = Math.max(0, targetProgressMs);
        if (totalDuration > 0) {
            clamped = Math.min(clamped, totalDuration);
        }

        playProgress = clamped;

        if (isPlaying) {
            startPlayback();
            return;
        }

        long now = System.currentTimeMillis();
        playbackStartTime = now - playProgress;
        playbackTimelineStartTime = playbackStartTime;

        if (world instanceof ServerWorld serverWorld) {
            AudioStatePacket.broadcastPaused(
                    serverWorld,
                    pos,
                    currentAudioSource,
                    sourceUrl,
                    totalDuration,
                    playProgress);
        }

        syncPlayStateToAllSpeakers();
        markDirty();
        broadcastStageLyricsIfActive();
    }

    public void addToPlayQueue(String songId) {
        addToPlayQueueInternal(songId, true);
    }

    private void addToPlayQueueInternal(String songId, boolean broadcast) {
        if (songId == null || songId.isEmpty())
            return;
        if (!songInfoCache.containsKey(songId))
            return;

        playbackQueue.append(songId);
        syncQueueMirror();
        markDirty();
        syncToClients();
        if (broadcast) {
            SongListUpdatePacket.broadcast(this);
        }
        LOGGER.info("[MusicConsole] 添加到播放队列: " + songId);
    }

    public void removeFromPlayQueue(int index) {
        if (index >= 0 && index < playQueue.size()) {
            QueueEntry entry = playbackQueue.entries().get(index);
            if (!playbackQueue.removeEntry(entry.entryId(), playbackQueue.revision())) {
                return;
            }
            syncQueueMirror();
            markDirty();
            syncToClients();
            SongListUpdatePacket.broadcast(this);
        }
    }

    public void clearPlayQueue() {
        if (!playbackQueue.clearUpNext(playbackQueue.revision())) {
            return;
        }
        syncQueueMirror();
        markDirty();
        syncToClients();
        SongListUpdatePacket.broadcast(this);
    }

    public NeteaseMusicAPI.SongInfo getSongInfo(String songId) {
        ensureSongLibraryRestored();
        return songInfoCache.get(songId);
    }

    // ==================== Getters ====================

    public String getCurrentAudioSource() {
        return currentAudioSource;
    }

    public String getSourceUrl() {
        return sourceUrl;
    }

    public boolean isPlaying() {
        return isPlaying;
    }

    public boolean isLoadingSong() {
        return isLoadingSong;
    }

    public String getLoadingSongName() {
        return loadingSongName;
    }

    public void setPlaying(boolean playing) {
        // 运行时态：writeNbt 本就不落盘 IsPlaying；禁止刷脏 chunk
        isPlaying = playing;
    }

    public int getPlayProgress() {
        return playProgress;
    }

    public int getDisplayPlayProgress() {
        if (isPlaying) {
            return calculateRealtimeProgress(System.currentTimeMillis());
        }
        if (totalDuration > 0) {
            return Math.max(0, Math.min(playProgress, totalDuration));
        }
        return Math.max(0, playProgress);
    }

    public boolean isInSyncWindow() {
        if (!isPlaying) {
            return false;
        }

        long timelineStart = playbackTimelineStartTime;
        return timelineStart > 0L && System.currentTimeMillis() < timelineStart;
    }

    public void setPlayProgress(int progress) {
        // 运行时进度：不 markDirty
        playProgress = progress;
    }

    public int getTotalDuration() {
        return totalDuration;
    }

    public void setTotalDuration(int duration) {
        totalDuration = duration;
        markDirty();
    }

    public void setLoopPlaybackEnabled(boolean enabled) {
        playbackQueue.setMode(enabled ? PlaybackMode.REPEAT_ALL : PlaybackMode.SEQUENTIAL);
        syncQueueMirror();
        markDirty();
    }

    public PlaybackMode getPlaybackMode() {
        return playbackQueue.mode();
    }

    public void setPlaybackMode(PlaybackMode mode) {
        playbackQueue.setMode(mode);
        syncQueueMirror();
        markDirty();
        syncToClients();
        SongListUpdatePacket.broadcast(this);
    }

    public int getMasterVolume() {
        return masterVolume;
    }

    public void setMasterVolume(int volume) {
        int clamped = Math.max(0, Math.min(100, volume));
        if (masterVolume == clamped && fadeTicks==0) {
            return;
        }

        fadeTicks=0;
        masterVolume = clamped;

        if (world != null && !world.isClient()) {
            broadcastSpeakerSettingsToClients();
            syncToClients();
        }

        markDirty();
    }

    public long getPlaybackTimelineStartTime() {
        return playbackTimelineStartTime;
    }

    public long getPlaybackSyncEpoch() {
        return playbackSyncEpoch > 0L ? playbackSyncEpoch : 1L;
    }

    // 自动保存设置（用于兼容性）
    public boolean isAutoSaveEnabled() {
        return true;
    }

    public void setAutoSaveEnabled(boolean enabled) {
        /* 自动保存始终开启 */ }

    public List<String> getImportedSongs() {
        ensureSongLibraryRestored();
        return new ArrayList<>(importedSongs);
    }

    public List<String> getPlayQueue() {
        syncQueueMirror();
        return new ArrayList<>(playQueue);
    }

    public List<QueueEntry> getPlaybackQueueEntries() {
        return playbackQueue.entries();
    }

    public long getPlaybackQueueRevision() {
        return playbackQueue.revision();
    }

    public long getCurrentPlaybackQueueEntryId() {
        QueueEntry current = playbackQueue.current();
        return current != null ? current.entryId() : 0L;
    }

    /** Reloads the save-wide catalog after a library mutation. */
    public void refreshFromWorldLibrary() {
        restoreSongsFromWorldLibrary();
    }

    public void replacePlaybackContext(List<WorldSong> songs, int selectedIndex) {
        if (songs == null || songs.isEmpty()) {
            return;
        }
        ArrayList<String> ids = new ArrayList<>(songs.size());
        for (WorldSong worldSong : songs) {
            if (worldSong == null || !worldSong.isValid()) {
                continue;
            }
            songInfoCache.put(worldSong.id(), worldSong.toSongInfo());
            persistSongToWorldCatalog(worldSong.toSongInfo(), false);
            ids.add(worldSong.id());
        }
        if (ids.isEmpty()) {
            return;
        }
        playbackQueue.replaceContext(ids, Math.max(0, Math.min(selectedIndex, ids.size() - 1)));
        syncQueueMirror();
        markDirty();
        syncToClients();
        playFromQueueAsync(currentQueueIndex, null);
    }

    public void queuePlayNext(String songId) {
        if (songId == null || !songInfoCache.containsKey(songId)) {
            return;
        }
        playbackQueue.insertNext(songId);
        onQueueMutated();
    }

    public void queueAddToEnd(String songId) {
        if (songId == null || !songInfoCache.containsKey(songId)) {
            return;
        }
        playbackQueue.append(songId);
        onQueueMutated();
    }

    public boolean moveQueueEntry(long entryId, int targetIndex, long expectedRevision) {
        boolean changed = playbackQueue.moveEntry(entryId, targetIndex, expectedRevision);
        if (changed) {
            onQueueMutated();
        }
        return changed;
    }

    public boolean removeQueueEntry(long entryId, long expectedRevision) {
        boolean changed = playbackQueue.removeEntry(entryId, expectedRevision);
        if (changed) {
            onQueueMutated();
        }
        return changed;
    }

    public boolean clearUpNext(long expectedRevision) {
        boolean changed = playbackQueue.clearUpNext(expectedRevision);
        if (changed) {
            onQueueMutated();
        }
        return changed;
    }

    private void onQueueMutated() {
        syncQueueMirror();
        markDirty();
        syncToClients();
        SongListUpdatePacket.broadcast(this);
    }

    public int getCurrentQueueIndex() {
        return currentQueueIndex;
    }

    public List<BlockPos> speakerLandmarks() {
        return getAutoConnectedSpeakers().stream().map(s->s.getPos()).limit(512).toList();
    }

    public List<BlockPos> screenLandmarks() {
        return getManagedWebScreens().stream().filter(s->s.isClusterOrigin()).map(s->s.getPos()).limit(512).toList();
    }

    public int getTotalSpeakerCount() {
        return getAutoConnectedSpeakers().size();
    }

    public int getManagedScreenCount() {
        return getManagedWebScreens().size();
    }

    /** 扫描范围内的巨幕 origin 数量（每簇 1 个）。 */
    public int getManagedScreenOriginCount() {
        int n = 0;
        for (WebScreenBlockEntity screen : getManagedWebScreens()) {
            if (screen != null && screen.isClusterOrigin()) {
                n++;
            }
        }
        return n;
    }

    /**
     * 将下一条普通播放指令声明为 MUSIC 所有者。
     * 不发送 stop/start 双切换；紧随其后的播放指令用一个新 epoch 原子替换旧音源。
     *
     * @return true 表示刚从屏幕音频切换到音乐音频
     */
    public boolean prepareMusicIntent() {
        boolean switched = audioOutputMode != AudioOutputMode.MUSIC;
        if (switched && isPlaying) stopPlayback();
        audioOutputMode = AudioOutputMode.MUSIC;
        screenAutoResumePending = false;
        if (!switched) {
            return false;
        }
        stageAudioUrl="";
        stageAudioUrlPlayerSet=false;
        applyStageScreenToNearbyScreens();

        isPlaying = false;
        currentAudioSource = "";
        sourceUrl = "";
        playProgress = 0;
        totalDuration = 0;
        playbackStartTime = 0L;
        playbackTimelineStartTime = 0L;
        markDirty();
        syncToClients();
        return true;
    }

    public String getStageScreenUrl() {
        return stageScreenUrl;
    }

    public String independentStageAudio() {
        return stageAudioUrlPlayerSet && audioOutputMode==AudioOutputMode.SCREEN ? stageAudioUrl : "";
    }

    public String getStageAudioUrl() {
        return stageAudioUrl;
    }

    public void setAudioOutputMode(AudioOutputMode mode) {
        AudioOutputMode safeMode = mode != null ? mode : AudioOutputMode.MUSIC;
        if (audioOutputMode == safeMode) {
            return;
        }

        boolean wasPlaying = isPlaying;
        audioOutputMode = safeMode;
        if (audioOutputMode != AudioOutputMode.SCREEN) {
            screenAutoResumePending = false;
        }

        if (audioOutputMode == AudioOutputMode.SCREEN) {
            applyStageScreenToNearbyScreens();
        }

        // 强制在新模式下重新解析音频来源，避免沿用旧模式状态。
        currentAudioSource = "";
        sourceUrl = "";
        playProgress = 0;

        if (wasPlaying) {
            stopPlayback();
            if (audioOutputMode == AudioOutputMode.SCREEN) {
                screenAutoResumePending = true;
            }
            startPlayback();
            if (audioOutputMode == AudioOutputMode.SCREEN && !isPlaying) {
                screenAutoResumePending = true;
            }
        }

        markDirty();
        syncToClients();
    }

    /**
     * 是否处于巨幕歌词模式（短协议 mqlyrics://）。
     */
    public boolean isStageLyricsMode() {
        return StageLyricsUrls.isLyricsUrl(stageScreenUrl);
    }

    /**
     * 开启歌词模式：舞台 URL 设为联机安全的短协议，推屏并广播元数据。
     */
    public void activateStageLyricsMode() {
        if (world == null || world.isClient()) {
            return;
        }
        if (audioOutputMode==AudioOutputMode.SCREEN) pushStage("", "");
        String marker = StageLyricsUrls.MARKER_URL;
        // 强制写入并推屏（即使 URL 已是标记也要再广播，便于重点）
        if (!Objects.equals(stageScreenUrl, marker)) {
            stageScreenUrl = marker;
            if (!stageAudioUrlPlayerSet) {
                stageAudioUrl = "";
            }
            markDirty();
        }
        applyStageScreenToNearbyScreens();
        syncToClients();
        broadcastStageLyricsIfActive();
    }

    /**
     * 歌词模式开启时，在播/停/切歌后同步各客户端歌词页。
     */
    public void broadcastStageLyricsIfActive() {
        if (world == null || world.isClient() || !(world instanceof ServerWorld serverWorld)) {
            return;
        }
        if (!isStageLyricsMode()) {
            return;
        }
        StageLyricsSyncPacket packet = buildStageLyricsSyncPacket(true);
        if (packet != null) {
            StageLyricsSyncPacket.broadcast(serverWorld, packet);
        }
        if (packet != null && packet.active() && (packet.lrc() == null || packet.lrc().isBlank())) {
            refreshStageLyricsBodyAsync();
        }
    }

    private static final java.util.concurrent.ThreadPoolExecutor MEDIA_WORKERS =
            new java.util.concurrent.ThreadPoolExecutor(3, 3, 30, java.util.concurrent.TimeUnit.SECONDS,
                    new java.util.concurrent.ArrayBlockingQueue<>(24),
                    Thread.ofPlatform().daemon().name("MiningQwQ-Media-", 0).factory());
    private final GenerationGate lyricsRequest = new GenerationGate();
    private long lastLyricsRequest;
    private String requestedLyricsId = "";

    private void refreshStageLyricsBodyAsync() {
        if (world == null || world.isClient() || !(world instanceof ServerWorld serverWorld)) {
            return;
        }
        ResolvedStageSong song = resolveCurrentStageSong();
        if (song == null || song.songId == null || song.songId.isBlank()) {
            stageLyricsSongId = "";
            stageLyricsLrc = "";
            stageLyricsTlyric = "";
            return;
        }
        final String songId = song.songId;
        final String title = song.title;
        final String artist = song.artist;
        long now = System.nanoTime();
        if (songId.equals(requestedLyricsId) && now - lastLyricsRequest < 5_000_000_000L) return;
        requestedLyricsId = songId;
        lastLyricsRequest = now;
        long request = lyricsRequest.advance();
        long session = worldSessionGeneration.capture();
        try {
            CompletableFuture.supplyAsync(() -> NeteaseMusicAPI.fetchLyricBundle(songId, title, artist), MEDIA_WORKERS)
                .thenAccept(bundle -> serverWorld.getServer().execute(() -> {
                    if (!canApplyAsyncResult(serverWorld, session, lyricsRequest, request)
                            || !isStageLyricsMode() || bundle == null) {
                        return;
                    }
                    ResolvedStageSong current = resolveCurrentStageSong();
                    if (current == null || !songId.equals(current.songId)) {
                        return;
                    }
                    stageLyricsSongId = songId;
                    stageLyricsLrc = bundle.lrc() != null ? bundle.lrc() : "";
                    stageLyricsTlyric = bundle.tlyric() != null ? bundle.tlyric() : "";
                    StageLyricsSyncPacket packet = buildStageLyricsSyncPacket(true);
                    if (packet != null) {
                        StageLyricsSyncPacket.broadcast(serverWorld, packet);
                    }
                }));
        } catch (java.util.concurrent.RejectedExecutionException busy) {
            requestedLyricsId = "";
        }
    }

    @Nullable
    private StageLyricsSyncPacket buildStageLyricsSyncPacket(boolean active) {
        ResolvedStageSong song = resolveCurrentStageSong();
        if (song == null || song.songId == null || song.songId.isBlank()) {
            return new StageLyricsSyncPacket(pos, "", "", "", 0L, 0L, false,
                    System.currentTimeMillis(), false, "", "");
        }
        long posMs = isPlaying ? getDisplayPlayProgress() : Math.max(0, playProgress);
        long durMs = totalDuration > 0 ? totalDuration : song.durationMs;
        String lrc = Objects.equals(stageLyricsSongId, song.songId) ? stageLyricsLrc : "";
        String tlyric = Objects.equals(stageLyricsSongId, song.songId) ? stageLyricsTlyric : "";
        return new StageLyricsSyncPacket(
                pos,
                song.songId,
                song.title,
                song.artist,
                posMs,
                durMs,
                isPlaying,
                System.currentTimeMillis(),
                active,
                lrc,
                tlyric);
    }

    /**
     * 服务端解析当前网易云曲目元数据（供歌词同步包）。
     */
    @Nullable
    private ResolvedStageSong resolveCurrentStageSong() {
        String songId = null;
        String title = "";
        String artist = "";
        long durationMs = 0L;

        if (currentQueueIndex >= 0 && currentQueueIndex < playQueue.size()) {
            songId = playQueue.get(currentQueueIndex);
        }
        if (songId == null || songId.isBlank()) {
            String fromUrl = NeteaseMusicAPI.extractSongIdFromUrl(sourceUrl);
            if (fromUrl != null && !fromUrl.isBlank()) {
                songId = fromUrl;
            } else if (sourceUrl != null && sourceUrl.matches("^\\d{6,}$")) {
                songId = sourceUrl.trim();
            }
        }
        if (songId == null || songId.isBlank()) {
            return null;
        }

        NeteaseMusicAPI.SongInfo info = songInfoCache.get(songId);
        if (info != null) {
            if (info.name != null && !info.name.isBlank()) {
                title = info.name.trim();
            }
            if (info.artist != null && !info.artist.isBlank()) {
                artist = info.artist.trim();
            }
            if (info.duration > 0L) {
                durationMs = info.duration;
            }
        }
        if (title.isBlank() && loadingSongName != null && !loadingSongName.isBlank()) {
            title = loadingSongName.trim();
        }
        if (title.isBlank()) {
            title = songId.matches("^\\d{6,}$") ? ("网易云 " + songId) : "未知歌曲";
        }
        if (durationMs <= 0L && totalDuration > 0) {
            durationMs = totalDuration;
        }
        return new ResolvedStageSong(songId, title, artist, durationMs);
    }

    private record ResolvedStageSong(String songId, String title, String artist, long durationMs) {
    }

    public void setStageScreenUrl(String url) {
        String sanitized = sanitizeStageScreenUrl(url);
        if (url != null && !url.isBlank() && sanitized.isEmpty()) return;
        if (Objects.equals(stageScreenUrl, sanitized)) {
            return;
        }

        stageScreenUrl = sanitized;

        // 切换 stage 网址相当于"换源"，自动尝试直链识别；若识别成功则视为"自动 audio"，
        // 否则清空 audioUrl 等待探针发现。
        String directAudio = StageAudioResolver.tryResolveDirect(sanitized);
        if (!stageAudioUrlPlayerSet) {
            if (directAudio != null) {
                stageAudioUrl = directAudio;
            } else {
                stageAudioUrl = "";
            }
        }

        if (world != null && !world.isClient()) {
            applyStageScreenToNearbyScreens();
            if (audioOutputMode == AudioOutputMode.SCREEN && (stageAudioUrl == null || stageAudioUrl.isBlank()
                    || directAudio != null)) {
                restartScreenAudioIfNeeded();
            }
            syncToClients();
        }

        markDirty();
    }

    /** Validate both fields before changing the active source or any screen. */
    public boolean pushStage(String page, String audio) {
        String url=sanitizeStageScreenUrl(page), track=sanitizeStageAudioUrl(audio);
        if (!page.isBlank() && url.isBlank() || !audio.isBlank() && track.isBlank()
                || !track.isEmpty() && url.isEmpty()) return false;
        boolean independent=!track.isEmpty();
        boolean changed=independent != (audioOutputMode==AudioOutputMode.SCREEN)
                || independent && !track.equals(stageAudioUrl);
        if (changed && isPlaying) stopPlayback();
        if (changed) {
            currentAudioSource=sourceUrl="";
            playProgress=totalDuration=0;
            screenAutoResumePending=false;
        }
        stagePlaybackReportedAtMs=0;
        stagePlaybackUrl="";
        stageScreenUrl=url;
        stageAudioUrl=track;
        stageAudioUrlPlayerSet=independent;
        audioOutputMode=independent ? AudioOutputMode.SCREEN : AudioOutputMode.MUSIC;
        if (independent && !isPlaying) startPlayback();
        else applyStageScreenToNearbyScreens();
        markDirty();
        syncToClients();
        return true;
    }

    public void setStageAudioUrl(String audioUrl) {
        String sanitized = sanitizeStageAudioUrl(audioUrl);
        if (audioUrl != null && !audioUrl.isBlank() && sanitized.isEmpty()) return;
        if (Objects.equals(stageAudioUrl, sanitized)) {
            return;
        }

        stageAudioUrl = sanitized;
        stageAudioUrlPlayerSet = !sanitized.isBlank();

        if (world != null && !world.isClient()) {
            if (audioOutputMode == AudioOutputMode.SCREEN) {
                restartScreenAudioIfNeeded();
            }
            syncToClients();
        }

        markDirty();
    }

    /**
     * 将舞台 URL / 显示模式 / 静音策略推送到范围内所有巨幕 origin。
     *
     * @return 成功推送的 origin 数量
     */
    public int applyStageScreenToNearbyScreens() {
        if (world == null || world.isClient()) {
            return 0;
        }

        String targetUrl = sanitizeStageScreenUrl(stageScreenUrl);
        ScreenDisplayMode mode = getScreenDisplayMode();
        boolean muteWeb = audioOutputMode==AudioOutputMode.SCREEN && stageAudioUrlPlayerSet;
        int pushed = 0;
        for (WebScreenBlockEntity screen : getManagedWebScreens()) {
            if (!screen.isClusterOrigin()) {
                continue;
            }
            screen.assignStage(pos);
            screen.setUrlAndSync(targetUrl);
            screen.setDisplayMode(mode);
            screen.setMuteWebAudio(muteWeb);
            if (audioOutputMode == AudioOutputMode.SCREEN && isPlaying) {
                screen.applyTimebase(playbackTimelineStartTime, playbackSyncEpoch);
            } else {
                screen.applyTimebase(0L, 0L);
            }
            pushed++;
        }
        return pushed;
    }

    private void restartScreenAudioIfNeeded() {
        if (audioOutputMode != AudioOutputMode.SCREEN) {
            return;
        }

        if (isPlaying) {
            currentAudioSource = "";
            sourceUrl = "";
            playProgress = 0;
            stopPlayback();
            screenAutoResumePending = true;
            startPlayback();
            if (!isPlaying) {
                screenAutoResumePending = true;
            }
            return;
        }

        if (!screenAutoResumePending) {
            return;
        }

        currentAudioSource = "";
        sourceUrl = "";
        playProgress = 0;
        startPlayback();
        if (!isPlaying) {
            screenAutoResumePending = true;
        }
    }

    private String sanitizeStageScreenUrl(String value) {
        String url = SafeUrlPolicy.screen(value, MAX_STAGE_URL_LENGTH, true);
        return StageAudioResolver.isEphemeralVideoCdnUrl(url) ? "" : url;
    }

    private String sanitizeStageAudioUrl(String value) {
        String url = SafeUrlPolicy.screen(value, MAX_STAGE_URL_LENGTH, false);
        return StageAudioResolver.isEphemeralVideoCdnUrl(url) ? "" : url;
    }

    public void renameConsole(String value) {
        String name = value.strip();
        if (name.isEmpty() || name.length() > 32 || name.chars().anyMatch(Character::isISOControl)) return;
        consoleDisplayName = name;
        markDirty();
        syncToClients();
    }

    public java.util.function.Predicate<BlockPos> lampOwnership() {
        var consoles = loadedConsolesForBinding();
        return lamp -> pickDeviceOwner(lamp, consoles, true) == this;
    }

    public String getConsoleDisplayName() {
        if (consoleDisplayName == null || consoleDisplayName.isBlank()) {
            ensureConsoleNameInitialized();
        }

        if (consoleDisplayName == null || consoleDisplayName.isBlank()) {
            return CONSOLE_NAME_PREFIX;
        }

        return consoleDisplayName;
    }

    @Override
    public Text getDisplayName() {
        return Text.literal(getConsoleDisplayName());
    }

    @Override
    public ScreenHandler createMenu(int syncId, PlayerInventory inventory, PlayerEntity player) {
        ensureSongLibraryRestored();
        return new MusicConsoleScreenHandler(syncId, inventory, this);
    }

    @Override
    public BlockPos getScreenOpeningData(net.minecraft.server.network.ServerPlayerEntity player) {
        return this.pos;
    }

    public boolean canPlayerUse(PlayerEntity player) {
        return player != null && !isRemoved() && player.getWorld() == world && player.squaredDistanceTo(pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5) <= 128.0 * 128.0;
    }

    private void syncToClients() {
        if (world != null && !world.isClient()) {
            world.updateListeners(pos, getCachedState(), getCachedState(), 3);
        }
    }

    private int calculateRealtimeProgress(long now) {
        long elapsed = now - playbackStartTime;
        int computed = (int) Math.max(0L, elapsed);
        int clamped = Math.max(playProgress, computed);
        if (totalDuration > 0) {
            clamped = Math.min(clamped, totalDuration);
        }
        return Math.max(0, clamped);
    }

    // ==================== NBT 数据持久化 ====================

    @Override
    protected void writeNbt(NbtCompound nbt, net.minecraft.registry.RegistryWrapper.WrapperLookup registryLookup) {
        super.writeNbt(nbt, registryLookup);

        nbt.putString("CurrentAudioSource", currentAudioSource);
        nbt.putString("SourceUrl", com.example.data.CatalogFields.playback(sourceUrl));
        // 运行时播放态禁止落盘：否则异常退档后 IsPlaying=1 + 过期时间戳，
        // 再进可能误触发调度/同步风暴。
        // 进度：仅在「明确暂停」语义下值得保留；正在播时写盘进度会随切歌频繁变脏。
        // 客户端同步见 toInitialChunkDataNbt，会覆盖为真实运行态。
        nbt.putBoolean("IsPlaying", false);
        // 长会话：盘上进度夹到合理范围，避免脏数据；正在播时进度不作为恢复依据
        // （再进后 isPlaying=false，canResume 仅当 progress>0 且有源 — 暂停态仍保留 progress）。
        int diskProgress = Math.max(0, playProgress);
        if (totalDuration > 0) {
            diskProgress = Math.min(diskProgress, totalDuration);
        }
        nbt.putInt("PlayProgress", diskProgress);
        nbt.putInt("TotalDuration", Math.max(0, totalDuration));
        nbt.putLong("PlaybackStartTime", 0L);
        nbt.putLong("PlaybackTimelineStartTime", 0L);
        nbt.putBoolean("IsLoadingSong", false);
        nbt.putString("LoadingSongName", "");
        nbt.putLong("PlaybackSyncEpoch", playbackSyncEpoch);
        nbt.putLong("PlacementOrder", placementOrder);
        nbt.putString("ConsoleDisplayName", consoleDisplayName != null ? consoleDisplayName : "");
        nbt.putString("StageScreenUrl", stageScreenUrl != null ? stageScreenUrl : "");
        nbt.putString("StageAudioUrl", stageAudioUrl != null ? stageAudioUrl : "");
        nbt.putBoolean("StageAudioUrlPlayerSet", stageAudioUrlPlayerSet);
        nbt.putString("AudioOutputMode",
                audioOutputMode != null ? audioOutputMode.name() : AudioOutputMode.MUSIC.name());
        nbt.putString("ScreenDisplayMode", getScreenDisplayMode().name());
        nbt.putInt("CurrentQueueIndex", currentQueueIndex);

        saveStringList(nbt, "ImportedSongs", importedSongs);
        saveStringList(nbt, "PlayQueue", playQueue);
        nbt.put("PlaybackQueueState", playbackQueue.writeNbt(new NbtCompound()));
        saveStringList(nbt, "PlaylistSongIds", new ArrayList<>(playlistSongIds));
        savePlaylists(nbt);
        nbt.putString("CurrentPlaylistId", currentPlaylistId != null ? currentPlaylistId : "");
        // 长会话炸档关键放大点：SongInfoCache 随曲库膨胀（实测 163 首约 30KB+），
        nbt.putInt("MicLevels",micLevels);
        nbt.putInt("MicDucking",ducking.id);
        timeline.save(nbt::putString);
        scenes.write(nbt::putString);
        // 每次切歌/ESC autosave 都把整表写进 region。曲目详情已进入世界级音乐资料库，
        // 盘上只保留 ID 列表；读档后由 restoreSongsFromPersistentLibrary 填回。
        // 仍写出空列表，避免旧读档逻辑对缺失键行为不一致。
        nbt.put("SongInfoCache", new NbtList());
        nbt.putBoolean("LoopPlaybackEnabled", loopPlaybackEnabled);
        nbt.putInt("MasterVolume", masterVolume);
        nbt.putInt("ScanRadius", CONTROL_HALF_SPAN_BLOCKS);
    }

    @Override
    public void readNbt(NbtCompound nbt, net.minecraft.registry.RegistryWrapper.WrapperLookup registryLookup) {
        super.readNbt(nbt, registryLookup);

        currentAudioSource = nbt.getString("CurrentAudioSource");
        sourceUrl = com.example.data.CatalogFields.playback(nbt.getString("SourceUrl"));
        isPlaying = nbt.getBoolean("IsPlaying");
        playProgress = nbt.getInt("PlayProgress");
        totalDuration = nbt.getInt("TotalDuration");
        playbackStartTime = nbt.getLong("PlaybackStartTime");
        playbackTimelineStartTime = nbt.contains("PlaybackTimelineStartTime")
                ? nbt.getLong("PlaybackTimelineStartTime")
                : playbackStartTime + SCHEDULE_BASE_LEAD_MS;
        isLoadingSong = nbt.contains("IsLoadingSong") && nbt.getBoolean("IsLoadingSong");
        loadingSongName = nbt.contains("LoadingSongName") ? nbt.getString("LoadingSongName") : "";
        playbackSyncEpoch = nbt.contains("PlaybackSyncEpoch") ? nbt.getLong("PlaybackSyncEpoch") : 0L;
        placementOrder = nbt.contains("PlacementOrder") ? nbt.getLong("PlacementOrder") : 0L;
        consoleDisplayName = nbt.contains("ConsoleDisplayName") ? nbt.getString("ConsoleDisplayName") : "";
        stageScreenUrl = sanitizeStageScreenUrl(nbt.contains("StageScreenUrl") ? nbt.getString("StageScreenUrl") : "");
        stageAudioUrl = sanitizeStageAudioUrl(nbt.contains("StageAudioUrl") ? nbt.getString("StageAudioUrl") : "");
        stageAudioUrlPlayerSet = !stageAudioUrl.isBlank() && (!nbt.contains("StageAudioUrlPlayerSet")
                || nbt.getBoolean("StageAudioUrlPlayerSet"));
        audioOutputMode = AudioOutputMode.fromString(
                nbt.contains("AudioOutputMode") ? nbt.getString("AudioOutputMode") : AudioOutputMode.MUSIC.name());
        screenDisplayMode = ScreenDisplayMode.fromString(
                nbt.contains("ScreenDisplayMode") ? nbt.getString("ScreenDisplayMode")
                        : ScreenDisplayMode.CONCERT.name());
        if (isPlaying && playbackSyncEpoch <= 0L) {
            playbackSyncEpoch = 1L;
        }
        currentQueueIndex = nbt.getInt("CurrentQueueIndex");

        importedSongs = loadStringList(nbt, "ImportedSongs");
        playQueue = loadStringList(nbt, "PlayQueue");
        boolean hasPlaybackQueueState = nbt.contains("PlaybackQueueState", NbtElement.COMPOUND_TYPE);
        if (hasPlaybackQueueState) {
            playbackQueue = ConsolePlaybackQueue.fromNbt(
                    nbt.getCompound("PlaybackQueueState"), queueSeed(pos));
        } else {
            playbackQueue = new ConsolePlaybackQueue(queueSeed(pos));
            playbackQueue.replaceContext(playQueue, currentQueueIndex);
        }
        playlistSongIds = new LinkedHashSet<>(loadStringList(nbt, "PlaylistSongIds"));
        loadPlaylists(nbt);
        currentPlaylistId = nbt.contains("CurrentPlaylistId") ? nbt.getString("CurrentPlaylistId") : "";
        loadSongInfoCache(nbt);
        loopPlaybackEnabled = nbt.contains("LoopPlaybackEnabled") ? nbt.getBoolean("LoopPlaybackEnabled") : true;
        if (!hasPlaybackQueueState) {
            playbackQueue.setMode(loopPlaybackEnabled ? PlaybackMode.REPEAT_ALL : PlaybackMode.SEQUENTIAL);
        }
        syncQueueMirror();
        masterVolume = nbt.contains("MasterVolume") ? nbt.getInt("MasterVolume") : 100;
        scanRadius = CONTROL_HALF_SPAN_BLOCKS;

        if (totalDuration > 0) {
            playProgress = Math.max(0, Math.min(playProgress, totalDuration));
        } else {
            playProgress = Math.max(0, playProgress);
        }

        if (nbt.contains("MicLevels")) micLevels=nbt.getInt("MicLevels");
        ducking=MicDucking.fromId(nbt.getInt("MicDucking"));
        scenes.load(key -> nbt.getString(key));
        // 仅在服务端读档时执行冷启动复位；客户端网络同步不能清掉播放态。
        boolean shouldSanitizeStartupState = (world == null || !world.isClient());
        if (shouldSanitizeStartupState) timeline.load(key -> nbt.getString(key));
        if (shouldSanitizeStartupState && isPlaying) {
            isPlaying = false;
            playbackStartTime = 0L;
            playbackTimelineStartTime = 0L;
        }
        if (shouldSanitizeStartupState) {
            isLoadingSong = false;
            loadingSongName = "";
        }

        if (shouldSanitizeStartupState) {
            songLibraryRestorePending = true;
        }
    }

    private void ensureSongLibraryRestored() {
        if (!songLibraryRestorePending || world == null || world.isClient()) {
            return;
        }

        restoreSongsFromWorldLibrary();
        songLibraryRestorePending = false;
    }

    // ==================== NBT 辅助方法 ====================

    private void saveStringList(NbtCompound nbt, String key, List<String> list) {
        NbtList nbtList = new NbtList();
        for (String s : list) {
            nbtList.add(net.minecraft.nbt.NbtString.of(s));
        }
        nbt.put(key, nbtList);
    }

    private List<String> loadStringList(NbtCompound nbt, String key) {
        List<String> list = new ArrayList<>();
        if (nbt.contains(key, NbtElement.LIST_TYPE)) {
            NbtList nbtList = nbt.getList(key, NbtElement.STRING_TYPE);
            for (int i = 0; i < nbtList.size(); i++) {
                list.add(nbtList.getString(i));
            }
        }
        return list;
    }

    private void savePlaylists(NbtCompound nbt) {
        NbtList list = new NbtList();
        for (Playlist playlist : playlists.values()) {
            if (playlist == null || playlist.playlistId() == null || playlist.playlistId().isBlank()) {
                continue;
            }
            NbtCompound pNbt = new NbtCompound();
            pNbt.putString("playlistId", playlist.playlistId());
            pNbt.putString("name", playlist.name() != null ? playlist.name() : "");
            pNbt.putString("source", playlist.source() != null ? playlist.source() : "local");
            saveStringList(pNbt, "trackSongIds", new ArrayList<>(playlist.trackSongIds()));
            list.add(pNbt);
        }
        nbt.put("Playlists", list);
    }

    private void loadPlaylists(NbtCompound nbt) {
        playlists.clear();
        if (!nbt.contains("Playlists", NbtElement.LIST_TYPE)) {
            return;
        }
        NbtList list = nbt.getList("Playlists", NbtElement.COMPOUND_TYPE);
        for (int i = 0; i < list.size(); i++) {
            NbtCompound pNbt = list.getCompound(i);
            String playlistId = pNbt.getString("playlistId");
            if (playlistId.isBlank() || SINGLES_PLAYLIST_ID.equals(playlistId)) {
                continue;
            }
            String name = pNbt.contains("name") ? pNbt.getString("name") : playlistId;
            String source = pNbt.contains("source") ? pNbt.getString("source") : "local";
            Set<String> trackIds = new LinkedHashSet<>(loadStringList(pNbt, "trackSongIds"));
            playlists.put(playlistId, new Playlist(playlistId, name, source, trackIds));
        }
    }

    private void loadSongInfoCache(NbtCompound nbt) {
        songInfoCache.clear();
        if (nbt.contains("SongInfoCache", NbtElement.LIST_TYPE)) {
            NbtList list = nbt.getList("SongInfoCache", NbtElement.COMPOUND_TYPE);
            for (int i = 0; i < list.size(); i++) {
                NbtCompound songNbt = list.getCompound(i);
                NeteaseMusicAPI.SongInfo song = new NeteaseMusicAPI.SongInfo();
                song.id = songNbt.getString("id");
                song.name = songNbt.getString("name");
                song.artist = songNbt.getString("artist");
                song.album = songNbt.getString("album");
                song.playUrl = com.example.data.CatalogFields.url(songNbt.getString("playUrl"), 4096);
                song.duration = songNbt.getLong("duration");
                song.albumPic = com.example.data.CatalogFields.url(songNbt.contains("albumPic") ? songNbt.getString("albumPic") : "", 2048);
                if (song.id != null && !song.id.isEmpty()) {
                    songInfoCache.put(song.id, song);
                }
            }
        }

        // 注意：readNbt 阶段不做全局库写盘，避免在读档/区块加载期触发重 I/O。
    }

    private void restoreSongsFromWorldLibrary() {
        if (!(world instanceof ServerWorld serverWorld)) {
            return;
        }

        WorldMusicLibraryState worldState = WorldMusicLibraryService.get(serverWorld);
        String migrationKey = serverWorld.getRegistryKey().getValue() + ":" + pos.toShortString();
        if (!worldState.hasMigratedConsole(migrationKey)) {
            List<WorldSong> legacySongs = new ArrayList<>();
            for (NeteaseMusicAPI.SongInfo song : songInfoCache.values()) {
                WorldSong converted = WorldSong.fromSongInfo(song);
                if (converted != null && converted.isValid()) {
                    legacySongs.add(converted);
                }
            }
            List<WorldPlaylist> legacyPlaylists = new ArrayList<>();
            for (Playlist playlist : playlists.values()) {
                if (playlist != null && playlist.playlistId() != null && !playlist.playlistId().isBlank()) {
                    legacyPlaylists.add(new WorldPlaylist(
                            playlist.playlistId(), playlist.name(), playlist.source(),
                            new ArrayList<>(playlist.trackSongIds()), ""));
                }
            }
            worldState.mergeLegacyConsole(migrationKey, legacySongs, importedSongs, legacyPlaylists);
        }

        lastLibraryRevision = worldState.getRevision();
        boolean changed = false;
        LinkedHashMap<String, NeteaseMusicAPI.SongInfo> restoredCache = new LinkedHashMap<>();
        for (WorldSong song : worldState.songsSnapshot().values()) {
            restoredCache.put(song.id(), song.toSongInfo());
        }
        if (!songInfoCache.keySet().equals(restoredCache.keySet())) {
            changed = true;
        }
        songInfoCache.clear();
        songInfoCache.putAll(restoredCache);

        List<String> restoredLibrary = new ArrayList<>(worldState.librarySongIdsSnapshot());
        if (!importedSongs.equals(restoredLibrary)) {
            importedSongs = restoredLibrary;
            changed = true;
        }
        playlistSongIds = new LinkedHashSet<>(restoredLibrary);

        LinkedHashMap<String, Playlist> restoredPlaylists = new LinkedHashMap<>();
        for (WorldPlaylist playlist : worldState.playlistsSnapshot()) {
            restoredPlaylists.put(playlist.playlistId(), new Playlist(
                    playlist.playlistId(), playlist.name(), playlist.source(),
                    new LinkedHashSet<>(playlist.trackSongIds())));
        }
        if (!playlists.equals(restoredPlaylists)) {
            playlists = restoredPlaylists;
            changed = true;
        }

        if (playQueue.isEmpty() && !importedSongs.isEmpty() && populateQueueFromImportedSongs(false)) {
            changed = true;
        }

        if (changed) {
            markDirty();
            if (!serverWorld.getPlayers().isEmpty()) {
                syncToClients();
                SongListUpdatePacket.broadcast(this);
            }
        }
    }

    private void persistSongToWorldCatalog(NeteaseMusicAPI.SongInfo song, boolean addToLibrary) {
        if (!(world instanceof ServerWorld serverWorld)) {
            return;
        }
        WorldSong converted = WorldSong.fromSongInfo(song);
        if (converted == null || !converted.isValid()) {
            return;
        }
        WorldMusicLibraryState worldState = WorldMusicLibraryService.get(serverWorld);
        worldState.upsertCatalogSong(converted);
        if (addToLibrary) {
            worldState.addToLibrary(converted.id());
        }
    }

    private void removeSongFromWorldLibrary(String songId) {
        if (world instanceof ServerWorld serverWorld) {
            WorldMusicLibraryService.get(serverWorld).removeSong(songId);
        }
    }

    private void renameSongInWorldLibrary(String songId, String newName) {
        if (world instanceof ServerWorld serverWorld) {
            WorldMusicLibraryService.get(serverWorld).renameSong(songId, newName);
        }
    }

    private void persistPlaylistToWorldLibrary(Playlist playlist) {
        if (!(world instanceof ServerWorld serverWorld) || playlist == null) {
            return;
        }
        WorldMusicLibraryState worldState = WorldMusicLibraryService.get(serverWorld);
        worldState.putPlaylist(new WorldPlaylist(
                playlist.playlistId(), playlist.name(), playlist.source(),
                new ArrayList<>(playlist.trackSongIds()), ""));
    }

    private void removePlaylistFromWorldLibrary(String playlistId) {
        if (world instanceof ServerWorld serverWorld) {
            WorldMusicLibraryService.get(serverWorld).removePlaylist(playlistId);
        }
    }

    private static long queueSeed(BlockPos pos) {
        return pos != null ? pos.asLong() ^ 0x4D5157514C4F4E47L : 0x4D5157514C4F4E47L;
    }

    private void syncQueueMirror() {
        playQueue = new ArrayList<>(playbackQueue.songIds());
        currentQueueIndex = playbackQueue.currentIndex();
        loopPlaybackEnabled = playbackQueue.mode() != PlaybackMode.SEQUENTIAL;
    }

    private NeteaseMusicAPI.SongInfo copySong(NeteaseMusicAPI.SongInfo src) {
        if (src == null) {
            return null;
        }
        NeteaseMusicAPI.SongInfo copy = new NeteaseMusicAPI.SongInfo();
        copy.id = src.id;
        copy.name = src.name;
        copy.artist = src.artist;
        copy.album = src.album;
        copy.playUrl = src.playUrl;
        copy.duration = src.duration;
        copy.albumPic = src.albumPic;
        return copy;
    }

    private boolean isSameSong(NeteaseMusicAPI.SongInfo a, NeteaseMusicAPI.SongInfo b) {
        if (a == b) {
            return true;
        }
        if (a == null || b == null) {
            return false;
        }
        return Objects.equals(a.id, b.id)
                && Objects.equals(a.name, b.name)
                && Objects.equals(a.artist, b.artist)
                && Objects.equals(a.album, b.album)
                && Objects.equals(a.playUrl, b.playUrl)
                && Objects.equals(a.albumPic, b.albumPic)
                && a.duration == b.duration;
    }

    // ==================== 网络同步 ====================

    @Nullable
    @Override
    public Packet<ClientPlayPacketListener> toUpdatePacket() {
        return BlockEntityUpdateS2CPacket.create(this);
    }

    @Override
    public NbtCompound toInitialChunkDataNbt(net.minecraft.registry.RegistryWrapper.WrapperLookup registryLookup) {
        NbtCompound nbt = createNbt(registryLookup);
        // writeNbt 为存盘安全会把播放态清零；客户端 chunk/更新包必须拿到真实运行态，
        // 否则播放页永远显示「暂无歌曲 / 待机」。
        nbt.remove(ShowTimeline.KEY);
        for (int slot=0;slot<4;slot++) nbt.remove("ShowLook"+slot);
        nbt.putBoolean("IsPlaying", isPlaying);
        nbt.putInt("PlayProgress", Math.max(0, playProgress));
        nbt.putInt("TotalDuration", Math.max(0, totalDuration));
        nbt.putLong("PlaybackStartTime", playbackStartTime);
        nbt.putLong("PlaybackTimelineStartTime", playbackTimelineStartTime);
        nbt.putBoolean("IsLoadingSong", isLoadingSong);
        nbt.putString("LoadingSongName", loadingSongName != null ? loadingSongName : "");
        nbt.putString("CurrentAudioSource", currentAudioSource != null ? currentAudioSource : "");
        nbt.putString("SourceUrl", "local".equalsIgnoreCase(currentAudioSource) ? "" : com.example.data.CatalogFields.playback(sourceUrl));
        nbt.putInt("CurrentQueueIndex", currentQueueIndex);
        return nbt;
    }

}
