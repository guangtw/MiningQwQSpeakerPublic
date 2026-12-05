package com.example.client.render;

import de.keksuccino.rinku.RinkuBrowser;
import com.example.MiningQwQMod;
import com.example.audio.StageCefAudioBridge;
import com.example.client.StageBrowserHub;
import com.mojang.blaze3d.systems.RenderSystem;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL43;

/**
 * 巨幕<strong>显示侧</strong>延迟：把 CEF 实时贴图拷贝进环形 GPU 缓冲，
 * 世界巨幕采样「当前时间 − 音频通路延迟」的历史帧，对齐音箱出声。
 * <p>
 * 控制台 {@code StagePreviewScreen} 必须继续用<strong>实时贴图</strong>，
 * 操作手感不能被音画补偿拖慢。CEF 内部时钟与键鼠也不被改动。
 */
public final class StagePresentationDelay {

    private static final StagePresentationDelay INSTANCE = new StagePresentationDelay();

    /** ~250ms @60fps 余量 */
    private static final int SLOT_COUNT = 18;
    private static final long MIN_CAPTURE_INTERVAL_NS = 8_000_000L; // ~8ms
    private static final int MIN_USEFUL_DELAY_MS = 35;
    private static final int MAX_DELAY_MS = 220;

    private final int[] slotTex = new int[SLOT_COUNT];
    private final long[] slotAtNs = new long[SLOT_COUNT];
    private int writeIndex;
    private int filled;
    private int texW;
    private int texH;
    private long lastCaptureNs;
    private long lastErrorLogMs;
    private boolean copyImageAvailable = true;
    private int fboRead;
    private int fboDraw;
    private boolean fboReady;

    private StagePresentationDelay() {
    }

    public static StagePresentationDelay get() {
        return INSTANCE;
    }

    /**
     * 渲染线程：每帧最多捕获一次实时 CEF 贴图（仅舞台音频在播时）。
     */
    public void captureFromStageBrowserIfNeeded() {
        if (!RenderSystem.isOnRenderThread()) {
            return;
        }
        StageCefAudioBridge bridge = StageCefAudioBridge.get();
        if (!bridge.isStreamLive()) {
            return;
        }
        int delayMs = bridge.getEstimatedPresentationDelayMs();
        if (delayMs < MIN_USEFUL_DELAY_MS) {
            return;
        }

        RinkuBrowser browser = StageBrowserHub.peek();
        if (browser == null || browser.getRenderer() == null) {
            return;
        }
        int liveTex;
        try {
            liveTex = browser.getRenderer().getTextureID();
        } catch (Throwable t) {
            return;
        }
        if (liveTex <= 0) {
            return;
        }

        int w = Math.max(1, StageBrowserHub.getPixelWidth());
        int h = Math.max(1, StageBrowserHub.getPixelHeight());
        long now = System.nanoTime();
        if (now - lastCaptureNs < MIN_CAPTURE_INTERVAL_NS) {
            return;
        }
        lastCaptureNs = now;

        try {
            ensureSlots(w, h);
            int dst = slotTex[writeIndex];
            if (dst <= 0) {
                return;
            }
            if (!copyTexture(liveTex, dst, w, h)) {
                return;
            }
            slotAtNs[writeIndex] = now;
            writeIndex = (writeIndex + 1) % SLOT_COUNT;
            if (filled < SLOT_COUNT) {
                filled++;
            }
        } catch (Throwable t) {
            logError("capture", t);
        }
    }

    /**
     * 巨幕 BER：取延迟后的纹理 ID；条件不满足时退回 liveTex。
     * 控制台远程操控<strong>禁止</strong>调用此方法（应直接用 live）。
     */
    public int resolveWorldDisplayTexture(int liveTex) {
        if (liveTex <= 0) {
            return liveTex;
        }
        if (!StageCefAudioBridge.get().isStreamLive() || filled <= 0) {
            return liveTex;
        }
        int delayMs = StageCefAudioBridge.get().getEstimatedPresentationDelayMs();
        if (delayMs < MIN_USEFUL_DELAY_MS) {
            return liveTex;
        }
        delayMs = Math.min(MAX_DELAY_MS, delayMs);
        long targetNs = System.nanoTime() - delayMs * 1_000_000L;

        int best = -1;
        long bestDelta = Long.MAX_VALUE;
        int bestNotAfter = -1;
        long bestNotAfterAt = Long.MIN_VALUE;
        for (int i = 0; i < filled; i++) {
            int idx = (writeIndex - 1 - i + SLOT_COUNT * 2) % SLOT_COUNT;
            long at = slotAtNs[idx];
            if (at <= 0L || slotTex[idx] <= 0) {
                continue;
            }
            long delta = Math.abs(at - targetNs);
            if (delta < bestDelta) {
                bestDelta = delta;
                best = idx;
            }
            if (at <= targetNs && at >= bestNotAfterAt) {
                bestNotAfterAt = at;
                bestNotAfter = idx;
            }
        }
        int pick = bestNotAfter >= 0 ? bestNotAfter : best;
        if (pick < 0) {
            return liveTex;
        }
        return slotTex[pick];
    }

