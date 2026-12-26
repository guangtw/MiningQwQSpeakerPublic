package com.example.audio;

import com.example.audio.soundfield.SoundfieldEngine;
import com.example.audio.soundfield.SoundfieldMixCoordinator;
import net.minecraft.util.math.BlockPos;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioInputStream;
import javax.sound.sampled.UnsupportedAudioFileException;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * 演唱会级共享主时钟会话：一首歌只解码一次，多音箱共享同一时间轴。
 * <p>
 * PCM 主时钟接入 {@link SoundfieldEngine} 全新声场渲染（非 V1 声学管线）。
 */
public final class ConcertPlaybackSession {

    private static final Logger LOGGER = LoggerFactory.getLogger(ConcertPlaybackSession.class);
    private static final int PLAYBACK_READ_BUFFER_SIZE = 2048;
    private static final int FRAME_ALIGN_BUFFER_SIZE = 32768;
    private static final long PRECISE_START_SLEEP_GUARD_MS = 2L;
    private static final long PRECISE_START_REALIGN_GUARD_MS = 6L;
    private static final long ASSEMBLY_GRACE_MS = 180L;
    private static final long ASSEMBLY_MAX_WAIT_MS = 2_500L;
    private static final AtomicInteger SESSION_THREAD_SEQ = new AtomicInteger(1);

    static long preparationRetryDelayMs(int completedAttempts, boolean recoverable) {
        if (!recoverable) {
            return -1L;
        }
        return switch (completedAttempts) {
            case 1 -> 500L;
            case 2 -> 2_000L;
            default -> -1L;
        };
    }

    static boolean isRecoverablePreparationFailure(Throwable error) {
        Throwable current = error;
        while (current != null) {
            if (current instanceof SecurityException
                    || current instanceof UnsupportedAudioFileException
                    || current instanceof FileNotFoundException) {
                return false;
            }
            String message = current.getMessage();
            if (message != null) {
                String lower = message.toLowerCase(Locale.ROOT);
                if (lower.contains("401") || lower.contains("403")
                        || lower.contains("forbidden") || lower.contains("版权")
                        || lower.contains("无版权") || lower.contains("trial")) {
                    return false;
                }
            }
            current = current.getCause();
        }
        return error instanceof IOException;
    }

    public static final class Voice {
        final BlockPos speakerPos;
        volatile boolean removed;

        Voice(BlockPos speakerPos) {
            this.speakerPos = speakerPos;
        }
    }

    private final StageEnvelope meter;
    private final BlockPos consolePos;
    private final long syncEpoch;
    private final String audioSource;
    private final String sourceUrl;
    private final long localTimelineStartMs;
    private final int expectedGroupSize;
    private final Consumer<ConcertPlaybackSession> onEnded;
    /** true：主时钟从 StageCefAudioBridge 拉 PCM（实时流，无需节流）。 */
    private final boolean liveCefMode;

    private final Map<BlockPos, Voice> voices = new ConcurrentHashMap<>();
    private final Object lifecycleLock = new Object();
    private final AtomicBoolean prepareStarted = new AtomicBoolean(false);
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicBoolean stopRequested = new AtomicBoolean(false);
    private final AtomicBoolean recheckScheduled = new AtomicBoolean();
    private final AtomicBoolean cleanedUp = new AtomicBoolean(false);
    private final AtomicBoolean paused = new AtomicBoolean(false);
    /** 仅在音乐会音频线程执行 OpenAL flush（对齐 Channel 单线程 AL） */
    private final AtomicBoolean flushRequested = new AtomicBoolean(false);
    private final AtomicLong masterSampleIndex = new AtomicLong(0L);
    private final AtomicInteger progressMs = new AtomicInteger(0);

