package com.example.audio;

import com.example.util.SafeUrlPolicy;
import net.fabricmc.loader.api.FabricLoader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.sound.sampled.AudioFileFormat;
import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioInputStream;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.DataLine;
import javax.sound.sampled.FloatControl;
import javax.sound.sampled.LineUnavailableException;
import javax.sound.sampled.SourceDataLine;
import javax.sound.sampled.UnsupportedAudioFileException;
import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Locale;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 网易云等源：下载到本地缓存再播放。
 * 解码：MP3（mp3spi）、AAC（javasound-aac）、FLAC（jflac-codec）、WAV/PCM（JDK）。
 *
 * 音频播放器 - 客户端音频播放实现
 *
 * 职责：
 * 1. 播放本地文件和网络音频
 * 2. 支持延迟补偿同步（playWithOffset）
 * 3. 本地文件安全校验
 * 4. 压缩格式（MP3/AAC/FLAC）时间同步支持
 * 5. 支持音量和音高调整
 */
public class AudioPlayer {
    private static final Logger LOGGER = LoggerFactory.getLogger(AudioPlayer.class);
    private String audioSource;
    private String sourceUrl;
    private SourceDataLine dataLine;
    private AudioInputStream audioStream;
    private volatile boolean isPlaying;
    private volatile boolean isPaused;
    private Thread playbackThread;
    private long totalMicroseconds;
    private long currentMicroseconds;

    // 音频格式信息
    private int sampleRate;
    private int channels;
    private int bitsPerSample;

    // 主音量 (0.0 - 1.0)
    private float masterVolume = 1.0f;

    // 音高调整 (0.5 - 2.0, 1.0 = 正常)
    private float pitch = 1.0f;

    // 立体声声像 (-1.0 左, 1.0 右)
    private float pan = 0.0f;

    // 声道选择（全/左/右）
    private volatile SpeakerChannelMode channelMode = SpeakerChannelMode.BOTH;

    // 轻量四段软件EQ（线性增益）
    private volatile float eqSubBassGain = 1.0f;
    private volatile float eqBassGain = 1.0f;
    private volatile float eqPresenceGain = 1.0f;
    private volatile float eqAirGain = 1.0f;
    private volatile float eqOutputTrim = 1.0f;

    // 每声道滤波状态：0=左/单声道, 1=右
    private final float[] eqLpSubState = new float[] { 0.0f, 0.0f };
    private final float[] eqLpBassState = new float[] { 0.0f, 0.0f };
    private final float[] eqLpPresenceState = new float[] { 0.0f, 0.0f };
    private volatile float eqSubAlpha = 0.0f;
    private volatile float eqBassAlpha = 0.0f;
    private volatile float eqPresenceAlpha = 0.0f;
    private volatile int eqConfiguredSampleRate = -1;

    // 同步相关
    private long syncOffsetMs = 0; // 延迟补偿偏移量（毫秒）
    private boolean syncMode = false; // 是否处于同步模式
    private long syncTimelineAnchorMs = 0; // 服务器时间轴锚点（毫秒）
    private long scheduledStartTimeMs = 0; // 服务器调度的开播时间戳（毫秒）
    private long actualSkipMs = 0; // 实际跳过的毫秒数（用于误差计算）
    private volatile boolean stopRequested = false; // 初始化阶段中止标记
    private final Object cleanupLock = new Object();

    // 进度相关
    private volatile long playbackBaseMicroseconds = 0;

    // 允许的文件扩展名（白名单）
    private static final Set<String> ALLOWED_EXTENSIONS = new HashSet<>(Arrays.asList(
            "wav", "mp3", "ogg", "flac", "aac", "m4a", "wma"));

    // 最大文件大小（100MB）
    private static final long MAX_FILE_SIZE = 100 * 1024 * 1024;

    // HTTP连接超时（毫秒）：播放路径需快速失败回落，避免「进度在走但无声」的卡顿窗口
    private static final int HTTP_CONNECT_TIMEOUT = 5000;
    private static final int HTTP_READ_TIMEOUT = 15000;

    // 下载与缓存配置
    private static final String CACHE_RELATIVE_PATH = "mods/miningqwq/cache";
    private static final int DOWNLOAD_BUFFER_SIZE = 32 * 1024;
    private static final long DOWNLOAD_PROGRESS_STEP_BYTES = 1024 * 1024;
    private static final Pattern SONG_ID_PATTERN = Pattern.compile("[?&]id=(\\d+)");
    private static final ConcurrentHashMap<String, Object> CACHE_DOWNLOAD_LOCKS = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, Long> CACHE_DECODE_VALIDATION_SIGNATURES = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, Long> SONG_FAILURE_BACKOFF_UNTIL_MS = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, String> SONG_FAILURE_BACKOFF_REASON = new ConcurrentHashMap<>();
    private static final ExecutorService NETEASE_MATERIALIZATION_EXECUTOR = Executors.newFixedThreadPool(3, runnable -> {
        Thread thread = new Thread(runnable, "mq-netease-materialize");
        thread.setDaemon(true);
        return thread;
    });
    private static final NeteaseMaterializationCoordinator NETEASE_MATERIALIZATION_COORDINATOR =
            new NeteaseMaterializationCoordinator(NETEASE_MATERIALIZATION_EXECUTOR);
    private static final ExecutorService NETEASE_RESOLVE_EXECUTOR = Executors.newCachedThreadPool(runnable -> {
        Thread thread = new Thread(runnable, "mq-netease-resolve");
        thread.setDaemon(true);
        return thread;
    });
    private static final long FRESH_URL_FOREGROUND_TIMEOUT_MS = 8_000L;
    private static final long REQUESTED_SHARED_URL_WAIT_MS = 2_500L;
    private static final long SONG_FAILURE_BACKOFF_MS = 25_000L;
    private static final int CACHE_DECODE_PROBE_BYTES = 192 * 1024;
    private static final int CACHE_DECODE_MIN_ACCEPT_BYTES = 4096;
    private static final int CACHE_MAX_SONG_FILES = 180;
    private static final int CACHE_TRIM_TO_SONG_FILES = 140;
    // 缓存大小限制：1.5 GB（字节）
    private static final long CACHE_MAX_SIZE_BYTES = 1_610_612_736L; // 1.5 GB
    // 清理目标：保留到 1.2 GB 以内
    private static final long CACHE_TRIM_TO_SIZE_BYTES = 1_288_490_189L; // 1.2 GB
    private static final long CACHE_CLEANUP_INTERVAL_MS = 10 * 60 * 1000L;
    private static final Object CACHE_MAINTENANCE_LOCK = new Object();
    private static volatile long lastCacheCleanupTimeMs = 0L;

    // 播放格式回退配置
    private static final float DEFAULT_SAMPLE_RATE = 44100.0f;
    private static final int[] FALLBACK_SAMPLE_RATES = new int[] { 48000, 44100, 32000, 24000, 22050 };
    private static final long MIN_SYNC_SKIP_MS = 10L;
    private static final long MIN_SYNC_REALIGN_MS = 8L;
    // 无调度时间时保守追平，避免异常时间轴导致过度跳播。
    private static final long MAX_PRESTART_CATCHUP_MS = 2500L;
    private static final boolean ENABLE_RUNTIME_SYNC_CORRECTION = false;
    private static final long REALTIME_SYNC_CHECK_INTERVAL_MS = 450L;
    private static final long REALTIME_SYNC_DRIFT_THRESHOLD_US = 12_000L;
    private static final long REALTIME_SYNC_MAX_CATCHUP_US = 8_000L;
    private static final long REALTIME_SYNC_MAX_SLOWDOWN_SLEEP_MS = 4L;
    private static final int FRAME_ALIGN_BUFFER_SIZE = 32768;
    private static final int PLAYBACK_WRITE_BUFFER_SIZE = 2048;
    private static final int MIN_LINE_BUFFER_BYTES = 4096;
    private static final int MAX_LINE_BUFFER_BYTES = 16384;
    private static final int TARGET_LINE_BUFFER_MS = 60;
    private static final long PRECISE_START_SLEEP_GUARD_MS = 2L;
    private static final long PRECISE_START_REALIGN_GUARD_MS = 6L;
    /** 软限幅起点（约 -1.3 dBFS），渐进压缩避免硬破音。 */
    private static final float LIMITER_THRESHOLD = 27800.0f;
    /** 软限幅天花板，略低于 16-bit 满幅。 */
    private static final float LIMITER_CEILING = 31800.0f;
    /** 低频合成 soft-knee 起点。 */
    private static final float LOW_BAND_SOFT_START = 17500.0f;
    private static final float LOW_BAND_SOFT_RANGE = 14000.0f;

    // EQ 分频点（Hz）：次低音 / kick 拳感 / 存在感 / 空气感
    // 80Hz 让拳感段更干净——消费级影院低音管理常见思路。
    private static final float EQ_SUB_CUTOFF_HZ = 80.0f;
    private static final float EQ_BASS_CUTOFF_HZ = 250.0f;
    private static final float EQ_PRESENCE_CUTOFF_HZ = 3200.0f;

    public AudioPlayer(String audioSource, String sourceUrl) {
        this.audioSource = audioSource;
        this.sourceUrl = sourceUrl;
        this.isPlaying = false;
        this.isPaused = false;
        this.totalMicroseconds = 0;
        this.currentMicroseconds = 0;
    }

    /**
     * 开始播放（普通模式）
     */
    public void play() {
        this.syncMode = false;
        this.syncTimelineAnchorMs = 0;
        this.scheduledStartTimeMs = 0;
        startWithOffset(0);
    }

    /**
     * 开始播放（带延迟补偿的同步模式）
     *
     * @param timelineAnchorTimestamp 时间轴锚点时间戳（毫秒，已换算为本地时钟）
     */
    public void playWithOffset(long timelineAnchorTimestamp) {
        playWithOffset(timelineAnchorTimestamp, 0L);
    }

    /**
     * 开始播放（带延迟补偿的同步模式 + 调度开播时间）
     *
     * @param timelineAnchorTimestamp 时间轴锚点（毫秒，已换算为本地时钟）
     * @param scheduledStartTime      调度开播时间（毫秒，已换算为本地时钟），<=0 时不做定点等待
     */
    public void playWithOffset(long timelineAnchorTimestamp, long scheduledStartTime) {
        long localTimestamp = System.currentTimeMillis();
        long offsetMs = Math.max(0, localTimestamp - timelineAnchorTimestamp);

        this.syncMode = true;
        this.syncTimelineAnchorMs = timelineAnchorTimestamp;
        this.scheduledStartTimeMs = Math.max(0L, scheduledStartTime);

        LOGGER.info("[AudioPlayer] Sync mode enabled. Timeline anchor: " + timelineAnchorTimestamp +
                ", Local timestamp: " + localTimestamp +
                ", Offset: " + offsetMs + "ms" +
                ", ScheduledStart: " + this.scheduledStartTimeMs);

        startWithOffset(offsetMs);
    }

    /**
     * 开始播放（带偏移量）
     *
     * @param offsetMs 偏移量（毫秒），正值表示需要跳过前面的内容
     */
    private void startWithOffset(long offsetMs) {
        try {
            if (stopRequested || Thread.currentThread().isInterrupted()) {
                LOGGER.info("[AudioPlayer] 启动已取消：检测到停止请求");
                return;
            }

            if (syncMode && syncTimelineAnchorMs > 0) {
                this.syncOffsetMs = computeDynamicSyncOffsetMs(offsetMs);
            } else {
                this.syncOffsetMs = Math.max(0, offsetMs);
                this.syncMode = this.syncOffsetMs > 0;
                this.syncTimelineAnchorMs = 0;
            }

            this.actualSkipMs = 0;
            this.currentMicroseconds = 0;
            this.playbackBaseMicroseconds = 0;
            this.totalMicroseconds = 0;

            if (audioSource.equals("local")) {
                playLocalFileWithOffset(syncOffsetMs);
            } else if (audioSource.equals("netease")) {
                playNeteaseMusicWithOffset(syncOffsetMs);
            } else {
                throw new IllegalArgumentException("不支持的音频源: " + audioSource);
            }
        } catch (Exception e) {
            LOGGER.error("[AudioPlayer] 播放失败: " + e.getMessage());
            LOGGER.error("[AudioPlayer] 播放失败: ", e);
        }
    }

    /**
     * 验证本地文件是否安全可播放
     *
     * @param filePath 文件路径
     * @return 验证结果，包含是否安全和错误信息
     */
    public static FileValidationResult validateLocalFile(String filePath) {
        if (filePath == null || filePath.trim().isEmpty()) {
            return new FileValidationResult(false, "文件路径不能为空");
        }

        filePath = filePath.trim();
        if (filePath.replace('\\', '/').startsWith("//"))
            return new FileValidationResult(false, "不允许网络共享路径");

        // 检查路径长度
        if (filePath.length() > 260) {
            return new FileValidationResult(false, "文件路径过长");
        }

        // 解析文件路径
        Path path;
        try {
            path = Paths.get(filePath);
        } catch (Exception e) {
            LOGGER.error("[AudioPlayer] 解析文件路径失败: " + e.getMessage());
            LOGGER.error("[AudioPlayer] 解析文件路径失败: ", e);
            return new FileValidationResult(false, "无效的文件路径: " + e.getMessage());
        }

        // 检查是否为绝对路径（禁止相对路径中的 .. ）
        if (!path.isAbsolute()) {
            return new FileValidationResult(false, "必须使用绝对路径");
        }

        // 规范化路径并检查目录遍历攻击
        try {
            Path normalizedPath = path.normalize();
            String normalizedStr = normalizedPath.toString();
            if (normalizedStr.contains("..") || normalizedStr.contains("~")) {
                return new FileValidationResult(false, "路径包含非法字符");
            }
        } catch (Exception e) {
            LOGGER.error("[AudioPlayer] 路径规范化失败: " + e.getMessage());
            LOGGER.error("[AudioPlayer] 路径规范化失败: ", e);
            return new FileValidationResult(false, "路径规范化失败: " + e.getMessage());
        }

        // 检查文件扩展名
        String fileName = path.getFileName().toString().toLowerCase();
        int lastDotIndex = fileName.lastIndexOf('.');
        if (lastDotIndex == -1 || lastDotIndex == fileName.length() - 1) {
            return new FileValidationResult(false, "文件缺少扩展名");
        }

        String extension = fileName.substring(lastDotIndex + 1);
        if (!ALLOWED_EXTENSIONS.contains(extension)) {
            return new FileValidationResult(false,
                    "不支持的文件格式: " + extension + "。支持的格式: " + String.join(", ", ALLOWED_EXTENSIONS));
        }

        // 检查文件是否存在
        File file = path.toFile();
        if (!file.exists()) {
            return new FileValidationResult(false, "文件不存在: " + filePath);
        }

        // 检查是否为文件（而非目录）
        if (!file.isFile()) {
            return new FileValidationResult(false, "路径不是文件");
        }

        // 检查文件大小
        long fileSize = file.length();
        if (fileSize == 0) {
            return new FileValidationResult(false, "文件为空");
        }
        if (fileSize > MAX_FILE_SIZE) {
            return new FileValidationResult(false,
                    "文件过大: " + (fileSize / 1024 / 1024) + "MB，最大允许: " + (MAX_FILE_SIZE / 1024 / 1024) + "MB");
        }

        // 检查文件是否可读
        if (!file.canRead()) {
            return new FileValidationResult(false, "无法读取文件（权限不足）");
        }

        return new FileValidationResult(true, filePath);
    }

    /**
     * 播放本地文件（带偏移量）
     */
    private void playLocalFileWithOffset(long offsetMs) throws Exception {
        long effectiveOffsetMs = computeDynamicSyncOffsetMs(offsetMs);
        this.syncOffsetMs = effectiveOffsetMs;

        // 先验证文件
        FileValidationResult validation = validateLocalFile(sourceUrl);
        if (!validation.isValid()) {
            throw new SecurityException("文件验证失败: " + validation.getErrorMessage());
        }

        File audioFile = new File(validation.getValidatedPath());
        LOGGER.info("[AudioPlayer] 本地播放: " + audioFile.getAbsolutePath() + "，偏移=" + effectiveOffsetMs + "ms");

        // 创建可直接输出到 SourceDataLine 的播放流（统一转换为 PCM）
        AudioInputStream stream = null;
        try {
            stream = createPlayableAudioStream(audioFile);
            this.audioStream = stream;

            // 在播放前尽可能估算总时长
            estimateTotalMicroseconds(stream, audioFile);

            // 如果有偏移量，使用时间/帧级跳过（对压缩格式更有效）
            if (effectiveOffsetMs > 0) {
                skipToOffsetTimeBased(effectiveOffsetMs);
            }

            if (stopRequested || Thread.currentThread().isInterrupted()) {
                LOGGER.info("[AudioPlayer] 播放初始化在偏移阶段被取消");
                safeCloseStream(stream);
                this.audioStream = null;
                return;
            }

            initAndPlay(stream);
        } catch (Exception e) {
            LOGGER.error("[AudioPlayer] 本地文件播放初始化失败: " + e.getMessage());
            LOGGER.error("[AudioPlayer] 本地文件播放初始化失败: ", e);
            safeCloseStream(stream);
            throw e;
        }
    }

