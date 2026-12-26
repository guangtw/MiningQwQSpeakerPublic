package com.example.audio.soundfield;

import com.example.audio.soundfield.propagation.RoomEstimate;
import com.example.audio.soundfield.propagation.RoomSemantics;
import com.example.audio.soundfield.render.ParameterBank;
import com.example.audio.soundfield.render.SoundfieldRenderer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.DataLine;
import javax.sound.sampled.SourceDataLine;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 音乐会声场输出：软件混响（FDN + 早反射 + 拍击）+ JavaSound。
 * <p>
 * 与 Minecraft OpenAL <b>完全隔离</b>，避免共享上下文导致的卡顿/全游戏静音。
 * 房间语义仍来自路径追踪 → {@link RoomEstimate} → 混音器映射。
 */
public final class SoundfieldPipeline {
    private static final Logger LOGGER = LoggerFactory.getLogger(SoundfieldPipeline.class);
    private static final float LINE_BUFFER_SEC = 0.20f;
    private static final float TARGET_QUEUED_SEC = 0.04f;
    private static final int WRITE_CHUNK_FRAMES = 512;

    private final SoundfieldConfig config;
    private final ParameterBank bank;
    private final SoundfieldRenderer mixer;
    private final PipelineClock clock = new PipelineClock();

    private final AtomicBoolean sessionOpen = new AtomicBoolean(false);
    // Never take the render/write monitor on the disconnect thread.
    private final Object lifecycle = new Object();
    private long generation;
    private volatile SourceDataLine line;
    private volatile int queuedMs;

    int queuedMs() { return queuedMs; }
    private static final long STALL_NS = 250_000_000L;
    private byte[] writeScratch = new byte[WRITE_CHUNK_FRAMES * 4];
    private float sampleRate = 44100f;
    private long underruns;
    private long droppedChunks;
    private volatile String modeTag = "off";

    public SoundfieldPipeline(SoundfieldConfig config, ParameterBank bank) {
        this.config = config != null ? config : SoundfieldConfig.defaults();
        this.bank = bank != null ? bank : new ParameterBank();
        this.mixer = new SoundfieldRenderer(this.config, this.bank);
    }

    public PipelineClock clock() {
        return clock;
    }

    public ParameterBank bank() {
        return bank;
    }

    public boolean isSessionOpen() {
        return sessionOpen.get();
    }

    public String mode() {
        return modeTag;
    }

    public long underrunCount() {
        return underruns;
    }

    public long droppedChunkCount() {
        return droppedChunks;
    }

    /** Keep the first venue's native rate when the device supports it. */
    public static float chooseOutputRate(float preferred) {
        float safe = Float.isFinite(preferred) && preferred > 0 ? preferred : 44100f;
        for (float candidate : new float[] {safe, 48000f, 44100f}) {
            AudioFormat format = new AudioFormat(AudioFormat.Encoding.PCM_SIGNED,
                    candidate, 16, 2, 4, candidate, false);
            try {
                if (AudioSystem.isLineSupported(new DataLine.Info(SourceDataLine.class, format))) {
                    return candidate;
                }
            } catch (Throwable ignored) {
            }
        }
        return safe;
    }

    public synchronized void begin(float sampleRate, int channels) {
        long ticket = detach();
        this.sampleRate = sampleRate > 0 ? sampleRate : 44100f;
        SourceDataLine candidate = null;
        try {
            mixer.open(this.sampleRate, Math.max(1, channels), true, true);
            candidate = openLine(this.sampleRate);
            if (candidate == null) return;
            mixer.clearWetReverbState();
            synchronized (lifecycle) {
                if (generation != ticket) return;
                clock.reset(this.sampleRate);
                line = candidate;
                candidate = null;
                modeTag = "fdn-javasound";
                clock.start();
                sessionOpen.set(true);
            }
            LOGGER.info("[SoundfieldPipeline] ON fdn-javasound sr={}", this.sampleRate);
        } catch (Exception e) {
            LOGGER.error("[SoundfieldPipeline] begin failed ({})", e.getClass().getSimpleName());
        } finally {
            if (candidate != null) closeLater(candidate);
            if (!sessionOpen.get()) mixer.close();
        }
    }