    private volatile long baseScheduledStartMs;
    private volatile long minVoiceScheduledStartMs = Long.MAX_VALUE;
    private volatile Thread playbackThread;
    private volatile AudioInputStream masterStream;
    private volatile AudioFormat format;
    private volatile SoundfieldMixCoordinator.Handle mixHandle;
    private volatile int frameSize = 4;
    private volatile float sampleRate = 44100.0f;
    private volatile int channels = 2;
    private volatile long seekBaseMs;
    private volatile long totalDurationMs = -1L;

    public ConcertPlaybackSession(
            BlockPos consolePos,
            long syncEpoch,
            String audioSource,
            String sourceUrl,
            long localTimelineStartMs,
            int expectedGroupSize,
            Consumer<ConcertPlaybackSession> onEnded) {
        this(consolePos, syncEpoch, audioSource, sourceUrl, localTimelineStartMs, expectedGroupSize, onEnded, false);
    }

    /**
     * 舞台网页直播会话：不解码文件，主时钟读 {@link StageCefAudioBridge}。
     */
    public static ConcertPlaybackSession createLiveCef(
            BlockPos consolePos,
            long syncEpoch,
            int expectedGroupSize,
            int sampleRateHint,
            Consumer<ConcertPlaybackSession> onEnded) {
        ConcertPlaybackSession session = new ConcertPlaybackSession(
                consolePos,
                syncEpoch,
                "stage_cef",
                "cef://stage",
                System.currentTimeMillis(),
                expectedGroupSize,
                onEnded,
                true);
        if (sampleRateHint > 0) {
            session.sampleRate = sampleRateHint;
        }
        return session;
    }

    private ConcertPlaybackSession(
            BlockPos consolePos,
            long syncEpoch,
            String audioSource,
            String sourceUrl,
            long localTimelineStartMs,
            int expectedGroupSize,
            Consumer<ConcertPlaybackSession> onEnded,
            boolean liveCefMode) {
        this.consolePos = consolePos;
        this.meter = new StageEnvelope(consolePos.asLong());
        this.syncEpoch = Math.max(1L, syncEpoch);
        this.audioSource = audioSource != null ? audioSource : "netease";
        this.sourceUrl = sourceUrl != null ? sourceUrl : "";
        this.localTimelineStartMs = localTimelineStartMs;
        this.expectedGroupSize = Math.max(1, expectedGroupSize);
        this.onEnded = onEnded;
        this.liveCefMode = liveCefMode;
        this.baseScheduledStartMs = System.currentTimeMillis();
    }

    public boolean isLiveCefMode() {
        return liveCefMode;
    }

    public BlockPos getConsolePos() {
        return consolePos;
    }

    public long getSyncEpoch() {
        return syncEpoch;
    }

    public String getSourceUrl() {
        return sourceUrl;
    }

    public boolean isRunning() {
        return running.get() && !stopRequested.get();
    }

    public int getVoiceCount() {
        return voices.size();
    }

    public int getProgressMs() {
        return Math.max(0, progressMs.get());
    }

    public boolean containsSpeaker(BlockPos speakerPos) {
        return speakerPos != null && voices.containsKey(speakerPos);
    }

    public Set<BlockPos> copyVoicePositions() {
        return Set.copyOf(voices.keySet());
    }

    /**
     * 注册音箱声部（保留共享主时钟调度语义；声学参数由未来渲染层接入）。
     */
    public void addOrUpdateVoice(
            BlockPos speakerPos,
            long localScheduledStartMs) {
        if (speakerPos == null || stopRequested.get()) {
            return;
        }

        voices.computeIfAbsent(speakerPos, Voice::new);

        long safeScheduled = localScheduledStartMs > 0L ? localScheduledStartMs : System.currentTimeMillis();
        synchronized (lifecycleLock) {
            minVoiceScheduledStartMs = Math.min(minVoiceScheduledStartMs, safeScheduled);
            baseScheduledStartMs = minVoiceScheduledStartMs;
        }

        maybeStartPrepare();
    }