    /**
     * 播放网易云音乐（带偏移量）。
     * <p>
     * 关键修复（日志 HTTP 403）：服务端下发的 CDN 直链带时效签名，客户端裸下会 403；
     * 且 CDN URL 不含 songId，无法走 outer 兜底。策略：
     * 1) 尽量解析 songId；2) 客户端按当前音源方案重新取链；3) 下载时带 Cookie/Referer；
     * 4) 再尝试原始 URL 与 outer 变体。
     */
    private void playNeteaseMusicWithOffset(long offsetMs) throws Exception {
        long dynamicOffsetMs = computeDynamicSyncOffsetMs(offsetMs);
        LOGGER.info("[AudioPlayer] 网易云播放请求，URL=" + sourceUrl + "，偏移=" + dynamicOffsetMs + "ms");
        String originalSourceUrl = this.sourceUrl;
        try {
            File cacheFile = resolveNeteaseToCacheFile();
            this.sourceUrl = cacheFile.getAbsolutePath();
            LOGGER.info("[AudioPlayer] 网易云缓存就绪，转本地播放: " + this.sourceUrl);
            playLocalFileWithOffset(offsetMs);
        } finally {
            this.sourceUrl = originalSourceUrl;
        }
    }

    private static boolean isForbiddenError(Throwable t) {
        Throwable c = t;
        while (c != null) {
            String m = c.getMessage();
            if (m != null && (m.contains("403") || m.toUpperCase(Locale.ROOT).contains("FORBIDDEN"))) {
                return true;
            }
            c = c.getCause();
        }
        return false;
    }

    private static String trimUrlForLog(String url) {
        if (url == null) {
            return "";
        }
        return url.length() > 120 ? url.substring(0, 120) + "…" : url;
    }

    /** 从 CDN 等非常规 URL 中尽力提取数字 songId（至少 6 位） */
    private static String extractSongIdLoose(String urlString) {
        if (urlString == null || urlString.isBlank()) {
            return null;
        }
        String fromQuery = extractSongIdFromUrl(urlString);
        if (fromQuery != null) {
            return fromQuery;
        }
        Matcher m = Pattern.compile("(?:^|[^0-9])(\\d{6,})(?:[^0-9]|$)").matcher(urlString);
        if (m.find()) {
            return m.group(1);
        }
        return null;
    }

    private String buildSongFailureBackoffKey(String originalUrl) {
        if (originalUrl == null || originalUrl.isBlank()) {
            return null;
        }

        String songId = extractSongIdFromUrl(originalUrl);
        if (songId != null && !songId.isBlank()) {
            return "song:" + songId;
        }

        return "url:" + md5Hex(originalUrl);
    }

    private boolean isSongInFailureBackoff(String backoffKey) {
        if (backoffKey == null || backoffKey.isBlank()) {
            return false;
        }

        Long blockedUntil = SONG_FAILURE_BACKOFF_UNTIL_MS.get(backoffKey);
        if (blockedUntil == null) {
            return false;
        }

        long now = System.currentTimeMillis();
        if (blockedUntil.longValue() <= now) {
            SONG_FAILURE_BACKOFF_UNTIL_MS.remove(backoffKey);
            SONG_FAILURE_BACKOFF_REASON.remove(backoffKey);
            return false;
        }

        long remainingMs = blockedUntil.longValue() - now;
        String reason = SONG_FAILURE_BACKOFF_REASON.get(backoffKey);
        if (reason != null && !reason.isBlank()) {
            LOGGER.error("[AudioPlayer] 歌曲处于短时熔断窗口，跳过重复拉流: " + backoffKey
                    + "，剩余=" + remainingMs + "ms，原因=" + reason);
        } else {
            LOGGER.error("[AudioPlayer] 歌曲处于短时熔断窗口，跳过重复拉流: " + backoffKey
                    + "，剩余=" + remainingMs + "ms");
        }
        return true;
    }

    private void clearSongFailureBackoff(String backoffKey) {
        if (backoffKey == null || backoffKey.isBlank()) {
            return;
        }

        SONG_FAILURE_BACKOFF_UNTIL_MS.remove(backoffKey);
        SONG_FAILURE_BACKOFF_REASON.remove(backoffKey);
    }

    private void markSongFailureBackoff(String backoffKey, Exception error) {
        if (backoffKey == null || backoffKey.isBlank()) {
            return;
        }

        long blockedUntil = System.currentTimeMillis() + SONG_FAILURE_BACKOFF_MS;
        SONG_FAILURE_BACKOFF_UNTIL_MS.put(backoffKey, blockedUntil);

        String reason = flattenErrorMessage(error);
        if (reason != null && !reason.isBlank()) {
            SONG_FAILURE_BACKOFF_REASON.put(backoffKey, reason);
            LOGGER.error("[AudioPlayer] 歌曲短时熔断已开启: " + backoffKey + "，持续 "
                    + SONG_FAILURE_BACKOFF_MS + "ms，原因=" + reason);
        } else {
            SONG_FAILURE_BACKOFF_REASON.remove(backoffKey);
            LOGGER.error("[AudioPlayer] 歌曲短时熔断已开启: " + backoffKey + "，持续 "
                    + SONG_FAILURE_BACKOFF_MS + "ms");
        }
    }

    private boolean shouldOpenSongFailureBackoff(Exception error) {
        if (error == null) {
            return false;
        }

        if (error instanceof UnsupportedAudioFileException) {
            return true;
        }

        String message = flattenErrorMessage(error).toLowerCase(Locale.ROOT);
        if (message.isBlank()) {
            return false;
        }

        return message.contains("music.163.com/404")
                || (message.contains(" 404") && message.contains("outer/url"))
                || message.contains("stream of unsupported format")
                || message.contains("not a mpeg stream")
                || message.contains("下载内容不是可播放音频")
                || message.contains("filesystemexception")
                || message.contains("另一个程序正在使用此文件");
    }

    private String flattenErrorMessage(Throwable error) {
        if (error == null) {
            return "";
        }

        StringBuilder sb = new StringBuilder();
        Throwable current = error;
        while (current != null) {
            String message = current.getMessage();
            if (message != null && !message.isBlank()) {
                if (sb.length() > 0) {
                    sb.append(" | ");
                }
                sb.append(message.replace('\n', ' ').replace('\r', ' '));
            }
            current = current.getCause();
        }

        return sb.toString();
    }

    /**
     * 下载网易云音频到本地缓存。
     *
     * @param knownSongId 曲目 id（缓存主键）；可为 null
     */
    private File downloadNeteaseToCache(String urlString) throws Exception {
        return downloadNeteaseToCache(urlString, null);
    }

    private File downloadNeteaseToCache(String urlString, String knownSongId) throws Exception {
        return downloadNeteaseToCache(urlString, knownSongId, false);
    }

    private File downloadNeteaseToCache(String urlString, String knownSongId, boolean verifiedFull)
            throws Exception {
        File cacheDir = getOrCreateCacheDir();
        String fileName = NeteasePlaybackPolicy.cacheFileName(
                buildSafeCacheFileNameStatic(urlString, knownSongId), verifiedFull);
        File cacheFile = new File(cacheDir, fileName);
        Set<String> preserveFileNames = new LinkedHashSet<>();
        preserveFileNames.add(fileName.toLowerCase(Locale.ROOT));
        preserveFileNames.add((fileName + ".part").toLowerCase(Locale.ROOT));
        runPeriodicCacheCleanup(cacheDir, preserveFileNames);

        String lockKey = cacheFile.getAbsolutePath().toLowerCase(Locale.ROOT);
        Object lock = CACHE_DOWNLOAD_LOCKS.computeIfAbsent(lockKey, k -> new Object());

        synchronized (lock) {
            if (cacheFile.exists() && cacheFile.isFile() && cacheFile.length() > 0) {
                if (isCacheFileReadableAudio(cacheFile)) {
                    touchCacheFile(cacheFile);
                    LOGGER.info("[AudioPlayer] 缓存命中: " + cacheFile.getAbsolutePath() + " (" + cacheFile.length()
                            + " bytes)");
                    return cacheFile;
                }

                // 历史版本可能留下损坏/非音频缓存，命中后会导致“部分歌曲无法播放”。
                LOGGER.error("[AudioPlayer] 缓存文件不可播放，删除并重新下载: " + cacheFile.getAbsolutePath());
                deleteFileQuietly(cacheFile, "删除损坏缓存失败");
            }

            File partFile = new File(cacheDir, fileName + ".part");
            Path validator = partFile.toPath().resolveSibling(fileName + ".part.meta");
            String identity = SafeUrlPolicy.digest(urlString) + " ";
            String saved = Files.isRegularFile(validator) && Files.size(validator) < 1024
                    ? Files.readString(validator) : "";
            String etag = saved.startsWith(identity) ? saved.substring(identity.length()) : "";
            if (!etag.matches("\"[!-~]{1,512}\"") || partFile.length() >= MAX_FILE_SIZE)
                Files.deleteIfExists(partFile.toPath());
            long existingBytes = (partFile.exists() && partFile.isFile()) ? partFile.length() : 0;

            LOGGER.info("[AudioPlayer] 开始下载网易云音频");

            LOGGER.info("[AudioPlayer] 目标缓存: " + cacheFile.getAbsolutePath());
            if (existingBytes > 0) {
                LOGGER.info("[AudioPlayer] 检测到未完成下载，尝试断点续传，已下载 " + existingBytes + " bytes");
            }

            HttpURLConnection connection = null;
            try {
                String requestUrl = urlString;
                connection = createDownloadConnection(requestUrl, existingBytes);
                if (existingBytes > 0) connection.setRequestProperty("If-Range", etag);
                int responseCode = connection.getResponseCode();

                int redirectCount = 0;
                while (isRedirectStatus(responseCode)) {
                    String location = connection.getHeaderField("Location");
                    if (location == null || location.trim().isEmpty()) {
                        throw new IOException("下载重定向失败：响应缺少 Location，HTTP " + responseCode + ", URL=" + requestUrl);
                    }

                    redirectCount++;
                    if (redirectCount > 5) {
                        throw new IOException("下载重定向次数过多（>5），最后URL=" + requestUrl);
                    }

                    String nextUrl = new URL(new URL(requestUrl), location).toString();
                    LOGGER.info("[AudioPlayer] 检测到重定向: HTTP " + responseCode + "，" +
                            "已检查目标地址" + "（第 " + redirectCount + " 次）");

                    connection.disconnect();
                    requestUrl = nextUrl;
                    connection = createDownloadConnection(requestUrl, existingBytes);
                if (existingBytes > 0) connection.setRequestProperty("If-Range", etag);
                    responseCode = connection.getResponseCode();
                }

                if (existingBytes > 0 && responseCode == 416) {
                    LOGGER.error("[AudioPlayer] 断点续传返回 416，删除临时分片并改为全量下载");
                    deleteFileQuietly(partFile, "删除无效断点分片失败");
                    existingBytes = 0;

                    connection.disconnect();
                    connection = createDownloadConnection(requestUrl, 0);
                    responseCode = connection.getResponseCode();

                    while (isRedirectStatus(responseCode)) {
                        String location = connection.getHeaderField("Location");
                        if (location == null || location.trim().isEmpty()) {
                            throw new IOException(
                                    "全量重试重定向失败：响应缺少 Location，HTTP " + responseCode + ", URL=" + requestUrl);
                        }

                        redirectCount++;
                        if (redirectCount > 5) {
                            throw new IOException("全量重试重定向次数过多（>5），最后URL=" + requestUrl);
                        }

                        String nextUrl = new URL(new URL(requestUrl), location).toString();
                        LOGGER.info("[AudioPlayer] 全量重试检测到重定向: HTTP " + responseCode + "，"
                                + "已检查目标地址" + "（第 " + redirectCount + " 次）");

                        connection.disconnect();
                        requestUrl = nextUrl;
                        connection = createDownloadConnection(requestUrl, 0);
                        responseCode = connection.getResponseCode();
                    }
                }

                boolean append = existingBytes > 0 && responseCode == HttpURLConnection.HTTP_PARTIAL;
                String responseTag = connection.getHeaderField("ETag");
                if (responseCode == 206 && (!append || !etag.equals(responseTag)
                        || !String.valueOf(connection.getHeaderField("Content-Range")).startsWith("bytes " + existingBytes + "-"))) {
                    Files.deleteIfExists(partFile.toPath());
                    throw new IOException("Invalid partial response");
                }

                if (responseCode != HttpURLConnection.HTTP_OK && responseCode != HttpURLConnection.HTTP_PARTIAL) {
                    throw new IOException("下载失败，HTTP " + responseCode + " - " + connection.getResponseMessage());
                }

                if (existingBytes > 0 && !append) {
                    LOGGER.info("[AudioPlayer] 服务器不支持断点续传，改为重新全量下载");
                    if (partFile.exists() && !partFile.delete()) {
                        LOGGER.error("[AudioPlayer] 无法删除旧的临时文件: " + partFile.getAbsolutePath());
                    }
                    existingBytes = 0;
                }

                long contentLength = connection.getContentLengthLong();
                long expectedTotalBytes = contentLength > 0 ? existingBytes + contentLength : -1;

                if (expectedTotalBytes > MAX_FILE_SIZE) {
                    Files.deleteIfExists(partFile.toPath());
                    throw new IOException("Audio exceeds limit");
                }
                if (!append) Files.deleteIfExists(partFile.toPath());
                Files.deleteIfExists(validator);
                if (responseTag != null && responseTag.matches("\"[!-~]{1,512}\""))
                    Files.writeString(validator, identity + responseTag, java.nio.file.StandardOpenOption.CREATE_NEW);
                long startTime = System.currentTimeMillis();
                long started = System.nanoTime();
                try (InputStream in = new BufferedInputStream(connection.getInputStream());
                        FileOutputStream out = new FileOutputStream(partFile, append)) {
                    byte[] buffer = new byte[DOWNLOAD_BUFFER_SIZE];
                    int read;
                    long downloadedBytes = existingBytes;
                    long nextProgressLog = downloadedBytes + DOWNLOAD_PROGRESS_STEP_BYTES;

                    while ((read = in.read(buffer)) != -1) {
                        if (Thread.currentThread().isInterrupted() || System.nanoTime() - started > 120_000_000_000L)
                            throw new java.io.InterruptedIOException("Download cancelled or timed out");
                        if (downloadedBytes + read > MAX_FILE_SIZE)
                            throw new java.io.EOFException("Audio exceeds limit");
                        out.write(buffer, 0, read);
                        downloadedBytes += read;

                        if (downloadedBytes >= nextProgressLog) {
                            logDownloadProgress(downloadedBytes, expectedTotalBytes, startTime);
                            nextProgressLog = downloadedBytes + DOWNLOAD_PROGRESS_STEP_BYTES;
                        }
                    }

                    if (expectedTotalBytes >= 0 && downloadedBytes != expectedTotalBytes) throw new IOException("Incomplete download");
                    out.getFD().sync();
                    logDownloadProgress(downloadedBytes, expectedTotalBytes, startTime);
                }

                if (!partFile.exists() || partFile.length() <= 0) {
                    throw new IOException("下载结果为空: " + partFile.getAbsolutePath());
                }

                Files.deleteIfExists(validator);
                movePartToCacheWithRetry(partFile.toPath(), cacheFile.toPath());

                if (!isCacheFileReadableAudio(cacheFile)) {
                    deleteFileQuietly(cacheFile, "删除不可播放下载结果失败");
                    throw new UnsupportedAudioFileException("下载内容不是可播放音频: " + cacheFile.getName());
                }

                touchCacheFile(cacheFile);
                LOGGER.info("[AudioPlayer] 下载完成: " + cacheFile.getAbsolutePath() + " (" + cacheFile.length()
                        + " bytes)");
                return cacheFile;
            } catch (Exception e) {
                if (e instanceof java.io.EOFException) {
                    Files.deleteIfExists(partFile.toPath());
                    Files.deleteIfExists(validator);
                }
                LOGGER.error("[AudioPlayer] 下载网易云音频失败: ", e);
                throw e;
            } finally {
                if (connection != null) {
                    connection.disconnect();
                }
            }
        }
    }

