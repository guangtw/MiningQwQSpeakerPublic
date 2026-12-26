package com.example.audio;

import com.example.util.MediaDiagnostics;
import de.keksuccino.rinku.Rinku;
import de.keksuccino.rinku.RinkuBrowser;
import de.keksuccino.rinku.RinkuClient;
import com.example.MiningQwQMod;
import com.example.client.StageBrowserHub;
import net.minecraft.client.MinecraftClient;
import org.cef.browser.CefBrowser;
import org.cef.handler.CefAudioHandler;
import org.cef.misc.CefAudioParameters;
import org.cef.misc.CefChannelLayout;
import org.cef.misc.DataPointer;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 舞台 CEF 音频<strong>只负责捕获</strong>，不自己开 SourceDataLine。
 * <p>
 * 播放走 {@link ClientConcertAudioManager} / {@link ConcertPlaybackSession}，
 * 与网易云音乐同一套多音箱后级与空间刷新，听感一致。
 * <p>
 * Ring 有<strong>目标水位</strong>：只保留短延迟所需样本，超出部分丢弃最旧数据，
 * 避免网页画面相对音箱越拖越远。听感（EQ/分频/空间）不变，只减缓冲滞后。
 */
public final class StageCefAudioBridge implements CefAudioHandler {

    private static final StageCefAudioBridge INSTANCE = new StageCefAudioBridge();

    /** 交错立体声 float，约 1.5s @48k（硬上限；正常由目标水位裁剪） */
    private static final int RING_FLOATS = 48000 * 2 * 3 / 2;
    /**
     * Ring 目标积压：过低易 underrun，过高则画面需更大延迟。
     * 约 64ms @ 任意采样率。
     */
    private static final int TARGET_RING_LATENCY_MS = 64;
    /** 超过此水位立即丢弃最旧样本（防突发堆积） */
    private static final int MAX_RING_LATENCY_MS = 110;
    /**
     * SourceDataLine 目标缓冲（与 ConcertPlaybackSession LIVE 一致）+ 管线余量。
     * 仅用于巨幕画面延迟估计，不改变 DSP。
     */
    public static final int ESTIMATED_LINE_AND_PIPELINE_MS = 70;
    private static final long USER_GESTURE_WINDOW_MS = 3_000L;

    private final AtomicBoolean registered = new AtomicBoolean(false);
    private final AtomicBoolean streamLive = new AtomicBoolean(false);
    private final AtomicInteger streamChannels = new AtomicInteger(2);
    private final AtomicInteger streamSampleRate = new AtomicInteger(48000);
    private final AtomicReference<CefBrowser> captureBrowser = new AtomicReference<>();
    private final AtomicInteger smoothedPresentationDelayMs = new AtomicInteger(0);
    private final StageWebGestureGate gestureGate =
            new StageWebGestureGate(System::currentTimeMillis, USER_GESTURE_WINDOW_MS);

    private final float[] ring = new float[RING_FLOATS];
    private final Object ringLock = new Object();
    private int ringWrite;
    private int ringRead;
    private int ringCount;

    private volatile boolean enabled = true;

    private StageCefAudioBridge() {
    }

    public static StageCefAudioBridge get() {
        return INSTANCE;
    }

    public void tryRegister() {
        if (!enabled || registered.get()) {
            return;
        }
        try {
            if (!Rinku.isInitialized()) {
                return;
            }
            RinkuClient client = Rinku.getClient();
            if (client == null) {
                return;
            }
            client.addAudioHandler(this);
            registered.set(true);
            MiningQwQMod.LOGGER.info("[StageCefAudio] capture registered → ConcertPlaybackSession fan-out");
        } catch (Throwable t) {
            MiningQwQMod.LOGGER.warn("[StageCefAudio] register failed: {}", MediaDiagnostics.failure(t));
        }
    }

    public void setEnabled(boolean on) {
        this.enabled = on;
        if (!on) {
            streamLive.set(false);
            gestureGate.clear();
            clearRing();
            ClientConcertAudioManager.getInstance().stopStageWebAudio();
        }
    }

    public boolean isStreamLive() {
        return streamLive.get();
    }