    /**
     * 热加入：挂到已在播放的会话，从当前样本位置继续。
     */
    public void hotJoinVoice(BlockPos speakerPos) {
        if (speakerPos == null || stopRequested.get()) {
            return;
        }
        voices.computeIfAbsent(speakerPos, Voice::new);
    }

    public void removeVoice(BlockPos speakerPos) {
        if (speakerPos == null) {
            return;
        }
        Voice voice = voices.remove(speakerPos);
        if (voice != null) {
            voice.removed = true;
        }
        if (voices.isEmpty()) {
            stop();
        }
    }

    public void pause() {
        paused.set(true);
        flushRequested.set(true);
        if (mixHandle != null) SoundfieldEngine.get().pauseSession(mixHandle);
    }

    public void resume() {
        if (stopRequested.get()) {
            return;
        }
        flushRequested.set(true);
        if (mixHandle != null) SoundfieldEngine.get().resumeSession(mixHandle);
        paused.set(false);
    }

    public void stop() {
        meter.close();
        stopRequested.set(true);
        running.set(false);
        paused.set(false);

        Thread thread = playbackThread;
        if (thread != null && thread != Thread.currentThread()) {
            thread.interrupt();
        }

        if (!cleanedUp.compareAndSet(false, true)) {
            return;
        }

        voices.clear();
        SoundfieldEngine.endSessionIfPresent(mixHandle);

        AudioInputStream stream;
        synchronized (lifecycleLock) {
            stream = masterStream;
            masterStream = null;
        }
        closeStreamAsync(stream);

        if (onEnded != null) {
            try {
                onEnded.accept(this);
            } catch (Exception e) {
                LOGGER.error("[ConcertPlaybackSession] onEnded 回调失败: " + e.getMessage());
            }
        }
    }

    /**
     * 解码流的 close 可能等待正在进行的 SPI 读取，绝不能在渲染/网络回调线程执行。
     */
    private static void closeStreamAsync(AudioInputStream stream) {
        if (stream == null) {
            return;
        }
        Thread closer = new Thread(() -> {
            try {
                stream.close();
            } catch (Exception ignored) {
            }
        }, "ConcertStreamClose-" + SESSION_THREAD_SEQ.getAndIncrement());
        closer.setDaemon(true);
        closer.start();
    }

    private void maybeStartPrepare() {
        if (prepareStarted.get() || stopRequested.get()) {
            return;
        }

        int ready = voices.size();
        long now = System.currentTimeMillis();
        long earliestSchedule = minVoiceScheduledStartMs == Long.MAX_VALUE ? now : minVoiceScheduledStartMs;
        long waitBudget = Math.max(0L, earliestSchedule - now);

        boolean groupComplete = ready >= expectedGroupSize;
        boolean graceElapsed = ready > 0 && waitBudget <= ASSEMBLY_GRACE_MS;
        boolean maxWait = ready > 0 && waitBudget <= 0 && (now - (earliestSchedule - ASSEMBLY_MAX_WAIT_MS)) > 0;

        if (!groupComplete && !graceElapsed && ready < expectedGroupSize) {
            if (waitBudget > ASSEMBLY_GRACE_MS && ready < expectedGroupSize) {
                scheduleAssemblyRecheck(Math.min(ASSEMBLY_GRACE_MS, Math.max(20L, waitBudget - ASSEMBLY_GRACE_MS)));
                return;
            }
        }

        if (!groupComplete && ready < expectedGroupSize && waitBudget > ASSEMBLY_MAX_WAIT_MS) {
            scheduleAssemblyRecheck(80L);
            return;
        }

        if (!prepareStarted.compareAndSet(false, true)) {
            return;
        }

        Runnable body = liveCefMode ? this::prepareAndRunLive : this::prepareAndRun;
        String name = liveCefMode
                ? "ConcertLiveCef-" + SESSION_THREAD_SEQ.getAndIncrement()
                : "ConcertMaster-" + SESSION_THREAD_SEQ.getAndIncrement();
        Thread worker = new Thread(body, name);
        worker.setDaemon(true);
        playbackThread = worker;
        worker.start();
    }