    private void movePartToCacheWithRetry(Path partPath, Path cachePath) throws IOException {
        IOException lastError = null;

        for (int attempt = 1; attempt <= 6; attempt++) {
            try {
                Files.move(partPath, cachePath, StandardCopyOption.REPLACE_EXISTING);
                return;
            } catch (IOException moveError) {
                // Windows 上目标被占用时 move 失败：改为 copy + 尽力删除 part
                try {
                    Files.copy(partPath, cachePath, StandardCopyOption.REPLACE_EXISTING);
                    try {
                        Files.deleteIfExists(partPath);
                    } catch (IOException ignored) {
                    }
                    return;
                } catch (IOException copyError) {
                    lastError = copyError;
                }
                lastError = moveError;
                if (attempt == 6) {
                    break;
                }
                try {
                    Thread.sleep(40L * attempt);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }

        if (lastError != null) {
            throw lastError;
        }
    }

    private boolean isCacheFileReadableAudio(File cacheFile) {
        if (cacheFile == null || !cacheFile.exists() || !cacheFile.isFile() || cacheFile.length() <= 0) {
            return false;
        }

        String cacheKey = cacheFile.getAbsolutePath().toLowerCase(Locale.ROOT);
        long signature = buildCacheValidationSignature(cacheFile);
        Long cachedSignature = CACHE_DECODE_VALIDATION_SIGNATURES.get(cacheKey);
        if (cachedSignature != null && cachedSignature.longValue() == signature) {
            return true;
        }

        try (AudioInputStream stream = createPlayableAudioStream(cacheFile)) {
            AudioFormat format = stream.getFormat();
            if (format == null || format.getChannels() <= 0 || format.getSampleRate() <= 0) {
                CACHE_DECODE_VALIDATION_SIGNATURES.remove(cacheKey);
                return false;
            }

            int frameSize = Math.max(1, format.getFrameSize());
            int probeTarget = Math.max(CACHE_DECODE_MIN_ACCEPT_BYTES,
                    Math.min(CACHE_DECODE_PROBE_BYTES, frameSize * 4096));
            int bufferSize = Math.max(4096, Math.min(16384, frameSize * 256));
            byte[] buffer = new byte[bufferSize];

            int decodedBytes = 0;
            int idleReads = 0;
            final int maxIdleReads = 24;
            while (decodedBytes < probeTarget) {
                int toRead = Math.min(buffer.length, probeTarget - decodedBytes);
                int read = stream.read(buffer, 0, toRead);
                if (read == -1) {
                    break;
                }

                if (read == 0) {
                    idleReads++;
                    if (idleReads >= maxIdleReads) {
                        break;
                    }
                    Thread.yield();
                    continue;
                }

                idleReads = 0;
                decodedBytes += read;
            }

            if (decodedBytes <= 0) {
                CACHE_DECODE_VALIDATION_SIGNATURES.remove(cacheKey);
                LOGGER.error("[AudioPlayer] 缓存完整性检查失败: " + cacheFile.getName() + " - 解码探测未读取到音频数据");
                return false;
            }

            CACHE_DECODE_VALIDATION_SIGNATURES.put(cacheKey, signature);
            return true;
        } catch (Exception e) {
            CACHE_DECODE_VALIDATION_SIGNATURES.remove(cacheKey);
            LOGGER.error("[AudioPlayer] 缓存完整性检查失败: " + cacheFile.getName() + " - " + e.getMessage());
            return false;
        }
    }

    private long buildCacheValidationSignature(File cacheFile) {
        long length = cacheFile.length();
        long modified = cacheFile.lastModified();
        return (length << 1) ^ modified;
    }

    private static boolean deleteFileQuietly(File file, String errorPrefix) {
        if (file == null || !file.exists()) {
            return false;
        }

        String cacheKey = file.getAbsolutePath().toLowerCase(Locale.ROOT);
        CACHE_DECODE_VALIDATION_SIGNATURES.remove(cacheKey);

        try {
            return Files.deleteIfExists(file.toPath());
        } catch (Exception e) {
            LOGGER.error("[AudioPlayer] " + errorPrefix + ": " + file.getAbsolutePath() + " - " + e.getMessage());
            return false;
        }
    }

    /**
     * 创建下载连接（支持断点续传）
     */
    private HttpURLConnection createDownloadConnection(String urlString, long resumeFromBytes) throws Exception {
        URL url = SafeUrlPolicy.resolve(urlString).toURL();
        HttpURLConnection connection = (HttpURLConnection) url.openConnection();
        connection.setConnectTimeout(HTTP_CONNECT_TIMEOUT);
        connection.setReadTimeout(HTTP_READ_TIMEOUT);
        connection.setRequestProperty("User-Agent",
                "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36");
        connection.setRequestProperty("Referer", buildRefererHeader(url));
        connection.setRequestProperty("Origin", "https://music.163.com");
        connection.setRequestProperty("Accept", "*/*");
        connection.setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8");
        // VIP/签名 CDN 常要求登录 Cookie；官方直连模式下附带本地 Cookie。
        // 安全：严格域名后缀白名单（endsWith），禁止 contains 子串匹配——
        // 否则恶意服务器注入 music.126.net.attacker.com 之类的 URL 会把 MUSIC_U 泄露出去
        try {
            NeteaseAudioSourceConfig cfg = NeteaseAudioSourceConfig.get();
            if (cfg != null && cfg.isAccountBridge() && cfg.hasCookie()) {
                String host = url.getHost() != null ? url.getHost().toLowerCase(Locale.ROOT) : "";
                if (SafeUrlPolicy.accountHost(url)) {
                    connection.setRequestProperty("Cookie", cfg.getCookie());
                }
            }
        } catch (Exception ignored) {
        }
        connection.setInstanceFollowRedirects(false);

        if (resumeFromBytes > 0) {
            connection.setRequestProperty("Range", "bytes=" + resumeFromBytes + "-");
            LOGGER.info("[AudioPlayer] 断点续传请求: Range=bytes=" + resumeFromBytes + "-");
        }

        return connection;
    }

    /**
     * 严格网易官方域名白名单（后缀精确匹配，防子串伪装）。
     * music.163.com / *.music.163.com / *.music.126.net / *.126.net / 163cn.tv
     */
    private static boolean isTrustedNeteaseHost(String host) {
        if (host == null || host.isBlank()) {
            return false;
        }
        String h = host.toLowerCase(Locale.ROOT);
        return h.equals("music.163.com") || h.endsWith(".music.163.com")
                || h.endsWith(".music.126.net") || h.endsWith(".126.net")
                || h.equals("163cn.tv") || h.endsWith(".163cn.tv");
    }

    private String buildRefererHeader(URL requestUrl) {
        if (requestUrl == null) {
            return "https://music.163.com/";
        }

        String host = requestUrl.getHost();
        if (host == null || host.isBlank()) {
            return "https://music.163.com/";
        }

        String hostLower = host.toLowerCase(Locale.ROOT);
        if (hostLower.contains("music.163.com") || hostLower.contains("music.126.net")
                || hostLower.equals("163cn.tv")) {
            return "https://music.163.com/";
        }

        return requestUrl.getProtocol() + "://" + host + "/";
    }

    private boolean isRedirectStatus(int responseCode) {
        return responseCode == HttpURLConnection.HTTP_MOVED_PERM
                || responseCode == HttpURLConnection.HTTP_MOVED_TEMP
                || responseCode == HttpURLConnection.HTTP_SEE_OTHER
                || responseCode == 307
                || responseCode == 308;
    }

    private void logDownloadProgress(long downloadedBytes, long expectedTotalBytes, long startTimeMs) {
        long elapsedMs = Math.max(1, System.currentTimeMillis() - startTimeMs);
        double speedKb = downloadedBytes / 1024.0 / (elapsedMs / 1000.0);

        if (expectedTotalBytes > 0) {
            double percent = (downloadedBytes * 100.0) / expectedTotalBytes;
            LOGGER.info(String.format(
                    "[AudioPlayer] 下载进度: %.2f%% (%d/%d bytes), 速度 %.1f KB/s",
                    percent,
                    downloadedBytes,
                    expectedTotalBytes,
                    speedKb));
        } else {
            LOGGER.info(String.format(
                    "[AudioPlayer] 下载进度: %d bytes, 速度 %.1f KB/s",
                    downloadedBytes,
                    speedKb));
        }
    }

    private File getOrCreateCacheDir() throws Exception {
        Path cachePath = resolveCacheDirPath();
        if (!Files.exists(cachePath)) {
            Files.createDirectories(cachePath);
            LOGGER.info("[AudioPlayer] 创建缓存目录: " + cachePath.toAbsolutePath());
        }

        if (!Files.isDirectory(cachePath)) {
            throw new IOException("缓存路径不是目录: " + cachePath.toAbsolutePath());
        }

        return cachePath.toFile();
    }

    private void runPeriodicCacheCleanup(File cacheDir, Set<String> preserveFileNames) {
        if (cacheDir == null || !cacheDir.exists() || !cacheDir.isDirectory()) {
            return;
        }

        synchronized (CACHE_MAINTENANCE_LOCK) {
            long now = System.currentTimeMillis();
            boolean intervalElapsed = (now - lastCacheCleanupTimeMs) >= CACHE_CLEANUP_INTERVAL_MS;

            File[] files = cacheDir.listFiles();
            if (files == null || files.length == 0) {
                if (intervalElapsed) {
                    lastCacheCleanupTimeMs = now;
                }
                return;
            }

            ArrayList<CacheAccessEntry> songEntries = new ArrayList<>();
            for (File file : files) {
                if (file == null || !file.isFile()) {
                    continue;
                }

                String fileNameLower = file.getName().toLowerCase(Locale.ROOT);
                if (!isManagedCacheSongFile(fileNameLower)) {
                    continue;
                }

                songEntries.add(new CacheAccessEntry(file, resolveCacheAccessTimeMillis(file)));
            }

            long totalSize = 0;
            for (CacheAccessEntry entry : songEntries) {
                totalSize += entry.file().length();
            }

            boolean overFileLimit = songEntries.size() > CACHE_MAX_SONG_FILES;
            boolean overSizeLimit = totalSize > CACHE_MAX_SIZE_BYTES;
            boolean overLimit = overFileLimit || overSizeLimit;

            if (!overLimit && !intervalElapsed) {
                return;
            }

            if (!overLimit) {
                lastCacheCleanupTimeMs = now;
                return;
            }

            // 双重限制：文件数量 + 磁盘大小
            int targetCount = Math.max(0, Math.min(CACHE_TRIM_TO_SONG_FILES, CACHE_MAX_SONG_FILES));
            long targetSize = CACHE_TRIM_TO_SIZE_BYTES;

            // 按最早访问优先排序
            songEntries.sort(Comparator.comparingLong(CacheAccessEntry::accessTimeMs));

            int deleted = 0;
            for (CacheAccessEntry entry : songEntries) {
                if ((!overFileLimit || songEntries.size() - deleted <= targetCount)
                        && (!overSizeLimit || totalSize <= targetSize)) break;

                String fileNameLower = entry.file().getName().toLowerCase(Locale.ROOT);
                if (preserveFileNames != null && preserveFileNames.contains(fileNameLower)) {
                    continue;
                }

                long removed = entry.file().length();
                if (deleteFileQuietly(entry.file(), "自动清理缓存失败")) {
                    totalSize -= removed;
                    deleted++;
                }
            }

            lastCacheCleanupTimeMs = now;

            if (deleted > 0) {
                long remainingMB = calculateRemainingCacheSize(cacheDir, preserveFileNames) / (1024 * 1024);
                LOGGER.info("[AudioPlayer] 缓存清理完成: " +
                        (overFileLimit ? "文件数 " + songEntries.size() + ">" + CACHE_MAX_SONG_FILES : "") +
                        (overSizeLimit
                                ? " 大小 " + (totalSize / (1024 * 1024)) + "MB>" + (CACHE_MAX_SIZE_BYTES / (1024 * 1024))
                                        + "MB"
                                : "")
                        +
                        "，已删除 " + deleted + " 个文件，当前剩余 " + remainingMB + "MB");
            } else {
                LOGGER.error("[AudioPlayer] 缓存达到上限但未成功删除文件，可能存在文件占用");
            }
        }
    }

    private long calculateRemainingCacheSize(File cacheDir, Set<String> preserveFileNames) {
        long total = 0;
        if (cacheDir != null && cacheDir.exists() && cacheDir.isDirectory()) {
            File[] files = cacheDir.listFiles();
            if (files != null) {
                for (File f : files) {
                    if (f != null && f.isFile() && isManagedCacheSongFile(f.getName().toLowerCase(Locale.ROOT))) {
                        total += f.length();
                    }
                }
            }
        }
        return total;
    }

    private static boolean isManagedCacheSongFile(String fileNameLower) {
        if (fileNameLower == null || fileNameLower.isBlank()) {
            return false;
        }

        if (!(fileNameLower.startsWith("song_") || fileNameLower.startsWith("url_"))) {
            return false;
        }

        if (fileNameLower.endsWith(".part") || fileNameLower.endsWith(".part.meta")) {
            return false;
        }

        return true;
    }

    static File findExistingPlayableSongCache(File cacheDir, String songId, Predicate<File> playableCheck) {
        String numericSongId = normalizeNumericSongId(songId);
        if (cacheDir == null || !cacheDir.isDirectory() || numericSongId == null || playableCheck == null) {
            return null;
        }

        String prefix = ("song_" + numericSongId).toLowerCase(Locale.ROOT);
        File[] candidates = cacheDir.listFiles(file -> {
            if (file == null || !file.isFile()) {
                return false;
            }
            String name = file.getName().toLowerCase(Locale.ROOT);
            if (name.endsWith(".part") || !name.startsWith(prefix) || name.length() <= prefix.length()) {
                return false;
            }
            char delimiter = name.charAt(prefix.length());
            return delimiter == '.' || delimiter == '_';
        });
        if (candidates == null || candidates.length == 0) {
            return null;
        }

        Arrays.sort(candidates, Comparator.comparingLong(File::lastModified).reversed());
        for (File candidate : candidates) {
            if (playableCheck.test(candidate)) {
                return candidate;
            }
        }
        return null;
    }

    private static long resolveCacheAccessTimeMillis(File file) {
        if (file == null) {
            return 0L;
        }

        try {
            BasicFileAttributes attributes = Files.readAttributes(file.toPath(), BasicFileAttributes.class);
            FileTime accessTime = attributes.lastAccessTime();
            if (accessTime != null && accessTime.toMillis() > 0L) {
                return accessTime.toMillis();
            }

            FileTime modifiedTime = attributes.lastModifiedTime();
            if (modifiedTime != null && modifiedTime.toMillis() > 0L) {
                return modifiedTime.toMillis();
            }
        } catch (Exception ignored) {
        }

        long modified = file.lastModified();
        return modified > 0L ? modified : 0L;
    }

    private void touchCacheFile(File file) {
        if (file == null || !file.exists() || !file.isFile()) {
            return;
        }

        long now = System.currentTimeMillis();
        FileTime nowTime = FileTime.fromMillis(now);

        try {
            try {
                Files.setAttribute(file.toPath(), "basic:lastAccessTime", nowTime);
            } catch (Exception ignored) {
                Files.setLastModifiedTime(file.toPath(), nowTime);
            }

            String cacheKey = file.getAbsolutePath().toLowerCase(Locale.ROOT);
            if (CACHE_DECODE_VALIDATION_SIGNATURES.containsKey(cacheKey)) {
                CACHE_DECODE_VALIDATION_SIGNATURES.put(cacheKey, buildCacheValidationSignature(file));
            }
        } catch (Exception e) {
            LOGGER.error("[AudioPlayer] 更新缓存访问时间失败: " + file.getAbsolutePath() + " - " + e.getMessage());
        }
    }

    private static final class CacheAccessEntry {
        private final File file;
        private final long accessTimeMs;

        private CacheAccessEntry(File file, long accessTimeMs) {
            this.file = file;
            this.accessTimeMs = accessTimeMs;
        }

        private File file() {
            return file;
        }

        private long accessTimeMs() {
            return accessTimeMs;
        }
    }

    public static int deleteCachedSongFiles(String songId, String playUrl) {
        try {
            Path cachePath = resolveCacheDirPath();
            if (!Files.exists(cachePath) || !Files.isDirectory(cachePath)) {
                return 0;
            }

            Set<String> exactNames = new LinkedHashSet<>();
            if (playUrl != null && !playUrl.isBlank()) {
                String safeName = buildSafeCacheFileNameStatic(playUrl);
                if (safeName != null && !safeName.isBlank()) {
                    exactNames.add(safeName.toLowerCase(Locale.ROOT));
                    exactNames.add((safeName + ".part").toLowerCase(Locale.ROOT));
                }
            }

            String numericSongId = normalizeNumericSongId(songId);
            String songPrefix = numericSongId != null ? ("song_" + numericSongId + "_").toLowerCase(Locale.ROOT) : null;

            int deleted = 0;
            File[] files = cachePath.toFile().listFiles();
            if (files == null || files.length == 0) {
                return 0;
            }

            for (File file : files) {
                if (file == null || !file.isFile()) {
                    continue;
                }

                String fileNameLower = file.getName().toLowerCase(Locale.ROOT);
                boolean matched = exactNames.contains(fileNameLower)
                        || (numericSongId != null && fileNameLower.startsWith("song_" + numericSongId + "."))
                        || (songPrefix != null && fileNameLower.startsWith(songPrefix));

                if (!matched) {
                    continue;
                }

                try {
                    if (Files.deleteIfExists(file.toPath())) {
                        CACHE_DECODE_VALIDATION_SIGNATURES.remove(file.getAbsolutePath().toLowerCase(Locale.ROOT));
                        deleted++;
                    }
                } catch (Exception e) {
                    LOGGER.error("[AudioPlayer] 删除缓存文件失败: " + file.getAbsolutePath() + " - " + e.getMessage());
                }
            }

            return deleted;
        } catch (Exception e) {
            LOGGER.error("[AudioPlayer] 清理歌曲缓存失败: " + e.getMessage());
            return 0;
        }
    }

    /**
     * 异步预下载下一首歌到本地缓存（切歌预缓存）。
     * 只做一次性尽力而为：不阻塞主线程，失败静默忽略。
     */
    public static void preCacheNeteaseSongAsync(String songId, String playUrl) {
        if (songId == null || songId.isBlank() || playUrl == null) {
            return;
        }
        String taskKey = (songId + "|" + playUrl).toLowerCase(Locale.ROOT);
        if (PRECACHE_INFLIGHT.contains(taskKey)) {
            return;
        }
        if (PRECACHE_INFLIGHT.size() >= 8 || !PRECACHE_INFLIGHT.add(taskKey)) return;
        NETEASE_MATERIALIZATION_EXECUTOR.execute(() -> {
            try {
                String url = playUrl.isBlank() ? NeteasePlaylistClient.refreshSongUrl(songId) : playUrl;
                if (url != null && !url.isBlank())
                    new AudioPlayer("precache", url).downloadNeteaseToCache(url, songId);
            } catch (Exception error) {
                LOGGER.debug("[AudioPlayer] Precache failed for {}", songId);
            } finally {
                PRECACHE_INFLIGHT.remove(taskKey);
            }
        });
    }

    private static final Set<String> PRECACHE_INFLIGHT = ConcurrentHashMap.newKeySet();

    public static void triggerImportCacheCleanup() {
        try {
            Path cachePath = resolveCacheDirPath();
            if (!Files.exists(cachePath) || !Files.isDirectory(cachePath)) {
                return;
            }

            File cacheDir = cachePath.toFile();
            File[] files = cacheDir.listFiles();
            if (files == null || files.length == 0) {
                return;
            }

            synchronized (CACHE_MAINTENANCE_LOCK) {
                ArrayList<CacheAccessEntry> songEntries = new ArrayList<>();
                for (File file : files) {
                    if (file == null || !file.isFile()) {
                        continue;
                    }
                    String fileNameLower = file.getName().toLowerCase(Locale.ROOT);
                    if (!isManagedCacheSongFile(fileNameLower)) {
                        continue;
                    }
                    songEntries.add(new CacheAccessEntry(file, resolveCacheAccessTimeMillis(file)));
                }

                songEntries.sort(Comparator.comparingLong(CacheAccessEntry::accessTimeMs));

                long remaining = songEntries.stream().mapToLong(e -> e.file().length()).sum();
                int deleted = 0;
                for (CacheAccessEntry entry : songEntries) {
                    long actualDeletedBytes = entry.file().length();
                    if (deleted >= songEntries.size() - CACHE_TRIM_TO_SONG_FILES
                            && remaining <= CACHE_MAX_SIZE_BYTES - CACHE_TRIM_TO_SIZE_BYTES) {
                        break;
                    }
                    if (deleteFileQuietly(entry.file(), "导入前缓存清理失败")) {
                        remaining -= actualDeletedBytes;
                        deleted++;
                    }
                }

                lastCacheCleanupTimeMs = System.currentTimeMillis();

                if (deleted > 0) {
                    LOGGER.info("[AudioPlayer] 导入前缓存清理完成: 已删除 " + deleted + " 个最早缓存文件");
                }
            }
        } catch (Exception e) {
            LOGGER.error("[AudioPlayer] 导入前缓存清理失败: " + e.getMessage());
        }
    }

    private static Path resolveCacheDirPath() {
        try {
            return FabricLoader.getInstance().getGameDir().resolve(CACHE_RELATIVE_PATH).normalize();
        } catch (Exception e) {
            LOGGER.error("[AudioPlayer] 获取 Minecraft 运行目录失败，回退到 user.dir: " + e.getMessage());
            return Paths.get(System.getProperty("user.dir", ".")).resolve(CACHE_RELATIVE_PATH).normalize();
        }
    }

    private static String normalizeNumericSongId(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }

        String trimmed = value.trim();
        for (int i = 0; i < trimmed.length(); i++) {
            if (!Character.isDigit(trimmed.charAt(i))) {
                return null;
            }
        }

        return trimmed;
    }

    private static String buildSafeCacheFileNameStatic(String urlString) {
        return buildSafeCacheFileNameStatic(urlString, null);
    }

    /**
     * @param knownSongId 已知曲目 id（优先）；禁止用 CDN 路径里的时间戳冒充 songId
     */
    private static String buildSafeCacheFileNameStatic(String urlString, String knownSongId) {
        String songId = normalizeNumericSongId(knownSongId);
        if (songId == null || songId.isBlank()) {
            songId = extractSongIdFromUrl(urlString);
        }
        // 不用 extractSongIdLoose：CDN 的 /20260804…/ 会被当成 id，导致缓存碎片与锁冲突
        if (songId != null && !songId.isBlank() && !looksLikeTimestampId(songId)) {
            String ext = extractExtensionFromUrl(urlString);
            return "song_" + songId + ext;
        }

        String hash = md5Hex(urlString != null ? urlString : "");
        String shortHash = hash.length() > 12 ? hash.substring(0, 12) : hash;
        String ext = extractExtensionFromUrl(urlString);
        return "url_" + shortHash + ext;
    }

    /** 网易 CDN 路径常见 14 位时间戳（yyyyMMddHHmmss），不可作缓存主键。 */
    private static boolean looksLikeTimestampId(String id) {
        if (id == null || id.length() != 14) {
            return false;
        }
        for (int i = 0; i < id.length(); i++) {
            if (!Character.isDigit(id.charAt(i))) {
                return false;
            }
        }
        return id.startsWith("20");
    }

    /**
     * 将网易云/本地源物化为可本地打开的音频文件（多音箱共享缓存入口）。
     */
    public static File materializeLocalAudioFile(String audioSource, String sourceUrl) throws Exception {
        if (sourceUrl == null || sourceUrl.isBlank()) {
            throw new IOException("音频地址为空");
        }
        if ("local".equals(audioSource)) {
            FileValidationResult validation = validateLocalFile(sourceUrl);
            if (!validation.isValid()) {
                throw new SecurityException("文件验证失败: " + validation.getErrorMessage());
            }
            return new File(validation.getValidatedPath());
        }
        if ("netease".equals(audioSource)) {
            String songId = extractSongIdFromUrl(sourceUrl);
            if (songId == null || songId.isBlank()) {
                songId = extractSongIdLoose(sourceUrl);
            }
            String materializationKey = songId != null && !songId.isBlank()
                    ? "song:" + songId
                    : "url:" + md5Hex(sourceUrl);
            try {
                return NETEASE_MATERIALIZATION_COORDINATOR.getOrStart(materializationKey, () -> {
                    AudioPlayer helper = new AudioPlayer("netease", sourceUrl);
                    return helper.resolveNeteaseToCacheFile();
                }).get();
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw interrupted;
            } catch (ExecutionException executionError) {
                Throwable cause = executionError.getCause();
                if (cause instanceof Exception exception) {
                    throw exception;
                }
                if (cause instanceof Error error) {
                    throw error;
                }
                throw new IOException("网易云音频准备失败", cause);
            }
        }
        throw new IllegalArgumentException("不支持的音频源: " + audioSource);
    }

    /**
     * 打开可播放的 PCM 流（共享主时钟解码入口）。
     */
    public static AudioInputStream openPlayableAudioStream(File audioFile) throws Exception {
        AudioPlayer helper = new AudioPlayer("local", audioFile != null ? audioFile.getAbsolutePath() : "");
        return helper.createPlayableAudioStream(audioFile);
    }

    /**
     * 网易云：取链并下载/命中缓存，返回本地文件。
     */
    public File resolveNeteaseToCacheFile() throws Exception {
        String originalSourceUrl = this.sourceUrl;
        String songId = extractSongIdFromUrl(originalSourceUrl);
        if (songId == null || songId.isBlank()) {
            songId = extractSongIdLoose(originalSourceUrl);
        }
        boolean hasSongId = songId != null && !songId.isBlank();
        String backoffKey = hasSongId
                ? "song:" + songId
                : buildSongFailureBackoffKey(originalSourceUrl);
        Exception lastError = null;
        NeteaseAudioSourceConfig config = NeteaseAudioSourceConfig.get();
        NeteasePlaybackPolicy policy = NeteasePlaybackPolicy.forConfig(
                config.isAccountBridge(), config.hasCookie(), config.isRejectTrialInAccountMode());

        File cacheDir = hasSongId ? getOrCreateCacheDir() : null;
        if (hasSongId) {
            File fullCache = findExistingPlayableSongCache(cacheDir, songId,
                    file -> NeteasePlaybackPolicy.isVerifiedFullCacheName(file.getName())
                            && isCacheFileReadableAudio(file));
            if (fullCache != null) {
                return reuseNeteaseCache(fullCache, backoffKey);
            }

            // 已经收到或正在等待的共享完整版优先于来源未确认的旧缓存和外链。
            SharedPlayUrlCache.SharedUrl shared = SharedPlayUrlCache.awaitExpected(
                    songId, REQUESTED_SHARED_URL_WAIT_MS);
            if (shared != null && shared.valid()) {
                try {
                    File cacheFile = downloadShared(shared.url());
                    clearSongFailureBackoff(backoffKey);
                    return cacheFile;
                } catch (Exception sharedError) {
                    lastError = sharedError;
                    LOGGER.error("[AudioPlayer] 共享直链缓存失败: songId={}", songId, sharedError);
                }
            }
        }

        if (backoffKey != null && isSongInFailureBackoff(backoffKey)) {
            throw new UnsupportedAudioFileException("歌曲地址近期连续失败，请稍后重试");
        }

        if (hasSongId && policy.acceptCachedFile(false)) {
            File existingCache = findExistingPlayableSongCache(cacheDir, songId,
                    file -> !NeteasePlaybackPolicy.isVerifiedFullCacheName(file.getName())
                            && isCacheFileReadableAudio(file));
            if (existingCache != null) {
                return reuseNeteaseCache(existingCache, backoffKey);
            }
        }

        LinkedHashMap<String, Boolean> candidateUrls = new LinkedHashMap<>();
        if (hasSongId) {
            com.example.audio.netease.NeteaseAccountGuard.CachedUrl accountCached =
                    com.example.audio.netease.NeteaseAccountGuard.getCachedUrl(
                            songId, NeteaseAudioSourceConfig.normalizeQuality(config.getPreferredQuality()));
            if (accountCached != null && accountCached.valid()
                    && (!accountCached.trial() || policy.acceptTrialResult())) {
                candidateUrls.merge(accountCached.url(), !accountCached.trial(), Boolean::logicalOr);
            }
        }
        if (policy.allowOriginalBeforeFreshResolve()
                && originalSourceUrl != null && !originalSourceUrl.isBlank()) {
            candidateUrls.putIfAbsent(originalSourceUrl, false);
        }

        for (Map.Entry<String, Boolean> candidate : candidateUrls.entrySet()) {
            String candidateUrl = candidate.getKey();
            if (candidateUrl == null || candidateUrl.isBlank()) {
                continue;
            }
            try {
                File cacheFile = downloadNeteaseToCache(candidateUrl, songId, candidate.getValue());
                clearSongFailureBackoff(backoffKey);
                return cacheFile;
            } catch (Exception attemptError) {
                lastError = attemptError;
                LOGGER.error("[AudioPlayer] 网易云候选地址缓存失败: " + trimUrlForLog(candidateUrl)
                        + "，原因=" + attemptError.getMessage());
            }
        }

        if (hasSongId) {
            try {
                com.example.audio.netease.NeteaseAccountGuard.invalidateUrl(songId);
                String resolveSongId = songId;
                CompletableFuture<String> freshFuture = CompletableFuture.supplyAsync(
                        () -> NeteaseMusicAPI.resolvePlayUrlByConfiguredMode(resolveSongId),
                        NETEASE_RESOLVE_EXECUTOR);
                String fresh;
                try {
                    fresh = NeteaseMaterializationCoordinator.await(
                            freshFuture, FRESH_URL_FOREGROUND_TIMEOUT_MS);
                } catch (java.util.concurrent.TimeoutException timeout) {
                    throw new IOException("刷新网易云直链超时（8s）", timeout);
                }
                if (fresh != null && !fresh.isBlank() && !candidateUrls.containsKey(fresh.trim())) {
                    boolean verifiedFull = policy.accountFirst() && !policy.acceptTrialResult();
                    File cacheFile = downloadNeteaseToCache(fresh.trim(), songId, verifiedFull);
                    clearSongFailureBackoff(backoffKey);
                    return cacheFile;
                }
            } catch (Exception freshError) {
                lastError = freshError;
                LOGGER.error("[AudioPlayer] 客户端刷新取链失败: id=" + songId + " - " + freshError.getMessage());
            }

            if (policy.allowOuterFallback()) {
                LinkedHashSet<String> fallbackUrls = new LinkedHashSet<>();
                if (originalSourceUrl != null && !originalSourceUrl.isBlank()) {
                    fallbackUrls.add(originalSourceUrl);
                }
                fallbackUrls.add(NeteaseMusicAPI.buildOuterPlayUrl(songId));
                fallbackUrls.add("https://music.163.com/song/media/outer/url?id=" + songId + ".mp3");
                fallbackUrls.add("https://music.163.com/song/media/outer/url?id=" + songId);
                fallbackUrls.removeAll(candidateUrls.keySet());
                for (String fallbackUrl : fallbackUrls) {
                    try {
                        File cacheFile = downloadNeteaseToCache(fallbackUrl, songId);
                        clearSongFailureBackoff(backoffKey);
                        return cacheFile;
                    } catch (Exception fallbackError) {
                        lastError = fallbackError;
                        LOGGER.error("[AudioPlayer] 网易云 outer 兜底失败: " + trimUrlForLog(fallbackUrl)
                                + "，原因=" + fallbackError.getMessage());
                    }
                }
            }
        }

        if (policy.accountFirst() && !policy.acceptTrialResult()) {
            throw new IOException("网易云会员直链不可用，已按设置拒绝试听与 outer 回退", lastError);
        }
        if (lastError != null) {
            if (shouldOpenSongFailureBackoff(lastError)) {
                markSongFailureBackoff(backoffKey, lastError);
            }
            throw lastError;
        }
        throw new IOException("网易云播放失败：未能构建有效候选地址");
    }

    private File downloadShared(String url) throws IOException {
        Path path = Files.createTempFile("mq-shared-", extractExtensionFromUrl(url));
        try {
            var conn = SafeUrlPolicy.get(url, "https://music.163.com/", SharedPlayUrlCache::isTrustedShareUrl);
            try (var input = conn.getInputStream(); var output = Files.newOutputStream(path)) {
                long total = 0, started = System.nanoTime();
                byte[] bytes = new byte[65536];
                for (int n; (n = input.read(bytes)) >= 0;) {
                    if ((total += n) > MAX_FILE_SIZE || Thread.currentThread().isInterrupted()
                            || System.nanoTime() - started > 120_000_000_000L) throw new IOException("Shared download limit");
                    output.write(bytes, 0, n);
                }
            } finally {
                conn.disconnect();
            }
            if (!isCacheFileReadableAudio(path.toFile())) throw new IOException("Invalid shared audio");
            path.toFile().deleteOnExit();
            return path.toFile();
        } catch (IOException | RuntimeException e) {
            Files.deleteIfExists(path);
            throw e;
        }
    }

    private File reuseNeteaseCache(File cacheFile, String backoffKey) {
        touchCacheFile(cacheFile);
        clearSongFailureBackoff(backoffKey);
        LOGGER.info("[AudioPlayer] 按歌曲命中可播放缓存: {} ({} bytes)",
                cacheFile.getAbsolutePath(), cacheFile.length());
        return cacheFile;
    }

    private static String extractSongIdFromUrl(String urlString) {
        if (urlString == null || urlString.isBlank()) {
            return null;
        }
        try {
            Matcher matcher = SONG_ID_PATTERN.matcher(urlString);
            if (matcher.find()) {
                return matcher.group(1);
            }
        } catch (Exception e) {
            LOGGER.error("[AudioPlayer] 提取 songId 失败: " + e.getMessage());
            LOGGER.error("[AudioPlayer] 提取 songId 失败: ", e);
        }
        return null;
    }

    private static String md5Hex(String text) {
        if (text == null) {
            text = "";
        }
        try {
            MessageDigest md = MessageDigest.getInstance("MD5");
            byte[] digest = md.digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : digest) {
                sb.append(String.format("%02x", b & 0xFF));
            }
            return sb.toString();
        } catch (Exception e) {
            LOGGER.error("[AudioPlayer] 生成 MD5 失败，使用 hashCode 回退: " + e.getMessage());
            LOGGER.error("[AudioPlayer] 生成 MD5 失败，使用 hashCode 回退: ", e);
            return Integer.toHexString(text.hashCode());
        }
    }