    /** 断线 / 停播时释放 GPU 资源 */
    public void release() {
        if (!RenderSystem.isOnRenderThread()) {
            RenderSystem.recordRenderCall(this::releaseOnRenderThread);
            return;
        }
        releaseOnRenderThread();
    }

    private void releaseOnRenderThread() {
        for (int i = 0; i < SLOT_COUNT; i++) {
            if (slotTex[i] > 0) {
                try {
                    GL11.glDeleteTextures(slotTex[i]);
                } catch (Throwable ignored) {
                }
                slotTex[i] = 0;
                slotAtNs[i] = 0L;
            }
        }
        writeIndex = 0;
        filled = 0;
        texW = texH = 0;
        if (fboRead > 0 || fboDraw > 0) {
            try {
                if (fboRead > 0) {
                    GL30.glDeleteFramebuffers(fboRead);
                }
                if (fboDraw > 0) {
                    GL30.glDeleteFramebuffers(fboDraw);
                }
            } catch (Throwable ignored) {
            }
            fboRead = fboDraw = 0;
            fboReady = false;
        }
    }

    private void ensureSlots(int w, int h) {
        if (w == texW && h == texH && slotTex[0] > 0) {
            return;
        }
        for (int i = 0; i < SLOT_COUNT; i++) {
            if (slotTex[i] > 0) {
                try {
                    GL11.glDeleteTextures(slotTex[i]);
                } catch (Throwable ignored) {
                }
                slotTex[i] = 0;
            }
            int id = GL11.glGenTextures();
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, id);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
            GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA8, w, h, 0,
                    GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, 0L);
            slotTex[i] = id;
            slotAtNs[i] = 0L;
        }
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, 0);
        texW = w;
        texH = h;
        writeIndex = 0;
        filled = 0;
    }

    private boolean copyTexture(int src, int dst, int w, int h) {
        if (copyImageAvailable) {
            try {
                GL43.glCopyImageSubData(
                        src, GL11.GL_TEXTURE_2D, 0, 0, 0, 0,
                        dst, GL11.GL_TEXTURE_2D, 0, 0, 0, 0,
                        w, h, 1);
                int err = GL11.glGetError();
                if (err == GL11.GL_NO_ERROR) {
                    return true;
                }
                copyImageAvailable = false;
            } catch (Throwable t) {
                copyImageAvailable = false;
            }
        }
        return copyViaFboBlit(src, dst, w, h);
    }

    private boolean copyViaFboBlit(int src, int dst, int w, int h) {
        try {
            ensureFbos();
            int prevRead = GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING);
            int prevDraw = GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING);

            GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, fboRead);
            GL30.glFramebufferTexture2D(GL30.GL_READ_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0,
                    GL11.GL_TEXTURE_2D, src, 0);
            GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, fboDraw);
            GL30.glFramebufferTexture2D(GL30.GL_DRAW_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0,
                    GL11.GL_TEXTURE_2D, dst, 0);

            int rs = GL30.glCheckFramebufferStatus(GL30.GL_READ_FRAMEBUFFER);
            int ds = GL30.glCheckFramebufferStatus(GL30.GL_DRAW_FRAMEBUFFER);
            if (rs != GL30.GL_FRAMEBUFFER_COMPLETE || ds != GL30.GL_FRAMEBUFFER_COMPLETE) {
                GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, prevRead);
                GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, prevDraw);
                return false;
            }

            GL30.glBlitFramebuffer(0, 0, w, h, 0, 0, w, h,
                    GL11.GL_COLOR_BUFFER_BIT, GL11.GL_NEAREST);

            GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, prevRead);
            GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, prevDraw);
            return true;
        } catch (Throwable t) {
            logError("fbo blit", t);
            return false;
        }
    }

    private void ensureFbos() {
        if (fboReady) {
            return;
        }
        fboRead = GL30.glGenFramebuffers();
        fboDraw = GL30.glGenFramebuffers();
        fboReady = true;
    }

    private void logError(String stage, Throwable t) {
        long now = System.currentTimeMillis();
        if (now - lastErrorLogMs < 5000L) {
            return;
        }
        lastErrorLogMs = now;
        MiningQwQMod.LOGGER.debug("[StagePresentationDelay] {}: {}", stage, t.toString());
    }
}
