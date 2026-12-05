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
    private volatile SourceDataLine line;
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
        end();
        this.sampleRate = sampleRate > 0 ? sampleRate : 44100f;
        clock.reset(this.sampleRate);
        try {
            // softwareReverb=true：FDN/early/slap 混入 dry
            mixer.open(this.sampleRate, Math.max(1, channels), true, true);
            // open 已清湿声；再清一次设备缓冲，防止硬件队列里还有上一曲
            if (!openLine(this.sampleRate)) {
                mixer.close();
                sessionOpen.set(false);
                modeTag = "off";
                LOGGER.error("[SoundfieldPipeline] JavaSound open FAILED");
                return;
            }
            mixer.clearWetReverbState();
            sessionOpen.set(true);
            modeTag = "fdn-javasound";
            clock.start();
            LOGGER.info("[SoundfieldPipeline] ON fdn-javasound sr=" + this.sampleRate
                    + " bufMs=" + Math.round(LINE_BUFFER_SEC * 1000));
        } catch (Throwable t) {
            sessionOpen.set(false);
            modeTag = "off";
            LOGGER.error("[SoundfieldPipeline] begin: " + t.getMessage());
            closeLine(line);
            line = null;
            try {
                mixer.close();
            } catch (Throwable ignored) {
            }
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
        boolean was = sessionOpen.getAndSet(false);
        clock.stop();
        modeTag = "off";
        SourceDataLine doomed = line;
        line = null;
        if (doomed != null) {
            Thread closer = new Thread(() -> closeAsync(doomed), "SoundfieldClose");
            closer.setDaemon(true);
            closer.start();
        }
        if (was) {
            LOGGER.info("[SoundfieldPipeline] session closed (fdn-javasound)");
        }
    }

    private void closeAsync(SourceDataLine doomed) {
        closeLine(doomed);
        if (!sessionOpen.get()) {
            try {
                mixer.clearWetReverbState();
            } catch (Throwable ignored) {
            }
            try {
                mixer.close();
            } catch (Throwable ignored) {
            }
        }
    }

    public synchronized void flushPlayback() {
        // 暂停/切歌：湿声状态 + 设备队列一起清，避免「下一首开头还是上一首尾巴」
        try {
            mixer.clearWetReverbState();
        } catch (Throwable ignored) {
        }
        if (line == null) {
            return;
        }
        try {
            if (line.isOpen()) {
                line.stop();
                line.flush();
                line.start();
            }
        } catch (Throwable t) {
            LOGGER.error("[SoundfieldPipeline] flush: " + t.getMessage());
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
            underruns++;
            return;
        }
        // Device buffer is 200 ms for stability, but do not render 200 ms ahead of producers.
        int targetQueuedBytes = Math.min(out.getBufferSize() / 2,
                Math.round(sampleRate * TARGET_QUEUED_SEC) * 4);
        try {
            while (sessionOpen.get() && line == out && out.isOpen()
                    && out.getBufferSize() - out.available() > targetQueuedBytes) {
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
                while (written < bytes) {
                    int w = out.write(writeScratch, written, bytes - written);
                    if (w < 0) {
                        underruns++;
                        break;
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
                    written += w;
                }
            } catch (Throwable t) {
                underruns++;
                droppedChunks++;
                LOGGER.error("[SoundfieldPipeline] write: " + t.getMessage());
                break;
            }
            offset += chunk;
        }
        clock.advance(n);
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

    private boolean openLine(float sr) {
        try {
            AudioFormat format = new AudioFormat(
                    AudioFormat.Encoding.PCM_SIGNED, sr, 16, 2, 4, sr, false);
            int bufferBytes = Math.max(8192, Math.round(sr * LINE_BUFFER_SEC) * 4);
            DataLine.Info info = new DataLine.Info(SourceDataLine.class, format, bufferBytes);
            if (!AudioSystem.isLineSupported(info)) {
                info = new DataLine.Info(SourceDataLine.class, format);
                if (!AudioSystem.isLineSupported(info)) {
                    return false;
                }
            }
            line = (SourceDataLine) AudioSystem.getLine(info);
            try {
                line.open(format, bufferBytes);
            } catch (Exception e) {
                line.open(format);
            }
            line.start();
            writeScratch = new byte[Math.max(WRITE_CHUNK_FRAMES * 4, 4096)];
            return true;
        } catch (Throwable t) {
            LOGGER.error("[SoundfieldPipeline] openLine: " + t.getMessage());
            closeLine(line);
            line = null;
            return false;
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