    /**
     * 服务端下发的联机播放指令视为授权：对端没有点过页面，但仍应听到电影声音。
     */
    private net.minecraft.util.math.BlockPos venue;
    private boolean externalTrack;
    public void route(net.minecraft.util.math.BlockPos owner, boolean independent) {
        if (java.util.Objects.equals(venue,owner) && externalTrack==independent) return;
        venue=owner;
        externalTrack=independent;
        gestureGate.clear();
        clearRing();
        ClientConcertAudioManager.getInstance().stopStageWebAudio();
    }

    public void authorizeServerDirectedPlayback() {
        gestureGate.recordGesture();
        if (streamLive.get() && !ClientConcertAudioManager.getInstance().isStageWebAudioActive()) {
            startStageAudioIfAuthorized();
        }
    }

    /** 真实舞台网页输入；自动播放、页面加载和鼠标移动不调用。 */
    public void recordUserGesture() {
        gestureGate.recordGesture();
        if (!enabled || !streamLive.get()
                || ClientConcertAudioManager.getInstance().isStageWebAudioActive()) {
            return;
        }
        // 丢掉用户操作前的自动播放/广告短积压，只从这次操作后的 PCM 开始。
        clearRing();
        startStageAudioIfAuthorized();
    }

    public int getSampleRate() {
        return Math.max(8000, streamSampleRate.get());
    }

    public int getChannels() {
        return 2; // 下混为立体声后交给会话
    }

    /**
     * Ring 当前积压（毫秒）。仅音频缓冲，不含声卡 line。
     */
    public int getRingBufferedMs() {
        int sr = getSampleRate();
        synchronized (ringLock) {
            int frames = ringCount / 2;
            return (int) Math.min(Integer.MAX_VALUE, frames * 1000L / Math.max(1, sr));
        }
    }

    /**
     * 估计「CEF 捕获 → 音箱出声」的端到端延迟（毫秒），供巨幕画面延迟对齐。
     * 控制台远程操控应使用实时贴图，不要用此值推迟交互画面。
     */
    public int getEstimatedPresentationDelayMs() {
        if (!streamLive.get()) {
            smoothedPresentationDelayMs.set(0);
            return 0;
        }
        int raw = getRingBufferedMs() + ESTIMATED_LINE_AND_PIPELINE_MS;
        // 夹在合理区间：过小没意义，过大伤观感
        raw = Math.max(40, Math.min(220, raw));
        int prev = smoothedPresentationDelayMs.get();
        int next = prev <= 0 ? raw : (prev * 3 + raw) / 4;
        smoothedPresentationDelayMs.set(next);
        return next;
    }

    /** 客户端 tick：保证 handler 已注册 */
    public void clientTick() {
        if (!enabled) {
            return;
        }
        tryRegister();
        if (streamLive.get()) {
            // 维持平滑延迟估计（即使本 tick 无 packet）
            getEstimatedPresentationDelayMs();
        } else {
            smoothedPresentationDelayMs.set(0);
        }
    }

    public void stopAll() {
        venue=null;
        externalTrack=false;
        captureBrowser.set(null);
        streamLive.set(false);
        gestureGate.clear();
        clearRing();
        smoothedPresentationDelayMs.set(0);
        ClientConcertAudioManager.getInstance().stopStageWebAudio();
    }

    /**
     * 供 ConcertPlaybackSession 拉取：写出 16-bit LE 交错立体声。
     *
     * @return 实际帧数（每帧 4 字节）
     */
    public int readStereoPcm16(byte[] out, int maxFrames) {
        if (out == null || maxFrames <= 0) {
            return 0;
        }
        int outCapFrames = out.length / 4;
        int framesWanted = Math.min(maxFrames, outCapFrames);
        if (framesWanted <= 0) {
            return 0;
        }

        synchronized (ringLock) {
            int availableFrames = ringCount / 2;
            int frames = Math.min(framesWanted, availableFrames);
            for (int i = 0; i < frames; i++) {
                float l = ring[ringRead];
                ringRead = (ringRead + 1) % RING_FLOATS;
                ringCount--;
                float r = ring[ringRead];
                ringRead = (ringRead + 1) % RING_FLOATS;
                ringCount--;
                writePcm16(out, i * 4, l);
                writePcm16(out, i * 4 + 2, r);
            }
            return frames;
        }
    }

    private static void writePcm16(byte[] out, int offset, float f) {
        if (f > 1f) {
            f = 1f;
        } else if (f < -1f) {
            f = -1f;
        }
        int s = (int) (f * 32767.0f);
        out[offset] = (byte) (s & 0xff);
        out[offset + 1] = (byte) ((s >> 8) & 0xff);
    }