    /**
     * 网页音频：从 CEF 捕获拉 PCM（实时流），静音消费推进进度。
     */
    private void prepareAndRunLive() {
        try {
            if (stopRequested.get()) {
                return;
            }

            int sr = StageCefAudioBridge.get().getSampleRate();
            if (sr <= 0) {
                sr = (int) sampleRate;
            }
            this.sampleRate = sr;
            this.channels = 2;
            this.frameSize = 4;
            this.format = new AudioFormat(AudioFormat.Encoding.PCM_SIGNED,
                    sr, 16, 2, 4, sr, false);
            this.seekBaseMs = 0L;
            this.totalDurationMs = -1L;

            LOGGER.info("[ConcertPlaybackSession] LIVE CEF 会话 console=" + consolePos
                    + " epoch=" + syncEpoch
                    + " voices=" + voices.size()
                    + " " + sr + "Hz stereo");

            mixHandle = SoundfieldEngine.get().beginSession(consolePos, sr);

            // 尽快开播，网页流不能等装配太久
            long baseSchedule = System.currentTimeMillis() + 40L;
            synchronized (lifecycleLock) {
                baseScheduledStartMs = baseSchedule;
            }
            waitUntil(baseSchedule);
            if (stopRequested.get()) {
                return;
            }

            running.set(true);
            LOGGER.info("[ConcertPlaybackSession] LIVE CEF 主时钟开播 epoch=" + syncEpoch
                    + " voices=" + voices.size());
            runLiveMasterLoop();
        } catch (Exception e) {
            LOGGER.error("[ConcertPlaybackSession] LIVE 会话失败: " + e.getMessage());
            LOGGER.error("[ConcertPlaybackSession] LIVE 会话失败: ", e);
        } finally {
            running.set(false);
            SoundfieldEngine.endSessionIfPresent(mixHandle);
            stop();
        }
    }