    private static String extractExtensionFromUrl(String urlString) {
        try {
            String path = java.net.URI.create(urlString).getPath().toLowerCase(Locale.ROOT);
            for (String ext : java.util.List.of(".wav", ".mp3", ".ogg", ".flac", ".aac", ".m4a"))
                if (path.endsWith(ext)) return ext;
        } catch (RuntimeException ignored) {}
        return ".mp3";
    }

    /**
     * 构建可播放音频流：解码到 PCM，再选择 SourceDataLine 可支持的输出格式。
     */
    private AudioInputStream createPlayableAudioStream(File audioFile) throws Exception {
        AudioInputStream sourceStream = null;
        AudioInputStream basePcmStream = null;

        try {
            sourceStream = openSourceStreamPreferMp3(audioFile);
            AudioFormat sourceFormat = sourceStream.getFormat();

            LOGGER.info("[AudioPlayer] 源音频格式: " + sourceFormat);

            basePcmStream = ensurePcmSigned16(sourceStream);
            AudioFormat basePcmFormat = basePcmStream.getFormat();
            LOGGER.info("[AudioPlayer] 基础PCM格式: " + basePcmFormat);

            AudioFormat playbackFormat = chooseBestPlaybackFormat(basePcmFormat);

            if (isSameAudioFormat(playbackFormat, basePcmFormat)) {
                LOGGER.info("[AudioPlayer] 最终播放格式（无需再次转换）: " + playbackFormat);
                return basePcmStream;
            }

            if (!AudioSystem.isConversionSupported(playbackFormat, basePcmFormat)) {
                throw new UnsupportedAudioFileException(
                        "无法转换到最终播放格式: source=" + basePcmFormat + ", target=" + playbackFormat);
            }

            AudioInputStream playbackStream = AudioSystem.getAudioInputStream(playbackFormat, basePcmStream);
            LOGGER.info("[AudioPlayer] 最终播放格式: " + playbackFormat);
            return playbackStream;
        } catch (Exception e) {
            // 失败路径必须及时释放句柄，否则 Windows 会把缓存文件锁死，后续 move/delete 都会失败。
            if (basePcmStream != null) {
                safeCloseStream(basePcmStream);
            } else {
                safeCloseStream(sourceStream);
            }
            throw e;
        }
    }