    private void clearRing() {
        synchronized (ringLock) {
            ringWrite = ringRead = ringCount = 0;
        }
    }

    // ─── CefAudioHandler ───────────────────────────────────────────

    @Override
    public boolean getAudioParameters(CefBrowser browser, CefAudioParameters params) {
        if (!enabled || browser == null) {
            return false;
        }
        RinkuBrowser stage = StageBrowserHub.peek();
        if (stage == null || browser != stage) {
            return false;
        }
        captureBrowser.set(browser);
        if (params != null) {
            streamSampleRate.set(params.sampleRate > 0 ? params.sampleRate : 48000);
            streamChannels.set(channelCount(params.channelLayout));
        }
        return true;
    }

    @Override
    public void onAudioStreamStarted(CefBrowser browser, CefAudioParameters params, int channels) {
        if (!enabled) {
            return;
        }
        RinkuBrowser stage = StageBrowserHub.peek();
        if (stage == null || browser != stage) {
            return;
        }
        captureBrowser.set(browser);
        if (params != null && params.sampleRate > 0) {
            streamSampleRate.set(params.sampleRate);
        }
        if (channels > 0) {
            streamChannels.set(channels);
        } else if (params != null) {
            streamChannels.set(channelCount(params.channelLayout));
        }
        clearRing();
        streamLive.set(true);
        MiningQwQMod.LOGGER.info("[StageCefAudio] stream started {}Hz ch{}",
                streamSampleRate.get(), streamChannels.get());
        if (gestureGate.canStartStageAudio()) {
            startStageAudioIfAuthorized();
        } else {
            MiningQwQMod.LOGGER.debug("[StageCefAudio] autoplay captured without user gesture; output suppressed");
        }
    }

    private void startStageAudioIfAuthorized() {
        MinecraftClient client = MinecraftClient.getInstance();
        if (client == null || !gestureGate.consumeForStageStart()) {
            return;
        }
        client.execute(() -> {
            if (!enabled || !streamLive.get()) {
                return;
            }
            try {
                if (!externalTrack) ClientConcertAudioManager.getInstance().startStageWebAudio(streamSampleRate.get(), venue);
            } catch (Throwable t) {
                MiningQwQMod.LOGGER.warn("[StageCefAudio] start concert session failed: {}", MediaDiagnostics.failure(t));
            }
        });
    }