    private void runLiveMasterLoop() {
        byte[] masterBuf = new byte[PLAYBACK_READ_BUFFER_SIZE];
        int safeFrameSize = 4;
        int maxFrames = PLAYBACK_READ_BUFFER_SIZE / safeFrameSize;
        StageCefAudioBridge bridge = StageCefAudioBridge.get();

        while (!stopRequested.get() && !Thread.currentThread().isInterrupted()) {
            if (!bridge.isStreamLive()) {
                break;
            }
            drainFlushRequest();
            if (paused.get()) {
                try {
                    Thread.sleep(10L);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
                continue;
            }

            int frames = bridge.readStereoPcm16(masterBuf, maxFrames);
            if (frames <= 0) {
                try {
                    Thread.sleep(2L);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
                continue;
            }

            meter.feed(masterBuf, frames, sampleRate);
            SoundfieldEngine.get().processPcm(mixHandle, masterBuf, frames, copyVoicePositions());
            masterSampleIndex.addAndGet(frames);
            long playedMs = (long) ((masterSampleIndex.get() * 1000.0) / Math.max(1.0, sampleRate));
            progressMs.set((int) Math.max(0L, playedMs));
        }
    }

    private void scheduleAssemblyRecheck(long delayMs) {
        if (!recheckScheduled.compareAndSet(false, true)) return;
        Thread t = new Thread(() -> {
            try {
                Thread.sleep(Math.max(10L, delayMs));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
            recheckScheduled.set(false);
            if (!prepareStarted.get() && !stopRequested.get()) {
                maybeStartPrepare();
            }
        }, "ConcertAssemble-" + SESSION_THREAD_SEQ.getAndIncrement());
        t.setDaemon(true);
        t.start();
    }

    private void prepareAndRun() {
        try {
            if (stopRequested.get()) {
                return;
            }

            LOGGER.info("[ConcertPlaybackSession] 准备会话 console=" + consolePos
                    + " epoch=" + syncEpoch
                    + " voices=" + voices.size()
                    + " expected=" + expectedGroupSize
                    + " source=" + audioSource);

            File localFile;
            AudioInputStream stream;
            int completedAttempts = 0;
            while (true) {
                if (preparationCancelled()) {
                    return;
                }
                AudioInputStream openedStream = null;
                try {
                    localFile = "asset".equals(audioSource)
                            ? com.example.stagelink.StageClient.await(sourceUrl,this::preparationCancelled)
                            : AudioPlayer.materializeLocalAudioFile(audioSource, sourceUrl);
                    if (preparationCancelled()) {
                        return;
                    }
                    openedStream = "asset".equals(audioSource)
                            ? com.example.stagelink.AssetStore.open(localFile,new com.example.stagelink.Asset(sourceUrl).extension())
                            : AudioPlayer.openPlayableAudioStream(localFile);
                    if (preparationCancelled()) {
                        closeStreamAsync(openedStream);
                        return;
                    }
                    stream = openedStream;
                    break;
                } catch (Exception preparationError) {
                    closeStreamAsync(openedStream);
                    completedAttempts++;
                    long retryDelayMs = preparationRetryDelayMs(
                            completedAttempts, isRecoverablePreparationFailure(preparationError));
                    if (retryDelayMs < 0L || preparationCancelled()) {
                        throw preparationError;
                    }
                    LOGGER.error("[ConcertPlaybackSession] 音频准备失败，将在 " + retryDelayMs
                            + "ms 后重试（attempt=" + completedAttempts + ", epoch=" + syncEpoch + "): "
                            + preparationError.getMessage());
                    try {
                        Thread.sleep(retryDelayMs);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                    if (preparationCancelled()) {
                        return;
                    }
                }
            }

            synchronized (lifecycleLock) {
                if (stopRequested.get()) {
                    closeStreamAsync(stream);
                    return;
                }
                this.masterStream = stream;
            }
            this.format = stream.getFormat();
            this.sampleRate = format.getSampleRate() > 0 ? format.getSampleRate() : 44100.0f;
            this.channels = Math.max(1, format.getChannels());
            this.frameSize = Math.max(1, format.getFrameSize());
            this.totalDurationMs = estimateDurationMs(stream, localFile);

            long baseSchedule;
            synchronized (lifecycleLock) {
                baseSchedule = minVoiceScheduledStartMs == Long.MAX_VALUE
                        ? System.currentTimeMillis()
                        : minVoiceScheduledStartMs;
                baseScheduledStartMs = baseSchedule;
            }

            // 目标内容偏移：以基准调度时刻相对时间轴的位置为准，并在等待期间动态追平。
            long targetContentMs = Math.max(0L, baseSchedule - localTimelineStartMs);
            if (targetContentMs > 0L) {
                skipToOffsetMs(stream, targetContentMs);
            }
            seekBaseMs = targetContentMs;

            // 再等一小段时间，收齐同批迟到的 SpeakerPlayPacket
            long assembleDeadline = Math.min(baseSchedule - 40L, System.currentTimeMillis() + ASSEMBLY_GRACE_MS);
            while (!stopRequested.get() && System.currentTimeMillis() < assembleDeadline
                    && voices.size() < expectedGroupSize) {
                try {
                    Thread.sleep(15L);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }

            // 若准备过久，再追平一次到“即将开播”的墙钟位置
            waitUntil(baseSchedule - PRECISE_START_REALIGN_GUARD_MS);
            long now = System.currentTimeMillis();
            long desiredMs = Math.max(0L, now - localTimelineStartMs);
            long currentMs = seekBaseMs + (long) ((masterSampleIndex.get() * 1000.0) / sampleRate);
            // masterSampleIndex still 0 here — skip advanced seekBaseMs via stream only
            currentMs = seekBaseMs;
            long catchUp = desiredMs - currentMs;
            if (catchUp >= 8L) {
                skipToOffsetMs(stream, catchUp);
                seekBaseMs += catchUp;
            }

            waitUntil(baseSchedule);
            if (stopRequested.get()) {
                return;
            }

            mixHandle = SoundfieldEngine.get().beginSession(consolePos, sampleRate);

            running.set(true);
            LOGGER.info("[ConcertPlaybackSession] 主时钟开播 epoch=" + syncEpoch
                    + " voices=" + voices.size()
                    + " seekBaseMs=" + seekBaseMs
                    + " format=" + format);

            runMasterLoop(stream);
        } catch (Exception e) {
            if (preparationCancelled() || e instanceof InterruptedException) return;
            LOGGER.error("[ConcertPlaybackSession] 会话失败 epoch=" + syncEpoch + ": " + e.getMessage());
            LOGGER.error("[ConcertPlaybackSession] 会话失败 epoch=" + syncEpoch + ": ", e);
        } finally {
            running.set(false);
            SoundfieldEngine.endSessionIfPresent(mixHandle);
            stop();
        }
    }

    private boolean preparationCancelled() {
        return stopRequested.get() || Thread.currentThread().isInterrupted();
    }

    private void runMasterLoop(AudioInputStream stream) throws IOException {
        byte[] masterBuf = new byte[PLAYBACK_READ_BUFFER_SIZE];
        int safeFrameSize = Math.max(1, frameSize);
        long loopStartNs = System.nanoTime();
        long renderedFrames = 0L;

        while (!stopRequested.get() && !Thread.currentThread().isInterrupted()) {
            drainFlushRequest();
            if (paused.get()) {
                try {
                    Thread.sleep(10L);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
                // reset pacing anchor after pause
                loopStartNs = System.nanoTime();
                renderedFrames = 0L;
                continue;
            }

            int bytesRead = stream.read(masterBuf, 0, masterBuf.length);
            if (bytesRead < 0) {
                break;
            }
            if (bytesRead == 0) { java.util.concurrent.locks.LockSupport.parkNanos(1_000_000L); continue; }
            int frameAligned = bytesRead - (bytesRead % safeFrameSize);
            if (frameAligned <= 0) {
                continue;
            }
            int frames = frameAligned / safeFrameSize;

            // Convert to stereo interleaved PCM16 if source is mono or multi-channel
            byte[] renderBuf = masterBuf;
            int renderFrames = frames;
            if (channels == 1 && frameSize >= 2) {
                renderBuf = monoToStereoPcm16(masterBuf, frames);
            } else if (channels > 2) {
                renderBuf = downmixToStereoPcm16(masterBuf, frames, channels, frameSize);
            }

            meter.feed(renderBuf, renderFrames, sampleRate);
            SoundfieldEngine.get().processPcm(mixHandle, renderBuf, renderFrames, copyVoicePositions());

            masterSampleIndex.addAndGet(frames);
            renderedFrames += frames;
            long playedMs = seekBaseMs + (long) ((masterSampleIndex.get() * 1000.0) / Math.max(1.0, sampleRate));
            progressMs.set((int) Math.max(0L, playedMs));

            // Pace to realtime if SourceDataLine buffer is large (avoid runaway decode)
            long expectedNs = (long) (renderedFrames * 1_000_000_000.0 / Math.max(1.0, sampleRate));
            long elapsedNs = System.nanoTime() - loopStartNs;
            long sleepNs = expectedNs - elapsedNs;
            if (sleepNs > 2_000_000L) {
                try {
                    Thread.sleep(sleepNs / 1_000_000L, (int) (sleepNs % 1_000_000L));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }
    }

    private void drainFlushRequest() {
        if (!flushRequested.compareAndSet(true, false)) {
            return;
        }
        try {
            SoundfieldEngine.get().flushPlayback();
        } catch (Throwable t) {
            LOGGER.error("[ConcertPlaybackSession] flushPlayback: " + t.getMessage());
        }
    }

    static byte[] monoToStereoPcm16(byte[] mono, int frames) {
        byte[] stereo = new byte[frames * 4];
        for (int i = 0; i < frames; i++) {
            byte lo = mono[i * 2];
            byte hi = mono[i * 2 + 1];
            stereo[i * 4] = lo;
            stereo[i * 4 + 1] = hi;
            stereo[i * 4 + 2] = lo;
            stereo[i * 4 + 3] = hi;
        }
        return stereo;
    }

    private static byte[] downmixToStereoPcm16(byte[] multi, int frames, int ch, int frameSize) {
        byte[] stereo = new byte[frames * 4];
        int bytesPerSample = 2;
        for (int i = 0; i < frames; i++) {
            int base = i * frameSize;
            int l = sample16(multi, base);
            int r = ch > 1 ? sample16(multi, base + bytesPerSample) : l;
            stereo[i * 4] = (byte) (l & 0xff);
            stereo[i * 4 + 1] = (byte) ((l >> 8) & 0xff);
            stereo[i * 4 + 2] = (byte) (r & 0xff);
            stereo[i * 4 + 3] = (byte) ((r >> 8) & 0xff);
        }
        return stereo;
    }

    private static int sample16(byte[] b, int off) {
        if (off + 1 >= b.length) {
            return 0;
        }
        return (short) ((b[off] & 0xff) | (b[off + 1] << 8));
    }

    private void skipToOffsetMs(AudioInputStream stream, long offsetMs) throws IOException {
        if (stream == null || offsetMs <= 0L || format == null) {
            return;
        }

        double bytesPerSecond;
        if (format.getFrameSize() > 0 && format.getFrameRate() > 0) {
            bytesPerSecond = format.getFrameSize() * format.getFrameRate();
        } else {
            bytesPerSecond = sampleRate * channels * 2.0;
        }
        if (bytesPerSecond <= 0) {
            return;
        }

        int fs = Math.max(1, frameSize);
        long bytesToSkip = (long) ((offsetMs / 1000.0) * bytesPerSecond);
        bytesToSkip -= bytesToSkip % fs;
        if (bytesToSkip <= 0) {
            return;
        }

        byte[] buffer = new byte[FRAME_ALIGN_BUFFER_SIZE - (FRAME_ALIGN_BUFFER_SIZE % fs)];
        if (buffer.length <= 0) {
            buffer = new byte[fs];
        }

        long skipped = 0;
        while (skipped < bytesToSkip && !stopRequested.get() && !Thread.currentThread().isInterrupted()) {
            int toRead = (int) Math.min(buffer.length, bytesToSkip - skipped);
            toRead -= toRead % fs;
            if (toRead <= 0) {
                break;
            }
            int read = stream.read(buffer, 0, toRead);
            if (read < 0) {
                break;
            }
            if (read == 0) java.util.concurrent.locks.LockSupport.parkNanos(1_000_000L);
            skipped += read;
        }

        LOGGER.info("[ConcertPlaybackSession] 主时钟 skip " + offsetMs + "ms，实际字节=" + skipped);
    }

    private long estimateDurationMs(AudioInputStream stream, File file) {
        try {
            if (stream != null && stream.getFrameLength() > 0 && stream.getFormat().getFrameRate() > 0) {
                return (long) ((stream.getFrameLength() * 1000.0) / stream.getFormat().getFrameRate());
            }
        } catch (Exception ignored) {
        }
        return -1L;
    }

    private void waitUntil(long targetMs) {
        if (targetMs <= 0L) {
            return;
        }
        while (!stopRequested.get()) {
            long remaining = targetMs - System.currentTimeMillis();
            if (remaining <= 0L) {
                return;
            }
            try {
                if (remaining > PRECISE_START_SLEEP_GUARD_MS + 1L) {
                    Thread.sleep(remaining - PRECISE_START_SLEEP_GUARD_MS);
                } else if (remaining > 1L) {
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
}