    private AudioInputStream openSourceStreamPreferMp3(File audioFile) throws Exception {
        // FLAC 优先：jar-in-jar 下 ServiceLoader 常失效，显式加载 jflac SPI
        if (isLikelyFlacFile(audioFile)) {
            AudioInputStream flac = tryOpenWithFlacSpi(audioFile);
            if (flac != null) {
                return flac;
            }
        }

        if (isLikelyMp3File(audioFile)) {
            AudioInputStream mp3Preferred = tryOpenWithMp3Spi(audioFile);
            if (mp3Preferred != null) {
                return mp3Preferred;
            }
        }

        // 通用 SPI 回退（含已注册的 flac/mp3/aac）。必须由本方法持有原始流，
        // AudioSystem 在格式不支持时不会替调用方关闭它；Windows 会因此锁死缓存文件。
        BufferedInputStream fallbackInput = new BufferedInputStream(new FileInputStream(audioFile));
        UnsupportedAudioFileException unsupported;
        try {
            return AudioSystem.getAudioInputStream(fallbackInput);
        } catch (UnsupportedAudioFileException e) {
            closeInputQuietly(fallbackInput);
            unsupported = e;
            // 扩展名误判时再试 FLAC / MP3
            if (!isLikelyFlacFile(audioFile)) {
                AudioInputStream flac = tryOpenWithFlacSpi(audioFile);
                if (flac != null) {
                    return flac;
                }
            }
            if (!isLikelyMp3File(audioFile)) {
                AudioInputStream mp3 = tryOpenWithMp3Spi(audioFile);
                if (mp3 != null) {
                    return mp3;
                }
            }
            throw unsupported;
        } catch (Exception e) {
            closeInputQuietly(fallbackInput);
            throw e;
        }
    }

    private AudioInputStream tryOpenWithMp3Spi(File audioFile) {
        BufferedInputStream input = null;
        try {
            Class<?> readerClass = Class.forName("javazoom.spi.mpeg.sampled.file.MpegAudioFileReader");
            Object reader = readerClass.getDeclaredConstructor().newInstance();
            input = new BufferedInputStream(new FileInputStream(audioFile));
            Object result = readerClass.getMethod("getAudioInputStream", InputStream.class).invoke(reader, input);
            if (result instanceof AudioInputStream) {
                LOGGER.info("[AudioPlayer] 命中 MP3SPI 解码链路: " + audioFile.getName());
                return (AudioInputStream) result;
            }
        } catch (ClassNotFoundException e) {
            // MP3SPI 依赖不存在时静默回退通用解码。
        } catch (Exception e) {
            Throwable root = e.getCause() != null ? e.getCause() : e;
            LOGGER.error("[AudioPlayer] MP3SPI 优先解码失败，回退通用解码: " + root.getMessage());
        }
        closeInputQuietly(input);
        return null;
    }

    /**
     * 使用 jflac-codec 打开 FLAC，并尽量转为 PCM_SIGNED 16-bit。
     * Fabric jar-in-jar 下不依赖 ServiceLoader 自动发现。
     */
    private AudioInputStream tryOpenWithFlacSpi(File audioFile) {
        BufferedInputStream input = null;
        try {
            Class<?> readerClass = Class.forName("org.jflac.sound.spi.FlacAudioFileReader");
            Object reader = readerClass.getDeclaredConstructor().newInstance();
            input = new BufferedInputStream(new FileInputStream(audioFile));
            Object result = readerClass.getMethod("getAudioInputStream", InputStream.class).invoke(reader, input);
            if (!(result instanceof AudioInputStream flacStream)) {
                closeInputQuietly(input);
                return null;
            }

            LOGGER.info("[AudioPlayer] 命中 FLACSPI 解码链路: " + audioFile.getName()
                    + " format=" + flacStream.getFormat());

            AudioInputStream pcm = convertFlacStreamToPcm(flacStream);
            if (pcm != null) {
                return pcm;
            }
            return flacStream;
        } catch (ClassNotFoundException e) {
            LOGGER.error("[AudioPlayer] jflac-codec 未加载，无法解码 FLAC: " + audioFile.getName());
        } catch (Exception e) {
            Throwable root = e.getCause() != null ? e.getCause() : e;
            LOGGER.error("[AudioPlayer] FLAC 解码失败: " + audioFile.getName() + " - " + root.getMessage());
        }
        closeInputQuietly(input);
        return null;
    }

    private AudioInputStream convertFlacStreamToPcm(AudioInputStream flacStream) {
        if (flacStream == null) {
            return null;
        }
        try {
            AudioFormat sourceFormat = flacStream.getFormat();
            float rate = sanitizeSampleRate(sourceFormat.getSampleRate());
            int channels = sanitizeInputChannels(sourceFormat.getChannels());
            int sourceBits = sourceFormat.getSampleSizeInBits() > 0 ? sourceFormat.getSampleSizeInBits() : 16;
            // jflac 通常只支持「同 bit 深」FLAC→PCM（网易 lossless 常见 24-bit）
            int nativeBits = sourceBits >= 24 ? 24 : 16;
            int nativeFrame = channels * (nativeBits / 8);
            AudioFormat nativePcm = new AudioFormat(
                    AudioFormat.Encoding.PCM_SIGNED,
                    rate,
                    nativeBits,
                    channels,
                    nativeFrame,
                    rate,
                    false);
            AudioFormat pcm16 = new AudioFormat(
                    AudioFormat.Encoding.PCM_SIGNED,
                    rate,
                    16,
                    channels,
                    channels * 2,
                    rate,
                    false);

            if (sourceFormat.getEncoding().equals(AudioFormat.Encoding.PCM_SIGNED)
                    && sourceFormat.getSampleSizeInBits() == 16
                    && !sourceFormat.isBigEndian()) {
                return flacStream;
            }

            AudioInputStream pcmStream = null;

            // 1) jflac：先转到 native-bit PCM（24-bit lossless 必须走这一步）
            try {
                Class<?> provClass = Class.forName("org.jflac.sound.spi.FlacFormatConversionProvider");
                Object prov = provClass.getDeclaredConstructor().newInstance();
                // 优先 native bit depth
                for (AudioFormat target : new AudioFormat[] { nativePcm, pcm16 }) {
                    try {
                        Object converted = provClass
                                .getMethod("getAudioInputStream", AudioFormat.class, AudioInputStream.class)
                                .invoke(prov, target, flacStream);
                        if (converted instanceof AudioInputStream ais) {
                            pcmStream = ais;
                            LOGGER.info("[AudioPlayer] FLAC→PCM via jflac provider: " + ais.getFormat());
                            break;
                        }
                    } catch (Exception attempt) {
                        // reopen not possible; try encoding-only below with same stream only if first fails
                    }
                }
                if (pcmStream == null) {
                    Object converted = provClass
                            .getMethod("getAudioInputStream", AudioFormat.Encoding.class, AudioInputStream.class)
                            .invoke(prov, AudioFormat.Encoding.PCM_SIGNED, flacStream);
                    if (converted instanceof AudioInputStream ais) {
                        pcmStream = ais;
                        LOGGER.info("[AudioPlayer] FLAC→PCM_SIGNED via jflac encoding: " + ais.getFormat());
                    }
                }
            } catch (ClassNotFoundException e) {
                LOGGER.error("[AudioPlayer] jflac FormatConversionProvider 缺失");
            } catch (Exception e) {
                Throwable root = e.getCause() != null ? e.getCause() : e;
                LOGGER.error("[AudioPlayer] FlacFormatConversionProvider 失败: " + root.getMessage());
            }

            // 2) AudioSystem 直接转换（SPI 可见时）
            if (pcmStream == null) {
                try {
                    if (AudioSystem.isConversionSupported(nativePcm, sourceFormat)) {
                        pcmStream = AudioSystem.getAudioInputStream(nativePcm, flacStream);
                    } else if (AudioSystem.isConversionSupported(pcm16, sourceFormat)) {
                        pcmStream = AudioSystem.getAudioInputStream(pcm16, flacStream);
                    }
                } catch (Exception ignored) {
                }
            }

            if (pcmStream == null) {
                return null;
            }

            // 3) 若仍是 24/32-bit PCM，再压到 16-bit 供 SourceDataLine
            AudioFormat mid = pcmStream.getFormat();
            if (mid.getEncoding().equals(AudioFormat.Encoding.PCM_SIGNED)
                    && mid.getSampleSizeInBits() == 16
                    && !mid.isBigEndian()) {
                return pcmStream;
            }

            AudioFormat down = new AudioFormat(
                    AudioFormat.Encoding.PCM_SIGNED,
                    sanitizeSampleRate(mid.getSampleRate()),
                    16,
                    sanitizeInputChannels(mid.getChannels()),
                    sanitizeInputChannels(mid.getChannels()) * 2,
                    sanitizeSampleRate(mid.getSampleRate()),
                    false);
            try {
                if (AudioSystem.isConversionSupported(down, mid)) {
                    AudioInputStream out = AudioSystem.getAudioInputStream(down, pcmStream);
                    LOGGER.info("[AudioPlayer] PCM " + mid.getSampleSizeInBits() + "→16 via AudioSystem");
                    return out;
                }
            } catch (Exception e) {
                LOGGER.error("[AudioPlayer] PCM 降采样失败，软件截断: " + e.getMessage());
            }

            // 4) 软件 24/32 → 16 截断（jflac 输出 little-endian）
            AudioInputStream software16 = downmixPcmTo16(pcmStream);
            if (software16 != null) {
                LOGGER.info("[AudioPlayer] PCM→16 via software downmix");
                return software16;
            }
            return pcmStream;
        } catch (Exception e) {
            LOGGER.error("[AudioPlayer] FLAC 转 PCM 失败: " + e.getMessage());
        }
        return null;
    }

    /**
     * 将 PCM_SIGNED 24/32-bit LE 流转为 16-bit LE（流式，不整曲进内存）。
     */
    private AudioInputStream downmixPcmTo16(AudioInputStream source) {
        if (source == null) {
            return null;
        }
        try {
            AudioFormat inFmt = source.getFormat();
            if (!AudioFormat.Encoding.PCM_SIGNED.equals(inFmt.getEncoding())) {
                return null;
            }
            int inBits = inFmt.getSampleSizeInBits();
            if (inBits != 24 && inBits != 32) {
                return null;
            }
            int channels = sanitizeInputChannels(inFmt.getChannels());
            float rate = sanitizeSampleRate(inFmt.getSampleRate());
            int inFrame = inFmt.getFrameSize() > 0 ? inFmt.getFrameSize() : channels * (inBits / 8);
            int outFrame = channels * 2;
            AudioFormat outFmt = new AudioFormat(
                    AudioFormat.Encoding.PCM_SIGNED, rate, 16, channels, outFrame, rate, false);
            long frameLen = source.getFrameLength();

            InputStream filtered = new InputStream() {
                private final byte[] inOne = new byte[inFrame];
                private final byte[] pending = new byte[outFrame * 64];
                private int pendingPos = 0;
                private int pendingLen = 0;

                @Override
                public int read() throws IOException {
                    byte[] b = new byte[1];
                    int n = read(b, 0, 1);
                    return n <= 0 ? -1 : (b[0] & 0xFF);
                }

                @Override
                public int read(byte[] b, int off, int len) throws IOException {
                    if (len <= 0) {
                        return 0;
                    }
                    int written = 0;
                    while (written < len) {
                        if (pendingPos >= pendingLen) {
                            if (!fillPending()) {
                                return written == 0 ? -1 : written;
                            }
                        }
                        int copy = Math.min(len - written, pendingLen - pendingPos);
                        System.arraycopy(pending, pendingPos, b, off + written, copy);
                        pendingPos += copy;
                        written += copy;
                    }
                    return written;
                }

                private boolean fillPending() throws IOException {
                    pendingPos = 0;
                    pendingLen = 0;
                    int outSlots = pending.length / outFrame;
                    for (int i = 0; i < outSlots; i++) {
                        int got = 0;
                        while (got < inFrame) {
                            int n = source.read(inOne, got, inFrame - got);
                            if (n < 0) {
                                return pendingLen > 0;
                            }
                            if (n == 0) throw new IOException("Decoder made no progress");
                            got += n;
                        }
                        for (int c = 0; c < channels; c++) {
                            int sample;
                            if (inBits == 24) {
                                int b0 = inOne[c * 3] & 0xFF;
                                int b1 = inOne[c * 3 + 1] & 0xFF;
                                int b2 = inOne[c * 3 + 2];
                                sample = (b2 << 16) | (b1 << 8) | b0;
                                if ((sample & 0x800000) != 0) {
                                    sample |= 0xFF000000;
                                }
                                sample >>= 8;
                            } else {
                                int b0 = inOne[c * 4] & 0xFF;
                                int b1 = inOne[c * 4 + 1] & 0xFF;
                                int b2 = inOne[c * 4 + 2] & 0xFF;
                                int b3 = inOne[c * 4 + 3];
                                sample = (b3 << 24) | (b2 << 16) | (b1 << 8) | b0;
                                sample >>= 16;
                            }
                            if (sample > 32767) {
                                sample = 32767;
                            }
                            if (sample < -32768) {
                                sample = -32768;
                            }
                            pending[pendingLen++] = (byte) (sample & 0xFF);
                            pending[pendingLen++] = (byte) ((sample >> 8) & 0xFF);
                        }
                    }
                    return pendingLen > 0;
                }

                @Override
                public void close() throws IOException {
                    source.close();
                }
            };

            return new AudioInputStream(filtered, outFmt, frameLen);
        } catch (Exception e) {
            LOGGER.error("[AudioPlayer] software PCM downmix failed: " + e.getMessage());
            return null;
        }
    }

    private boolean isLikelyMp3File(File audioFile) {
        if (audioFile == null) {
            return false;
        }

        String name = audioFile.getName().toLowerCase(Locale.ROOT);
        if (name.endsWith(".mp3")) {
            return true;
        }

        return looksLikeMpegAudioHeader(audioFile);
    }

    private boolean isLikelyFlacFile(File audioFile) {
        if (audioFile == null) {
            return false;
        }
        String name = audioFile.getName().toLowerCase(Locale.ROOT);
        if (name.endsWith(".flac")) {
            return true;
        }
        return looksLikeFlacHeader(audioFile);
    }

    private boolean looksLikeFlacHeader(File audioFile) {
        if (audioFile == null || !audioFile.exists() || !audioFile.isFile()) {
            return false;
        }
        byte[] header = new byte[4];
        try (FileInputStream input = new FileInputStream(audioFile)) {
            int read = input.read(header);
            // ASCII "fLaC"
            return read >= 4
                    && header[0] == 'f'
                    && header[1] == 'L'
                    && header[2] == 'a'
                    && header[3] == 'C';
        } catch (Exception e) {
            return false;
        }
    }