    /**
     * 停止会话。线程安全且<strong>不阻塞调用方</strong>：
     * 先同步置 {@code sessionOpen=false}（音频线程下一块即停）并摘掉当前设备，
     * 设备/混音器关闭提交到独立 daemon 线程，避免渲染线程在
     * {@code SourceDataLine.write()} 与 {@code close()} 竞争时被无限期卡死
     * （历史炸档：退出清理时渲染线程等 pipeline 监视器，音频线程持锁卡在 write）。
     * 每次调用只关闭「提交时刻」的设备引用；若期间新会话已打开（begin），
     * 混音器由新会话自行初始化，不再重置。
     */
    public void end() {
        detach();
    }

    private long detach() {
        SourceDataLine doomed;
        long ticket;
        synchronized (lifecycle) {
            ticket = ++generation;
            sessionOpen.set(false);
            clock.stop();
            modeTag = "off";
            doomed = line;
            line = null;
            queuedMs = 0;
        }
        if (doomed != null) {
            Thread.ofPlatform().daemon().name("SoundfieldClose").start(() -> {
                closeLine(doomed);
                synchronized (this) {
                    synchronized (lifecycle) {
                        if (generation != ticket || sessionOpen.get()) return;
                    }
                    // begin also holds this monitor, so the checked generation cannot reopen here.
                    mixer.close();
                }
            });
        }
        return ticket;
    }

    private void closeLater(SourceDataLine device) {
        Thread.ofPlatform().daemon().name("SoundfieldClose").start(() -> closeLine(device));
    }

    // Called while holding the write monitor. A stale writer never detaches
    // another device. The output worker will re-probe the default mixer.
    private void outputLost(SourceDataLine failed) {
        if (!sessionOpen.get() || line!=failed) return;
        underruns++;
        droppedChunks++;
        detach();
    }

    public synchronized void flushPlayback() {
        // 暂停/切歌：湿声状态 + 设备队列一起清，避免「下一首开头还是上一首尾巴」
        try {
            mixer.clearWetReverbState();
        } catch (Throwable ignored) {
        }
        SourceDataLine current = line;
        if (current == null) {
            return;
        }
        try {
            if (current.isOpen()) {
                current.stop();
                current.flush();
                if (current == line && sessionOpen.get()) current.start();
            }
        } catch (Throwable t) {
            LOGGER.error("[SoundfieldPipeline] flush: " + t.getClass().getSimpleName());
        }
    }

    public synchronized void process(byte[] pcm, int frames, ListenerState listener) {
        if (pcm == null) {
            return;
        }
        processBuses(List.of(new SoundfieldRenderer.PcmBus(pcm, null)), frames, listener);
    }