    @Override
    public void onAudioStreamPacket(CefBrowser browser, DataPointer data, int frames, long pts) {
        if (!enabled || !streamLive.get() || frames <= 0 || data == null) {
            return;
        }
        RinkuBrowser stage = StageBrowserHub.peek();
        if (stage == null || browser != stage) {
            return;
        }
        int ch = Math.max(1, streamChannels.get());
        try {
            pushPlanarFloats(data, frames, ch);
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void onAudioStreamStopped(CefBrowser browser) {
        RinkuBrowser stage = StageBrowserHub.peek();
        if (stage == null || browser != stage || !captureBrowser.compareAndSet(browser, null)) {
            return;
        }
        streamLive.set(false);
        clearRing();
        try {
            ClientConcertAudioManager.getInstance().stopStageWebAudio();
        } catch (Throwable ignored) {
        }
        MiningQwQMod.LOGGER.info("[StageCefAudio] stream stopped");
    }

    @Override
    public void onAudioStreamError(CefBrowser browser, String message) {
        if (browser == null || browser != StageBrowserHub.peek() || !captureBrowser.compareAndSet(browser, null)) return;
        MiningQwQMod.LOGGER.warn("[StageCefAudio] stream error");
        streamLive.set(false);
        clearRing();
        try {
            ClientConcertAudioManager.getInstance().stopStageWebAudio();
        } catch (Throwable ignored) {
        }
    }

    private void pushPlanarFloats(DataPointer data, int frames, int channels) {
        DataPointer table = data.forCapacity(Math.max(8, channels * 8));
        DataPointer[] channelPtrs = new DataPointer[channels];
        for (int c = 0; c < channels; c++) {
            channelPtrs[c] = table.getData(c).withAlignment(2).forCapacity(frames * 4);
        }

        synchronized (ringLock) {
            for (int i = 0; i < frames; i++) {
                float l;
                float r;
                if (channels == 1) {
                    l = r = channelPtrs[0].getFloat(i);
                } else {
                    l = channelPtrs[0].getFloat(i);
                    r = channelPtrs[1].getFloat(i);
                    for (int c = 2; c < channels; c++) {
                        float s = channelPtrs[c].getFloat(i) * 0.35f;
                        l += s;
                        r += s;
                    }
                }
                l = clampF(l, -1.2f, 1.2f);
                r = clampF(r, -1.2f, 1.2f);
                writeRingSample(l);
                writeRingSample(r);
            }
            trimRingLocked();
        }
    }

    private void writeRingSample(float s) {
        if (ringCount >= RING_FLOATS) {
            ringRead = (ringRead + 1) % RING_FLOATS;
            ringCount--;
        }
        ring[ringWrite] = s;
        ringWrite = (ringWrite + 1) % RING_FLOATS;
        ringCount++;
    }

    /**
     * 丢弃超过 MAX 水位的最旧样本。不改变 PCM 内容/DSP，只限制延迟。
     * 调用方须已持有 {@link #ringLock}。
     */
    private void trimRingLocked() {
        int sr = Math.max(8000, streamSampleRate.get());
        int maxFloats = (int) ((long) sr * 2L * MAX_RING_LATENCY_MS / 1000L);
        maxFloats = Math.max(512, Math.min(RING_FLOATS - 4, maxFloats));
        // 对齐到立体声帧（2 floats）
        maxFloats -= maxFloats % 2;
        while (ringCount > maxFloats) {
            ringRead = (ringRead + 1) % RING_FLOATS;
            ringCount--;
        }
        // 软目标：略高于目标水位时小步追赶，避免每包都剧烈抖动
        int targetFloats = (int) ((long) sr * 2L * TARGET_RING_LATENCY_MS / 1000L);
        targetFloats -= targetFloats % 2;
        if (ringCount > targetFloats + (sr * 2 / 50)) { // 目标 + ~20ms 才裁
            int excess = ringCount - targetFloats;
            excess -= excess % 2;
            // 每次最多丢 10ms，平滑收水
            int step = Math.min(excess, (sr * 2) / 100);
            step -= step % 2;
            for (int i = 0; i < step; i++) {
                ringRead = (ringRead + 1) % RING_FLOATS;
                ringCount--;
            }
        }
    }

    private static float clampF(float v, float lo, float hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    private static int channelCount(CefChannelLayout layout) {
        if (layout == null) {
            return 2;
        }
        return switch (layout) {
            case CEF_CHANNEL_LAYOUT_MONO -> 1;
            case CEF_CHANNEL_LAYOUT_STEREO, CEF_CHANNEL_LAYOUT_STEREO_DOWNMIX -> 2;
            case CEF_CHANNEL_LAYOUT_2_1, CEF_CHANNEL_LAYOUT_2POINT1, CEF_CHANNEL_LAYOUT_2_2 -> 3;
            case CEF_CHANNEL_LAYOUT_SURROUND, CEF_CHANNEL_LAYOUT_3_1 -> 4;
            case CEF_CHANNEL_LAYOUT_QUAD, CEF_CHANNEL_LAYOUT_4_0, CEF_CHANNEL_LAYOUT_4_1,
                    CEF_CHANNEL_LAYOUT_4_1_QUAD_SIDE -> 4;
            case CEF_CHANNEL_LAYOUT_5_0, CEF_CHANNEL_LAYOUT_5_0_BACK -> 5;
            case CEF_CHANNEL_LAYOUT_5_1, CEF_CHANNEL_LAYOUT_5_1_BACK, CEF_CHANNEL_LAYOUT_5_1_4_DOWNMIX -> 6;
            case CEF_CHANNEL_LAYOUT_6_0, CEF_CHANNEL_LAYOUT_6_0_FRONT, CEF_CHANNEL_LAYOUT_6_1,
                    CEF_CHANNEL_LAYOUT_6_1_BACK, CEF_CHANNEL_LAYOUT_6_1_FRONT, CEF_CHANNEL_LAYOUT_HEXAGONAL -> 6;
            case CEF_CHANNEL_LAYOUT_7_0, CEF_CHANNEL_LAYOUT_7_0_FRONT, CEF_CHANNEL_LAYOUT_7_1,
                    CEF_CHANNEL_LAYOUT_7_1_WIDE, CEF_CHANNEL_LAYOUT_7_1_WIDE_BACK, CEF_CHANNEL_LAYOUT_OCTAGONAL -> 8;
            default -> 2;
        };
    }
}