    private boolean looksLikeMpegAudioHeader(File audioFile) {
        if (audioFile == null || !audioFile.exists() || !audioFile.isFile()) {
            return false;
        }

        byte[] header = new byte[4];
        try (FileInputStream input = new FileInputStream(audioFile)) {
            int read = input.read(header);
            if (read >= 3 && header[0] == 'I' && header[1] == 'D' && header[2] == '3') {
                return true;
            }

            if (read >= 2) {
                int b0 = header[0] & 0xFF;
                int b1 = header[1] & 0xE0;
                // Layer 00 is reserved for MPEG audio and used by AAC ADTS.
                return b0 == 0xFF && b1 == 0xE0 && (header[1] & 0x06) != 0;
            }
        } catch (Exception e) {
            // 头部探测失败时回退到扩展名判断。
        }

        return false;
    }

    private AudioInputStream ensurePcmSigned16(AudioInputStream sourceStream) throws Exception {
        AudioFormat sourceFormat = sourceStream.getFormat();
        float sourceRate = sanitizeSampleRate(sourceFormat.getSampleRate());
        int sourceChannels = sanitizeInputChannels(sourceFormat.getChannels());

        boolean alreadyPcm16 = sourceFormat.getEncoding().equals(AudioFormat.Encoding.PCM_SIGNED)
                && sourceFormat.getSampleSizeInBits() == 16
                && !sourceFormat.isBigEndian()
                && sourceFormat.getChannels() == sourceChannels
                && sourceFormat.getFrameSize() == sourceChannels * 2
                && Math.abs(sourceFormat.getSampleRate() - sourceRate) < 0.01f;

        if (alreadyPcm16) {
            return sourceStream;
        }

        // 残留 FLAC 编码流：强制走 jflac 转换
        if (isFlacLikeEncoding(sourceFormat)) {
            AudioInputStream flacPcm = convertFlacStreamToPcm(sourceStream);
            if (flacPcm != null && flacPcm != sourceStream) {
                return ensurePcmSigned16(flacPcm);
            }
        }

        LinkedHashSet<Float> rateCandidates = new LinkedHashSet<>();
        rateCandidates.add(sourceRate);
        for (int fallbackRate : FALLBACK_SAMPLE_RATES) {
            rateCandidates.add((float) fallbackRate);
        }

        LinkedHashSet<Integer> channelCandidates = new LinkedHashSet<>();
        channelCandidates.add(sourceChannels);
        channelCandidates.add(2);
        channelCandidates.add(1);

        UnsupportedAudioFileException lastError = null;

        if (isAacLikeEncoding(sourceFormat)) {
            AudioInputStream preferredAacPcm = tryDecodeAacToPlayablePcm(
                    sourceStream,
                    sourceRate,
                    sourceChannels,
                    rateCandidates,
                    channelCandidates,
                    "优先");
            if (preferredAacPcm != null) {
                return preferredAacPcm;
            }
        }

        for (float rate : rateCandidates) {
            if (rate <= 0.0f) {
                continue;
            }

            for (int channels : channelCandidates) {
                int safeChannels = sanitizeInputChannels(channels);
                AudioFormat candidate = buildPcmFormatExact(rate, safeChannels);

                try {
                    AudioInputStream pcmStream = AudioSystem.getAudioInputStream(candidate, sourceStream);
                    LOGGER.info("[AudioPlayer] 已转换到PCM格式: " + candidate);
                    return pcmStream;
                } catch (Exception e) {
                    lastError = new UnsupportedAudioFileException(
                            "PCM转换失败: source=" + sourceFormat + ", target=" + candidate + ", reason="
                                    + e.getMessage());
                }
            }
        }

        if (isAacLikeEncoding(sourceFormat)) {
            AudioInputStream fallbackAacPcm = tryDecodeAacToPlayablePcm(
                    sourceStream,
                    sourceRate,
                    sourceChannels,
                    rateCandidates,
                    channelCandidates,
                    "回退");
            if (fallbackAacPcm != null) {
                return fallbackAacPcm;
            }

            lastError = new UnsupportedAudioFileException(
                    "AAC解码链路不可用或输出格式不可归一化: " + sourceFormat);
        }

        if (lastError != null) {
            throw lastError;
        }

        throw new UnsupportedAudioFileException(
                "无法将音频转换为可播放PCM格式: source=" + sourceFormat);
    }

    private AudioInputStream tryDecodeAacToPlayablePcm(
            AudioInputStream sourceStream,
            float sourceRate,
            int sourceChannels,
            LinkedHashSet<Float> rateCandidates,
            LinkedHashSet<Integer> channelCandidates,
            String phaseLabel) {
        AudioInputStream decodedPcmStream = null;

        try {
            decodedPcmStream = AudioSystem.getAudioInputStream(AudioFormat.Encoding.PCM_SIGNED, sourceStream);
            AudioFormat decodedFormat = decodedPcmStream.getFormat();
            LOGGER.info("[AudioPlayer] AAC" + phaseLabel + "解码结果: " + decodedFormat);

            if (isPcmSigned16LittleEndian(decodedFormat)) {
                return decodedPcmStream;
            }

            LinkedHashSet<Float> decodedRateCandidates = new LinkedHashSet<>();
            decodedRateCandidates.add(sanitizeSampleRate(decodedFormat.getSampleRate()));
            decodedRateCandidates.add(sourceRate);
            decodedRateCandidates.addAll(rateCandidates);

            LinkedHashSet<Integer> decodedChannelCandidates = new LinkedHashSet<>();
            decodedChannelCandidates.add(sanitizeInputChannels(decodedFormat.getChannels()));
            decodedChannelCandidates.add(sourceChannels);
            decodedChannelCandidates.addAll(channelCandidates);

            for (float rate : decodedRateCandidates) {
                if (rate <= 0.0f) {
                    continue;
                }

                for (int channels : decodedChannelCandidates) {
                    int safeChannels = sanitizeInputChannels(channels);
                    AudioFormat normalizedCandidate = buildPcmFormatExact(rate, safeChannels);

                    if (isSameAudioFormat(normalizedCandidate, decodedFormat)) {
                        return decodedPcmStream;
                    }

                    try {
                        AudioInputStream normalizedStream = AudioSystem.getAudioInputStream(normalizedCandidate,
                                decodedPcmStream);
                        LOGGER.info("[AudioPlayer] AAC" + phaseLabel + "解码后二次归一化PCM成功: "
                                + normalizedCandidate);
                        return normalizedStream;
                    } catch (Exception ignored) {
                    }
                }
            }

            LOGGER.error("[AudioPlayer] AAC" + phaseLabel + "解码后无法归一化为16-bit little-endian PCM: "
                    + decodedFormat);
        } catch (Exception e) {
            LOGGER.error("[AudioPlayer] AAC" + phaseLabel + "解码失败: " + e.getMessage());
        }

        safeCloseStream(decodedPcmStream);
        return null;
    }

    private AudioFormat chooseBestPlaybackFormat(AudioFormat basePcmFormat) {
        float baseRate = sanitizeSampleRate(basePcmFormat.getSampleRate());
        int sourceChannels = sanitizeInputChannels(basePcmFormat.getChannels());
        int preferredChannels = sourceChannels >= 2 ? 2 : 1;
        int desiredRate = Math.max(8000, Math.min(192000, Math.round(baseRate * pitch)));

        LinkedHashSet<Integer> candidates = new LinkedHashSet<>();
        candidates.add(desiredRate);

        if (Math.abs(pitch - 1.0f) > 0.01f) {
            for (int fallbackRate : FALLBACK_SAMPLE_RATES) {
                candidates.add(fallbackRate);
            }
        }

        candidates.add(Math.round(baseRate));

        LinkedHashSet<Integer> outputChannels = new LinkedHashSet<>();
        outputChannels.add(preferredChannels);
        outputChannels.add(1);
        outputChannels.add(2);

        AudioFormat fallback = buildPcmFormat(baseRate, preferredChannels);
        for (int rate : candidates) {
            if (rate <= 0) {
                continue;
            }

            for (int channelCount : outputChannels) {
                AudioFormat candidate = buildPcmFormat(rate, channelCount);
                boolean conversionSupported = isSameAudioFormat(candidate, basePcmFormat)
                        || AudioSystem.isConversionSupported(candidate, basePcmFormat);
                if (!conversionSupported) {
                    continue;
                }

                if (isLineSupported(candidate)) {
                    if (Math.abs(pitch - 1.0f) > 0.01f) {
                        if (rate == desiredRate) {
                            LOGGER.info("[AudioPlayer] 音高转换生效: 目标采样率=" + desiredRate + "Hz");
                        } else {
                            LOGGER.error("[AudioPlayer] 目标音高采样率 " + desiredRate +
                                    "Hz 不可用，回退到可播放采样率 " + rate + "Hz");
                        }
                    }
                    return candidate;
                }
            }
        }

        LOGGER.error("[AudioPlayer] 未找到 SourceDataLine 支持的候选格式，回退基础PCM格式: " + fallback);
        return fallback;
    }

    private AudioFormat buildPcmFormat(float sampleRate, int channels) {
        float safeRate = sanitizeSampleRate(sampleRate);
        int safeChannels = sanitizeOutputChannels(channels);
        return buildPcmFormatExact(safeRate, safeChannels);
    }

    private AudioFormat buildPcmFormatExact(float sampleRate, int channels) {
        float safeRate = sanitizeSampleRate(sampleRate);
        int safeChannels = sanitizeInputChannels(channels);
        return new AudioFormat(AudioFormat.Encoding.PCM_SIGNED,
                safeRate,
                16,
                safeChannels,
                safeChannels * 2,
                safeRate,
                false);
    }

    private boolean isLineSupported(AudioFormat format) {
        try {
            DataLine.Info info = new DataLine.Info(SourceDataLine.class, format);
            return AudioSystem.isLineSupported(info);
        } catch (Exception e) {
            LOGGER.error("[AudioPlayer] 检查数据线支持失败: " + e.getMessage());
            LOGGER.error("[AudioPlayer] 检查数据线支持失败: ", e);
            return false;
        }
    }

    private float sanitizeSampleRate(float sampleRate) {
        if (sampleRate <= 0 || Float.isNaN(sampleRate) || Float.isInfinite(sampleRate)) {
            return DEFAULT_SAMPLE_RATE;
        }
        return sampleRate;
    }

    private boolean isAacLikeEncoding(AudioFormat format) {
        if (format == null || format.getEncoding() == null) {
            return false;
        }

        String encodingName = format.getEncoding().toString();
        return encodingName != null && encodingName.toUpperCase(Locale.ROOT).contains("AAC");
    }

    private boolean isFlacLikeEncoding(AudioFormat format) {
        if (format == null || format.getEncoding() == null) {
            return false;
        }
        String encodingName = format.getEncoding().toString();
        if (encodingName == null) {
            return false;
        }
        String upper = encodingName.toUpperCase(Locale.ROOT);
        return upper.contains("FLAC") || upper.contains("FLA");
    }

    private boolean isPcmSigned16LittleEndian(AudioFormat format) {
        if (format == null || format.getEncoding() == null) {
            return false;
        }

        int channels = sanitizeInputChannels(format.getChannels());
        int frameSize = format.getFrameSize();
        boolean validFrameSize = frameSize == AudioSystem.NOT_SPECIFIED || frameSize == channels * 2;

        return AudioFormat.Encoding.PCM_SIGNED.equals(format.getEncoding())
                && format.getSampleSizeInBits() == 16
                && !format.isBigEndian()
                && format.getChannels() > 0
                && validFrameSize
                && sanitizeSampleRate(format.getSampleRate()) > 0;
    }

    private int sanitizeInputChannels(int channels) {
        if (channels <= 0) {
            return 2;
        }
        return Math.min(channels, 8);
    }

    private int sanitizeOutputChannels(int channels) {
        if (channels <= 0) {
            return 2;
        }
        return Math.min(channels, 2);
    }

    private boolean isSameAudioFormat(AudioFormat a, AudioFormat b) {
        if (a == null || b == null) {
            return false;
        }

        return a.getEncoding().equals(b.getEncoding())
                && Math.abs(a.getSampleRate() - b.getSampleRate()) < 0.01f
                && a.getSampleSizeInBits() == b.getSampleSizeInBits()
                && a.getChannels() == b.getChannels()
                && a.getFrameSize() == b.getFrameSize()
                && Math.abs(a.getFrameRate() - b.getFrameRate()) < 0.01f
                && a.isBigEndian() == b.isBigEndian();
    }

    /**
     * 尽可能在播放前估算总时长（微秒）
     */
    private void estimateTotalMicroseconds(AudioInputStream stream, File audioFile) {
        this.totalMicroseconds = 0;

        try {
            AudioFormat format = stream.getFormat();
            long frames = stream.getFrameLength();
            if (frames > 0 && format.getFrameRate() > 0) {
                this.totalMicroseconds = (long) ((frames * 1_000_000.0) / format.getFrameRate());
                LOGGER.info("[AudioPlayer] 时长来源: stream frameLength = " + (totalMicroseconds / 1000) + "ms");
                return;
            }
        } catch (Exception e) {
            LOGGER.error("[AudioPlayer] 使用 stream frameLength 估算时长失败: " + e.getMessage());
            LOGGER.error("[AudioPlayer] 使用 stream frameLength 估算时长失败: ", e);
        }

        try {
            AudioFileFormat aff = AudioSystem.getAudioFileFormat(audioFile);
            Object durationProp = aff.properties().get("duration");
            long durationMicros = parseDurationProperty(durationProp);
            if (durationMicros > 0) {
                this.totalMicroseconds = durationMicros;
                LOGGER.info("[AudioPlayer] 时长来源: AudioFileFormat.properties(duration) = " +
                        (totalMicroseconds / 1000) + "ms");
                return;
            }

            long fileFrames = aff.getFrameLength();
            AudioFormat ff = aff.getFormat();
            if (fileFrames > 0 && ff.getFrameRate() > 0) {
                this.totalMicroseconds = (long) ((fileFrames * 1_000_000.0) / ff.getFrameRate());
                LOGGER.info("[AudioPlayer] 时长来源: AudioFileFormat frameLength = " +
                        (totalMicroseconds / 1000) + "ms");
                return;
            }
        } catch (Exception e) {
            LOGGER.error("[AudioPlayer] 读取 AudioFileFormat 估算时长失败: " + e.getMessage());
            LOGGER.error("[AudioPlayer] 读取 AudioFileFormat 估算时长失败: ", e);
        }

        try {
            long scannedMicros = estimateDurationByDecodeScan(audioFile);
            if (scannedMicros > 0) {
                this.totalMicroseconds = scannedMicros;
                LOGGER.info("[AudioPlayer] 时长来源: 解码扫描估算 = " + (totalMicroseconds / 1000) + "ms");
                return;
            }
        } catch (Exception e) {
            LOGGER.error("[AudioPlayer] 解码扫描估算时长失败: " + e.getMessage());
            LOGGER.error("[AudioPlayer] 解码扫描估算时长失败: ", e);
        }

        LOGGER.error("[AudioPlayer] 无法在播放前准确获取总时长，将在播放过程中动态更新");
    }

    private long parseDurationProperty(Object durationProp) {
        if (durationProp == null) {
            return -1;
        }
        try {
            if (durationProp instanceof Long) {
                return (Long) durationProp;
            }
            if (durationProp instanceof Integer) {
                return ((Integer) durationProp).longValue();
            }
            if (durationProp instanceof String) {
                return Long.parseLong((String) durationProp);
            }
        } catch (Exception e) {
            LOGGER.error("[AudioPlayer] 解析 duration 属性失败: " + e.getMessage());
            LOGGER.error("[AudioPlayer] 解析 duration 属性失败: ", e);
        }
        return -1;
    }

    private long estimateDurationByDecodeScan(File audioFile) throws Exception {
        try (AudioInputStream scanStream = openSourceStreamPreferMp3(audioFile)) {
            AudioFormat format = scanStream.getFormat();
            double bytesPerSecond = calculateBytesPerSecond(format);
            if (bytesPerSecond <= 0) {
                throw new IOException("无法根据音频格式估算 bytesPerSecond: " + format);
            }

            byte[] buffer = new byte[8192];
            int read;
            long decodedBytes = 0;
            while ((read = scanStream.read(buffer)) != -1) {
                decodedBytes += read;
            }

            if (decodedBytes <= 0) {
                return -1;
            }

            return (long) ((decodedBytes * 1_000_000.0) / bytesPerSecond);
        }
    }