    public synchronized void processBuses(
            List<SoundfieldRenderer.PcmBus> buses, int frames, ListenerState listener) {
        if (!sessionOpen.get() || buses == null || buses.isEmpty() || frames <= 0 || clock.isPaused()) {
            return;
        }
        SourceDataLine out = line;
        if (out == null || !out.isOpen()) {
            outputLost(out);
            return;
        }
        // Device buffer is 200 ms for stability, but do not render 200 ms ahead of producers.
        int targetQueuedBytes = Math.min(out.getBufferSize() / 2,
                Math.round(sampleRate * TARGET_QUEUED_SEC) * 4);
        long waitStart = System.nanoTime();
        try {
            while (sessionOpen.get() && line == out && out.isOpen()
                    && out.getBufferSize() - out.available() > targetQueuedBytes) {
                if (System.nanoTime() - waitStart >= STALL_NS) { outputLost(out); return; }
                Thread.sleep(1L);
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return;
        }
        if (!sessionOpen.get() || line != out) return;
        mixer.processBuses(buses, frames, listener);
        int n = mixer.lastProcessFrames();
        if (n <= 0) {
            return;
        }
        float[] l = mixer.dryL();
        float[] r = mixer.dryR();
        int offset = 0;
        while (offset < n) {
            int chunk = Math.min(WRITE_CHUNK_FRAMES, n - offset);
            int bytes = chunk * 4;
            if (writeScratch.length < bytes) {
                writeScratch = new byte[bytes];
            }
            int bi = 0;
            for (int i = 0; i < chunk; i++) {
                short sl = s16(l[offset + i]);
                short sr = s16(r[offset + i]);
                writeScratch[bi++] = (byte) (sl & 0xff);
                writeScratch[bi++] = (byte) ((sl >> 8) & 0xff);
                writeScratch[bi++] = (byte) (sr & 0xff);
                writeScratch[bi++] = (byte) ((sr >> 8) & 0xff);
            }
            try {
                int written = 0;
                long lastProgress = System.nanoTime();
                while (written < bytes) {
                    if (!sessionOpen.get() || line != out) return;
                    if (!out.isOpen()) { outputLost(out); return; }
                    int w = out.write(writeScratch, written, bytes - written);
                    if (!sessionOpen.get() || line != out) return;
                    if (w < 0 || w > bytes-written || (w & 3)!=0 ||
                            (w == 0 && System.nanoTime() - lastProgress >= STALL_NS)) {
                        outputLost(out);
                        return;
                    }
                    if (w == 0) {
                        try {
                            Thread.sleep(1L);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                            return;
                        }
                        continue;
                    }
                    com.example.stagelink.SpeakerEcho.reference(writeScratch,written,w,sampleRate);
                    lastProgress = System.nanoTime();
                    written += w;
                }
            } catch (Throwable t) {
                outputLost(out);
                LOGGER.warn("[SoundfieldPipeline] Output disconnected ({})",t.getClass().getSimpleName());
                return;
            }
            offset += chunk;
        }
        // Sample only on the output worker, never block the render thread on a closing device.
        int queued;
        try {
            queued = Math.max(0, Math.round((out.getBufferSize() - out.available()) * 250f / sampleRate));
        } catch (RuntimeException ignored) { queued = 0; }
        synchronized (lifecycle) {
            if (line==out && sessionOpen.get()) {
                queuedMs=queued;
                clock.advance(n);
            }
        }
    }

    public String debugLine() {
        ParameterBank.Snapshot snapshot = bank.read();
        RoomEstimate room = mixer.debugRoom();
        if (room == null || !room.valid) {
            if (snapshot != null) {
                room = snapshot.room;
            }
        }
        int avail = 0;
        try {
            if (line != null && line.isOpen()) {
                avail = line.available();
            }
        } catch (Throwable ignored) {
        }
        return RoomSemantics.summarize(
                room,
                mixer.debugWet(),
                mixer.debugDiscreteReflectionDepth(),
                mixer.debugOutdoorDry(),
                mode())
                + firstOccludedSummary(snapshot)
                + " underrun=" + underruns
                + " drop=" + droppedChunks
                + " lineAvail=" + avail;
    }

    static String firstOccludedSummary(ParameterBank.Snapshot snapshot) {
        if (snapshot == null || snapshot.radiators == null) {
            return "";
        }
        for (ParameterBank.RadiatorParams p : snapshot.radiators) {
            if (p == null || !p.occluded) {
                continue;
            }
            String family = p.wallFamily != null ? p.wallFamily.id() : "neutral";
            return String.format(
                    " occ=%.2f/%s/%.2f/%.2f/%.0fHz",
                    p.wallThickness,
                    family,
                    p.wallLowGain,
                    p.wallMidGain,
                    p.occlusionCutoffHz);
        }
        return "";
    }

    private SourceDataLine openLine(float sr) {
        SourceDataLine device = null;
        try {
            AudioFormat format = new AudioFormat(
                    AudioFormat.Encoding.PCM_SIGNED, sr, 16, 2, 4, sr, false);
            int bufferBytes = Math.max(8192, Math.round(sr * LINE_BUFFER_SEC) * 4);
            DataLine.Info info = new DataLine.Info(SourceDataLine.class, format, bufferBytes);
            if (!AudioSystem.isLineSupported(info)) {
                info = new DataLine.Info(SourceDataLine.class, format);
                if (!AudioSystem.isLineSupported(info)) {
                    return null;
                }
            }
            device = (SourceDataLine) AudioSystem.getLine(info);
            try {
                device.open(format, bufferBytes);
            } catch (Exception e) {
                device.open(format);
            }
            device.start();
            writeScratch = new byte[Math.max(WRITE_CHUNK_FRAMES * 4, 4096)];
            return device;
        } catch (Throwable t) {
            LOGGER.error("[SoundfieldPipeline] openLine: " + t.getClass().getSimpleName());
            if (device != null) closeLater(device);
            return null;
        }
    }

    private void closeLine(SourceDataLine l) {
        if (l == null) {
            return;
        }
        try {
            l.stop();
        } catch (Throwable ignored) {
        }
        try {
            l.flush();
        } catch (Throwable ignored) {
        }
        try {
            l.close();
        } catch (Throwable ignored) {
        }
    }

    private static short s16(float f) {
        if (!Float.isFinite(f)) {
            return 0;
        }
        float c = Math.max(-1f, Math.min(1f, f));
        return (short) Math.round(c * 32767f);
    }
}