    /**
     * 跳转到指定偏移位置（基于时间的跳过，对压缩格式更有效）
     *
     * @param offsetMs 偏移量（毫秒）
     */
    private void skipToOffsetTimeBased(long offsetMs) throws Exception {
        if (audioStream == null || offsetMs <= 0) {
            return;
        }

        if (offsetMs < MIN_SYNC_SKIP_MS) {
            actualSkipMs = 0;
            playbackBaseMicroseconds = 0;
            currentMicroseconds = 0;
            return;
        }

        AudioFormat format = audioStream.getFormat();
        double bytesPerSecond = calculateBytesPerSecond(format);
        if (bytesPerSecond <= 0) {
            throw new IOException("无法计算音频字节速率，无法执行偏移跳过: " + format);
        }

        int frameSize = Math.max(1, format.getFrameSize());
        long rawBytesToSkip = (long) ((offsetMs / 1000.0) * bytesPerSecond);
        long bytesToSkip = alignBytesToFrame(rawBytesToSkip, frameSize);
        if (bytesToSkip <= 0) {
            actualSkipMs = 0;
            playbackBaseMicroseconds = 0;
            currentMicroseconds = 0;
            return;
        }

        LOGGER.info("[AudioPlayer] 时间同步跳过: " + offsetMs + "ms，目标跳过 " + bytesToSkip + " 字节");

        long startTime = System.currentTimeMillis();
        long skippedBytes = consumeBytesFromStream(bytesToSkip, frameSize);
        skippedBytes = alignBytesToFrame(skippedBytes, frameSize);
        long elapsedMs = System.currentTimeMillis() - startTime;

        actualSkipMs = (long) ((skippedBytes / bytesPerSecond) * 1000.0);
        playbackBaseMicroseconds = actualSkipMs * 1000;
        currentMicroseconds = playbackBaseMicroseconds;

        long errorMs = Math.abs(actualSkipMs - offsetMs);
        LOGGER.info("[AudioPlayer] 跳过完成: 实际跳过 " + actualSkipMs + "ms, 目标 " + offsetMs + "ms, 误差 " +
                errorMs + "ms, 耗时 " + elapsedMs + "ms");
        if (errorMs > 100) {
            LOGGER.error("[AudioPlayer] 警告：同步误差较大 (" + errorMs + "ms)，可能影响多音箱同步效果");
        }
    }

    private double calculateBytesPerSecond(AudioFormat format) {
        if (format.getFrameSize() > 0 && format.getFrameRate() > 0) {
            return format.getFrameSize() * format.getFrameRate();
        }

        if (format.getSampleRate() > 0 && format.getChannels() > 0 && format.getSampleSizeInBits() > 0) {
            return format.getSampleRate() * format.getChannels() * (format.getSampleSizeInBits() / 8.0);
        }

        return -1;
    }

    private long consumeBytesFromStream(long bytesToSkip, int frameSize) throws IOException {
        long skipped = 0;
        int safeFrameSize = Math.max(1, frameSize);
        int bufferSize = FRAME_ALIGN_BUFFER_SIZE;
        if (safeFrameSize > 1) {
            bufferSize -= bufferSize % safeFrameSize;
            if (bufferSize <= 0) {
                bufferSize = safeFrameSize;
            }
        }

        byte[] buffer = new byte[bufferSize];
        int noProgressCount = 0;
        final int maxNoProgressAttempts = 200;

        while (skipped < bytesToSkip) {
            if (stopRequested || Thread.currentThread().isInterrupted()) {
                break;
            }

            long remaining = bytesToSkip - skipped;
            int toRead = (int) Math.min(buffer.length, remaining);
            if (safeFrameSize > 1) {
                toRead -= toRead % safeFrameSize;
                if (toRead <= 0) {
                    if (remaining < safeFrameSize) {
                        break;
                    }
                    toRead = safeFrameSize;
                }
            }

            int read = audioStream.read(buffer, 0, toRead);
            if (read == -1) {
                break;
            }

            if (read > 0) {
                skipped += read;
                noProgressCount = 0;
                continue;
            }

            noProgressCount++;
            if (noProgressCount >= maxNoProgressAttempts) {
                LOGGER.error("[AudioPlayer] 偏移跳过长时间无进展，提前结束跳过，已跳过 " + skipped + " 字节");
                break;
            }

            Thread.yield();
        }

        return skipped;
    }

    private long computeDynamicSyncOffsetMs(long fallbackOffsetMs) {
        if (!syncMode || syncTimelineAnchorMs <= 0) {
            return Math.max(0, fallbackOffsetMs);
        }
        return Math.max(0, System.currentTimeMillis() - syncTimelineAnchorMs);
    }

    private void realignToTimelineBeforeStart(AudioFormat format) {
        if (!syncMode || syncTimelineAnchorMs <= 0 || audioStream == null || format == null) {
            return;
        }

        long targetOffsetMs = computeDynamicSyncOffsetMs(syncOffsetMs);
        long currentOffsetMs = Math.max(0, playbackBaseMicroseconds / 1000L);
        long deltaMs = targetOffsetMs - currentOffsetMs;
        if (deltaMs < MIN_SYNC_REALIGN_MS) {
            return;
        }

        double bytesPerSecond = calculateBytesPerSecond(format);
        if (bytesPerSecond <= 0) {
            return;
        }

        long catchUpMs = deltaMs;
        if (scheduledStartTimeMs <= 0L) {
            catchUpMs = Math.min(deltaMs, MAX_PRESTART_CATCHUP_MS);
        }
        int frameSize = Math.max(1, format.getFrameSize());
        long bytesToSkip = alignBytesToFrame((long) ((catchUpMs / 1000.0) * bytesPerSecond), frameSize);
        if (bytesToSkip <= 0) {
            return;
        }

        try {
            long skippedBytes = consumeBytesFromStream(bytesToSkip, frameSize);
            if (skippedBytes <= 0) {
                return;
            }

            long skippedMicros = (long) ((skippedBytes * 1_000_000.0) / bytesPerSecond);
            playbackBaseMicroseconds = Math.max(0, playbackBaseMicroseconds + skippedMicros);
            currentMicroseconds = Math.max(currentMicroseconds, playbackBaseMicroseconds);
            if (totalMicroseconds > 0) {
                currentMicroseconds = Math.min(currentMicroseconds, totalMicroseconds);
            }

            actualSkipMs = playbackBaseMicroseconds / 1000L;
            syncOffsetMs = Math.max(syncOffsetMs, actualSkipMs);
            LOGGER.info("[AudioPlayer] 开播前时间轴追平: +" + (skippedMicros / 1000L) + "ms");
        } catch (Exception e) {
            LOGGER.error("[AudioPlayer] 开播前追平失败: " + e.getMessage());
            LOGGER.error("[AudioPlayer] 开播前追平失败: ", e);
        }
    }

    private void applyRealtimeSyncCorrection(AudioFormat format, int frameSize, long nowMs) {
        if (!ENABLE_RUNTIME_SYNC_CORRECTION) {
            return;
        }

        if (!syncMode || syncTimelineAnchorMs <= 0 || audioStream == null || format == null) {
            return;
        }

        long targetMicros = Math.max(0L, (nowMs - syncTimelineAnchorMs) * 1000L);
        long lineMicros = 0L;
        if (dataLine != null) {
            try {
                lineMicros = Math.max(0L, dataLine.getMicrosecondPosition());
            } catch (Exception e) {
                lineMicros = 0L;
            }
        }

        long actualMicros = Math.max(currentMicroseconds, playbackBaseMicroseconds + lineMicros);
        long driftMicros = actualMicros - targetMicros;
        if (driftMicros <= -REALTIME_SYNC_DRIFT_THRESHOLD_US) {
            double bytesPerSecond = calculateBytesPerSecond(format);
            if (bytesPerSecond <= 0) {
                return;
            }

            long catchUpMicros = Math.min(REALTIME_SYNC_MAX_CATCHUP_US, -driftMicros);
            long bytesToSkip = alignBytesToFrame((long) ((catchUpMicros / 1_000_000.0) * bytesPerSecond),
                    Math.max(1, frameSize));
            if (bytesToSkip <= 0) {
                return;
            }

            try {
                long skippedBytes = consumeBytesFromStream(bytesToSkip, Math.max(1, frameSize));
                if (skippedBytes <= 0) {
                    return;
                }

                long skippedMicros = (long) ((skippedBytes * 1_000_000.0) / bytesPerSecond);
                playbackBaseMicroseconds = Math.max(0, playbackBaseMicroseconds + skippedMicros);
                currentMicroseconds = Math.max(currentMicroseconds, playbackBaseMicroseconds);
                actualSkipMs = playbackBaseMicroseconds / 1000L;
            } catch (Exception e) {
                LOGGER.error("[AudioPlayer] 运行时追平失败: " + e.getMessage());
            }
            return;
        }

        if (driftMicros >= REALTIME_SYNC_DRIFT_THRESHOLD_US) {
            long sleepMs = Math.min(REALTIME_SYNC_MAX_SLOWDOWN_SLEEP_MS,
                    Math.max(1L, (driftMicros - 6_000L) / 1000L));
            try {
                Thread.sleep(sleepMs);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private long alignBytesToFrame(long bytes, int frameSize) {
        if (bytes <= 0) {
            return 0;
        }

        int safeFrameSize = Math.max(1, frameSize);
        if (safeFrameSize <= 1) {
            return bytes;
        }

        return bytes - (bytes % safeFrameSize);
    }

    /**
     * 暂停播放
     */
    public void pause() {
        if (dataLine != null && isPlaying) {
            dataLine.stop();
            isPaused = true;
        }
    }

    /**
     * 恢复播放
     */
    public void resume() {
        if (dataLine != null && isPaused) {
            dataLine.start();
            isPaused = false;
            isPlaying = true;
        }
    }

    /**
     * 初始化并播放音频流
     */
    private void initAndPlay(AudioInputStream stream) throws Exception {
        if (stream == null) {
            throw new IllegalArgumentException("音频流不能为空");
        }

        AudioFormat format = stream.getFormat();

        LOGGER.info("[AudioPlayer] initAndPlay 开始");
        LOGGER.info("[AudioPlayer] 原始音频格式: " + format);
        LOGGER.info("[AudioPlayer] 原始采样率=" + format.getSampleRate() + "Hz, 声道=" + format.getChannels() +
                ", 位深=" + format.getSampleSizeInBits() + ", 帧率=" + format.getFrameRate() +
                ", 帧大小=" + format.getFrameSize());

        // 音高在 createPlayableAudioStream 阶段已经尝试转换并回退，避免在压缩流上直接变更采样率
        if (!AudioFormat.Encoding.PCM_SIGNED.equals(format.getEncoding())) {
            LOGGER.error("[AudioPlayer] 警告：当前播放流不是 PCM_SIGNED，可能导致设备不支持: " + format);
        }

        this.audioStream = stream;

        // 记录音频格式信息
        this.sampleRate = (int) format.getSampleRate();
        this.channels = format.getChannels();
        this.bitsPerSample = format.getSampleSizeInBits();
        updateEqCoefficientsIfNeeded();
        resetEqState();

        // 若前面未能估算总时长，这里再尝试一次
        if (totalMicroseconds <= 0) {
            long frames = stream.getFrameLength();
            if (frames > 0 && format.getFrameRate() > 0) {
                totalMicroseconds = (long) ((frames * 1_000_000.0) / format.getFrameRate());
            }
        }

        LOGGER.info(String.format("[AudioPlayer] 音频格式 - 采样率: %dHz, 声道: %d, 位深: %dbit, 总时长估计: %dms",
                sampleRate,
                channels,
                bitsPerSample,
                totalMicroseconds / 1000));

        // 创建数据行
        DataLine.Info info = new DataLine.Info(SourceDataLine.class, format);
        if (!AudioSystem.isLineSupported(info)) {
            throw new LineUnavailableException("SourceDataLine 不支持该格式: " + format);
        }

        LOGGER.info("[AudioPlayer] 正在打开 SourceDataLine...");
        dataLine = (SourceDataLine) AudioSystem.getLine(info);
        openDataLineWithLatencyHint(format);
        LOGGER.info("[AudioPlayer] SourceDataLine 打开成功，bufferSize=" + dataLine.getBufferSize());

        // 先等待到开播前小窗口，再按当前时刻重算一次时间轴偏移，避免提前准备导致的起播偏差。
        waitUntilScheduledStart(PRECISE_START_REALIGN_GUARD_MS);
        realignToTimelineBeforeStart(format);

        // 若服务端下发了调度时间，尽量精确等待到目标时间点再开声。
        waitUntilScheduledStart();

        if (stopRequested || Thread.currentThread().isInterrupted()) {
            LOGGER.info("[AudioPlayer] 开播前检测到停止请求，取消启动");
            cleanup();
            return;
        }

        SourceDataLine lineToStart = dataLine;
        if (lineToStart == null) {
            LOGGER.error("[AudioPlayer] 开播取消：SourceDataLine 在启动前已释放");
            cleanup();
            return;
        }

        applyPanControl();
        lineToStart.start();
        LOGGER.info("[AudioPlayer] SourceDataLine 已启动");

        final AudioFormat playbackFormat = format;
        final long baseMicrosecondsSnapshot = playbackBaseMicroseconds;

        isPlaying = true;
        isPaused = false;

        // 在单独线程中读取和播放音频数据
        playbackThread = new Thread(() -> {
            LOGGER.info("[AudioPlayer] 播放线程启动: " + Thread.currentThread().getName());
            try {
                byte[] buffer = new byte[PLAYBACK_WRITE_BUFFER_SIZE];
                int bytesRead;
                int frameSize = Math.max(1, playbackFormat.getFrameSize());
                long lastSyncCheckMs = 0L;
                boolean linePositionErrorLogged = false;

                while (isPlaying && !Thread.currentThread().isInterrupted()) {
                    if (isPaused) {
                        try {
                            Thread.sleep(10);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                            break;
                        }
                        continue;
                    }

                    long nowMs = System.currentTimeMillis();
                    if (ENABLE_RUNTIME_SYNC_CORRECTION && nowMs - lastSyncCheckMs >= REALTIME_SYNC_CHECK_INTERVAL_MS) {
                        applyRealtimeSyncCorrection(playbackFormat, frameSize, nowMs);
                        lastSyncCheckMs = nowMs;
                        if (Thread.currentThread().isInterrupted()) {
                            break;
                        }
                    }

                    bytesRead = audioStream.read(buffer, 0, buffer.length);
                    if (bytesRead == -1) {
                        break;
                    }

                    int frameAlignedBytes = (int) alignBytesToFrame(bytesRead, frameSize);
                    if (frameAlignedBytes <= 0) {
                        continue;
                    }

                    // 统一在 PCM 样本级别应用音量与声像，避免依赖设备 PAN 控件。
                    if (masterVolume < 0.999f || Math.abs(pan) > 0.001f || isEqActive()) {
                        applyGainAndPanToBuffer(buffer, frameAlignedBytes);
                    }

                    SourceDataLine lineRef = dataLine;
                    if (lineRef == null) {
                        break;
                    }

                    // 写入数据行进行播放
                    int written = lineRef.write(buffer, 0, frameAlignedBytes);

                    long lineMicros = 0;
                    try {
                        lineMicros = Math.max(0, lineRef.getMicrosecondPosition());
                    } catch (Exception e) {
                        if (!stopRequested && isPlaying && !linePositionErrorLogged) {
                            linePositionErrorLogged = true;
                            LOGGER.error("[AudioPlayer] 读取 dataLine 时间位置失败（后续省略重复日志）: " +
                                    e.getMessage());
                        }
                    }

                    long byLine = baseMicrosecondsSnapshot + lineMicros;
                    long byBytes = currentMicroseconds;
                    if (playbackFormat.getFrameSize() > 0 && playbackFormat.getFrameRate() > 0) {
                        byBytes += (long) (written * 1_000_000.0 /
                                (playbackFormat.getFrameSize() * playbackFormat.getFrameRate()));
                    }

                    currentMicroseconds = Math.max(byLine, byBytes);
                    if (totalMicroseconds > 0) {
                        currentMicroseconds = Math.min(currentMicroseconds, totalMicroseconds);
                    }
                }
            } catch (Exception e) {
                if (isPlaying) { // 如果不是主动停止才打印错误
                    LOGGER.error("[AudioPlayer] 播放线程错误: " + e.getMessage());
                    LOGGER.error("[AudioPlayer] 播放线程错误: ", e);
                }
            } finally {
                if (totalMicroseconds <= 0 && currentMicroseconds > 0) {
                    totalMicroseconds = currentMicroseconds;
                }
                cleanup();
            }
        }, "AudioPlaybackThread");
        playbackThread.setDaemon(true);
        playbackThread.start();
    }

    private void openDataLineWithLatencyHint(AudioFormat format) throws LineUnavailableException {
        int targetBufferBytes = calculateTargetLineBufferBytes(format);
        if (targetBufferBytes > 0) {
            try {
                dataLine.open(format, targetBufferBytes);
                return;
            } catch (LineUnavailableException e) {
                LOGGER.error("[AudioPlayer] 低延迟缓冲打开失败，回退默认缓冲: " + e.getMessage());
                LOGGER.error("[AudioPlayer] 低延迟缓冲打开失败，回退默认缓冲: ", e);
            }
        }

        dataLine.open(format);
    }

    private void waitUntilScheduledStart() {
        waitUntilScheduledStart(0L);
    }

    private void waitUntilScheduledStart(long guardMs) {
        long target = scheduledStartTimeMs;
        if (target <= 0) {
            return;
        }

        long safeGuardMs = Math.max(0L, guardMs);

        while (true) {
            if (stopRequested || Thread.currentThread().isInterrupted()) {
                return;
            }

            long now = System.currentTimeMillis();
            long remaining = target - now;
            if (remaining <= safeGuardMs) {
                return;
            }

            long sleepRemaining = remaining - safeGuardMs;

            try {
                if (sleepRemaining > PRECISE_START_SLEEP_GUARD_MS + 1L) {
                    Thread.sleep(sleepRemaining - PRECISE_START_SLEEP_GUARD_MS);
                } else if (sleepRemaining > 1L) {
                    Thread.sleep(1L);
                } else {
                    Thread.yield();
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    private int calculateTargetLineBufferBytes(AudioFormat format) {
        double bytesPerSecond = calculateBytesPerSecond(format);
        int frameSize = Math.max(1, format.getFrameSize());

        int targetBytes;
        if (bytesPerSecond > 0) {
            targetBytes = (int) Math.round(bytesPerSecond * (TARGET_LINE_BUFFER_MS / 1000.0));
        } else {
            targetBytes = MIN_LINE_BUFFER_BYTES;
        }

        targetBytes = Math.max(MIN_LINE_BUFFER_BYTES, targetBytes);
        targetBytes = Math.min(MAX_LINE_BUFFER_BYTES, targetBytes);
        targetBytes = (int) alignBytesToFrame(targetBytes, frameSize);

        if (targetBytes < frameSize) {
            targetBytes = frameSize;
        }
        return targetBytes;
    }

    /**
     * 停止播放并清理资源
     */
    public void stop() {
        stopRequested = true;
        isPlaying = false;

        Thread thread;
        synchronized (cleanupLock) {
            thread = playbackThread;
        }

        if (thread != null && thread != Thread.currentThread()) {
            thread.interrupt();
        }
        cleanup();
    }

    /**
     * 清理资源
     */
    private void cleanup() {
        SourceDataLine line;
        AudioInputStream stream;

        synchronized (cleanupLock) {
            line = dataLine;
            stream = audioStream;
            dataLine = null;
            audioStream = null;
            playbackThread = null;
            isPlaying = false;
            isPaused = false;
            syncMode = false;
            syncTimelineAnchorMs = 0;
            scheduledStartTimeMs = 0;
            syncOffsetMs = 0;
            actualSkipMs = 0;
            playbackBaseMicroseconds = 0;
        }

        if (line != null) {
            try {
                line.stop();
                line.flush();
                line.close();
            } catch (Exception e) {
                LOGGER.error("[AudioPlayer] 关闭 dataLine 失败: " + e.getMessage());
                LOGGER.error("[AudioPlayer] 关闭 dataLine 失败: ", e);
            }
        }
        if (stream != null) {
            try {
                stream.close();
            } catch (Exception e) {
                LOGGER.error("[AudioPlayer] 关闭 audioStream 失败: " + e.getMessage());
                LOGGER.error("[AudioPlayer] 关闭 audioStream 失败: ", e);
            }
        }
    }

    public boolean isPlaying() {
        return isPlaying && dataLine != null && dataLine.isRunning();
    }

    /**
     * 获取当前播放进度（毫秒）
     */
    public int getProgress() {
        long progressMicros = currentMicroseconds;

        if (dataLine != null) {
            try {
                long lineMicros = Math.max(0, dataLine.getMicrosecondPosition());
                progressMicros = Math.max(progressMicros, playbackBaseMicroseconds + lineMicros);
            } catch (Exception e) {
                LOGGER.error("[AudioPlayer] 获取播放进度失败: " + e.getMessage());
                LOGGER.error("[AudioPlayer] 获取播放进度失败: ", e);
            }
        }

        if (totalMicroseconds > 0) {
            progressMicros = Math.min(progressMicros, totalMicroseconds);
        }

        if (!isPlaying && !isPaused && dataLine == null) {
            return 0;
        }

        currentMicroseconds = Math.max(0, progressMicros);
        return (int) (currentMicroseconds / 1000);
    }

    /**
     * 获取音频总时长（毫秒）
     */
    public int getDuration() {
        long duration = totalMicroseconds > 0 ? totalMicroseconds : currentMicroseconds;
        return (int) (Math.max(0, duration) / 1000);
    }

    /**
     * 获取音频格式信息
     */
    public int getSampleRate() {
        return sampleRate;
    }

    public int getChannels() {
        return channels;
    }

    public int getBitsPerSample() {
        return bitsPerSample;
    }

    /**
     * 检查是否为立体声
     */
    public boolean isStereo() {
        return channels >= 2;
    }

    public String getAudioSource() {
        return audioSource;
    }

    public String getSourceUrl() {
        return sourceUrl;
    }

    /**
     * 设置主音量
     *
     * @param volume 音量值 (0.0 - 1.0)
     */
    public void setMasterVolume(float volume) {
        this.masterVolume = Math.max(0.0f, Math.min(1.0f, volume));
    }

    /**
     * 获取当前主音量
     */
    public float getMasterVolume() {
        return masterVolume;
    }

    /**
     * 设置音高调整
     *
     * @param pitch 音高值 (0.5 - 2.0, 1.0 = 正常)
     */
    public void setPitch(float pitch) {
        this.pitch = Math.max(0.5f, Math.min(2.0f, pitch));
        LOGGER.info("[AudioPlayer] 音高调整为: " + this.pitch);
    }

    /**
     * 获取当前音高
     */
    public float getPitch() {
        return pitch;
    }

    public void setPan(float pan) {
        this.pan = Math.max(-1.0f, Math.min(1.0f, pan));
        applyPanControl();
    }

    public void setChannelMode(SpeakerChannelMode mode) {
        this.channelMode = mode != null ? mode : SpeakerChannelMode.BOTH;
    }

    /**
     * 设置四段EQ增益。
     */
    public void setEqualizer(float subBassGain, float bassGain, float presenceGain, float airGain, float outputTrim) {
        this.eqSubBassGain = clampEqGain(subBassGain);
        this.eqBassGain = clampEqGain(bassGain);
        this.eqPresenceGain = clampEqGain(presenceGain);
        this.eqAirGain = clampEqGain(airGain);
        // 允许更低 trim：重低音曲线需要更多 headroom
        this.eqOutputTrim = Math.max(0.30f, Math.min(1.20f, outputTrim));
    }

    public float getPan() {
        return pan;
    }

    public SpeakerChannelMode getChannelMode() {
        return channelMode != null ? channelMode : SpeakerChannelMode.BOTH;
    }

    /**
     * 获取同步偏移量（毫秒）
     */
    public long getSyncOffsetMs() {
        return syncOffsetMs;
    }

    /**
     * 检查是否处于同步模式
     */
    public boolean isSyncMode() {
        return syncMode;
    }

    /**
     * 获取实际跳过的毫秒数（用于误差分析）
     */
    public long getActualSkipMs() {
        return actualSkipMs;
    }

    /**
     * 获取同步误差（毫秒）
     */
    public long getSyncErrorMs() {
        return Math.abs(actualSkipMs - syncOffsetMs);
    }

    /**
     * 在样本级别应用音量和左右声像。
     * 优先使用软件混音，确保在不支持 PAN 控件的设备上也有明显空间效果。
     */
    private void applyGainAndPanToBuffer(byte[] buffer, int length) {
        if (bitsPerSample != 16 || length <= 0) {
            return;
        }

        float safeVolume = Math.max(0.0f, Math.min(1.0f, masterVolume));
        float outputTrim = Math.max(0.30f, Math.min(1.20f, eqOutputTrim));
        boolean eqActive = isEqActive();

        if (channels >= 2) {
            float clampedPan = Math.max(-1.0f, Math.min(1.0f, pan));
            float widenedPan = (float) (Math.copySign(
                    Math.min(1.0, Math.pow(Math.abs(clampedPan), 0.78)),
                    clampedPan));
            SpeakerChannelMode effectiveChannelMode = getChannelMode();

            // Constant-power panning：保持整体响度更平稳，左右移动更明显。
            double angle = (widenedPan + 1.0) * (Math.PI / 4.0);
            float leftGain = (float) Math.cos(angle) * safeVolume * outputTrim;
            float rightGain = (float) Math.sin(angle) * safeVolume * outputTrim;

            // 轻度保留弱侧耳朵底噪，避免极端角度出现“一只耳朵几乎没声”的堵耳感。
            float absPan = Math.abs(widenedPan);
            float oppositeEarFloorRatio = 0.14f + 0.08f * absPan;
            float dominantGain = Math.max(leftGain, rightGain);
            float minEarGain = dominantGain * oppositeEarFloorRatio;
            leftGain = Math.max(leftGain, minEarGain);
            rightGain = Math.max(rightGain, minEarGain);

            // 归一化到目标能量，避免补偿后整体音量抬升。
            float energy = (float) Math.sqrt(leftGain * leftGain + rightGain * rightGain);
            float targetEnergy = safeVolume * outputTrim;
            if (energy > 1.0e-5f) {
                float norm = targetEnergy / energy;
                leftGain *= norm;
                rightGain *= norm;
            }

            for (int i = 0; i + 3 < length; i += 4) {
                float inputLeft = (short) ((buffer[i + 1] << 8) | (buffer[i] & 0xFF));
                float inputRight = (short) ((buffer[i + 3] << 8) | (buffer[i + 2] & 0xFF));

                float leftSample;
                float rightSample;
                switch (effectiveChannelMode) {
                    case LEFT -> {
                        leftSample = inputLeft;
                        rightSample = inputLeft;
                    }
                    case RIGHT -> {
                        leftSample = inputRight;
                        rightSample = inputRight;
                    }
                    case BOTH -> {
                        leftSample = inputLeft;
                        rightSample = inputRight;
                    }
                    default -> {
                        leftSample = inputLeft;
                        rightSample = inputRight;
                    }
                }

                if (eqActive) {
                    leftSample = processEqSample(leftSample, 0);
                    rightSample = processEqSample(rightSample, 1);
                }

                float mixedLeftSample = softLimitSample(leftSample * leftGain);
                float mixedRightSample = softLimitSample(rightSample * rightGain);

                int mixedLeft = clampPcm16(Math.round(mixedLeftSample));
                int mixedRight = clampPcm16(Math.round(mixedRightSample));

                buffer[i] = (byte) (mixedLeft & 0xFF);
                buffer[i + 1] = (byte) ((mixedLeft >> 8) & 0xFF);
                buffer[i + 2] = (byte) (mixedRight & 0xFF);
                buffer[i + 3] = (byte) ((mixedRight >> 8) & 0xFF);
            }
            return;
        }

        // 单声道回退：仅应用音量。
        for (int i = 0; i + 1 < length; i += 2) {
            float sample = (short) ((buffer[i + 1] << 8) | (buffer[i] & 0xFF));
            if (eqActive) {
                sample = processEqSample(sample, 0);
            }
            float mixedSample = softLimitSample(sample * safeVolume * outputTrim);
            int mixed = clampPcm16(Math.round(mixedSample));
            buffer[i] = (byte) (mixed & 0xFF);
            buffer[i + 1] = (byte) ((mixed >> 8) & 0xFF);
        }
    }

    private boolean isEqActive() {
        return Math.abs(eqSubBassGain - 1.0f) > 0.001f
                || Math.abs(eqBassGain - 1.0f) > 0.001f
                || Math.abs(eqPresenceGain - 1.0f) > 0.001f
                || Math.abs(eqAirGain - 1.0f) > 0.001f
                || Math.abs(eqOutputTrim - 1.0f) > 0.001f;
    }

    private float processEqSample(float inputSample, int channel) {
        int ch = channel <= 0 ? 0 : 1;

        float lpSub = eqLpSubState[ch] + eqSubAlpha * (inputSample - eqLpSubState[ch]);
        eqLpSubState[ch] = lpSub;

        float lpBass = eqLpBassState[ch] + eqBassAlpha * (inputSample - eqLpBassState[ch]);
        eqLpBassState[ch] = lpBass;

        float lpPresence = eqLpPresenceState[ch] + eqPresenceAlpha * (inputSample - eqLpPresenceState[ch]);
        eqLpPresenceState[ch] = lpPresence;

        float sub = lpSub;
        float bass = lpBass - lpSub;
        float presence = lpPresence - lpBass;
        float air = inputSample - lpPresence;

        // 低频合成后再 soft-knee：热信号自动让一点，保护冲击感且不易破音
        float low = softCompressLowBand(sub * eqSubBassGain + bass * eqBassGain);

        return low
                + presence * eqPresenceGain
                + air * eqAirGain;
    }

    private static float softCompressLowBand(float lowSample) {
        float abs = Math.abs(lowSample);
        if (abs <= LOW_BAND_SOFT_START) {
            return lowSample;
        }
        float over = abs - LOW_BAND_SOFT_START;
        float compressed = LOW_BAND_SOFT_START
                + LOW_BAND_SOFT_RANGE * (1.0f - (float) Math.exp(-over / LOW_BAND_SOFT_RANGE));
        return Math.copySign(compressed, lowSample);
    }

    private static float softLimitSample(float sample) {
        float abs = Math.abs(sample);
        if (abs <= LIMITER_THRESHOLD) {
            return sample;
        }
        float over = abs - LIMITER_THRESHOLD;
        float knee = LIMITER_CEILING - LIMITER_THRESHOLD;
        float limited = LIMITER_THRESHOLD + knee * (1.0f - (float) Math.exp(-over / knee * 1.20f));
        if (limited > LIMITER_CEILING) {
            limited = LIMITER_CEILING;
        }
        return Math.copySign(limited, sample);
    }

    private void updateEqCoefficientsIfNeeded() {
        int safeRate = Math.max(8000, sampleRate > 0 ? sampleRate : (int) DEFAULT_SAMPLE_RATE);
        if (safeRate == eqConfiguredSampleRate) {
            return;
        }

        eqSubAlpha = computeOnePoleAlpha(EQ_SUB_CUTOFF_HZ, safeRate);
        eqBassAlpha = computeOnePoleAlpha(EQ_BASS_CUTOFF_HZ, safeRate);
        eqPresenceAlpha = computeOnePoleAlpha(EQ_PRESENCE_CUTOFF_HZ, safeRate);
        eqConfiguredSampleRate = safeRate;
    }

    private float computeOnePoleAlpha(float cutoffHz, int sampleRateHz) {
        double omega = (2.0 * Math.PI * cutoffHz) / Math.max(1, sampleRateHz);
        return (float) (omega / (1.0 + omega));
    }

    private void resetEqState() {
        eqLpSubState[0] = 0.0f;
        eqLpSubState[1] = 0.0f;
        eqLpBassState[0] = 0.0f;
        eqLpBassState[1] = 0.0f;
        eqLpPresenceState[0] = 0.0f;
        eqLpPresenceState[1] = 0.0f;
    }

    private float clampEqGain(float gain) {
        // 下限放宽：大口径角色会把中高段压到 0.12~0.2
        return Math.max(0.12f, Math.min(2.10f, gain));
    }

    private int clampPcm16(int sample) {
        return Math.max(-32768, Math.min(32767, sample));
    }

    private void applyPanControl() {
        if (dataLine == null) {
            return;
        }

        // PCM立体声情况下优先使用软件声像，避免与硬件 PAN 双重叠加。
        if (bitsPerSample == 16 && channels >= 2) {
            return;
        }

        try {
            if (dataLine.isControlSupported(FloatControl.Type.PAN)) {
                FloatControl panControl = (FloatControl) dataLine.getControl(FloatControl.Type.PAN);
                panControl.setValue(pan);
            }
        } catch (Exception e) {
            LOGGER.error("[AudioPlayer] 应用声像控制失败: " + e.getMessage());
            LOGGER.error("[AudioPlayer] 应用声像控制失败: ", e);
        }
    }

    private void safeCloseStream(AudioInputStream stream) {
        if (stream != null) {
            try {
                stream.close();
            } catch (Exception e) {
                LOGGER.error("[AudioPlayer] 关闭临时音频流失败: " + e.getMessage());
                LOGGER.error("[AudioPlayer] 关闭临时音频流失败: ", e);
            }
        }
    }

    private void closeInputQuietly(InputStream stream) {
        if (stream == null) {
            return;
        }
        try {
            stream.close();
        } catch (Exception e) {
            LOGGER.error("[AudioPlayer] 关闭格式探测输入流失败: " + e.getMessage());
        }
    }

    /**
     * 文件验证结果类
     */
    public static class FileValidationResult {
        private final boolean valid;
        private final String errorMessage;
        private final String validatedPath;

        public FileValidationResult(boolean valid, String message) {
            this.valid = valid;
            if (valid) {
                this.validatedPath = message;
                this.errorMessage = null;
            } else {
                this.validatedPath = null;
                this.errorMessage = message;
            }
        }

        public boolean isValid() {
            return valid;
        }

        public String getErrorMessage() {
            return errorMessage;
        }

        public String getValidatedPath() {
            return validatedPath;
        }
    }
}
