package com.example.client.render;

import com.example.util.MediaDiagnostics;
import de.keksuccino.rinku.RinkuBrowser;
import com.example.MiningQwQMod;
import com.example.audio.StageCefAudioBridge;
import com.example.client.StageBrowserHub;
import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.platform.TextureUtil;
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

    private static final int SLOT_COUNT = PresentationHistory.SLOTS;
    private final PresentationHistory history = new PresentationHistory();
    private final int[] slotTex = new int[SLOT_COUNT];
    private int slots = SLOT_COUNT;
    private int source, presented, displayTexture;
    private int texW;
    private int texH;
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
        var projection = com.example.stagelink.StageClient.screening();
        var film = projection == null ? null : projection.beginWorldFrame();
        var bridge = StageCefAudioBridge.get();
        int delayMs = film != null ? projection.historyDelayMs()
                : bridge.isStreamLive() ? bridge.getEstimatedPresentationDelayMs() : 0;
        presented = 0;
        if (delayMs < PresentationHistory.MIN_DELAY_MS) {
            if (texW > 0) releaseOnRenderThread();
            return;
        }
        RinkuBrowser browser = film != null ? film : StageBrowserHub.peek();
        if (browser == null || browser.getRenderer() == null || !browser.getRenderer().isTextureReady()) {
            if (texW > 0) releaseOnRenderThread();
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

        int w = browser.getRenderer().getTextureWidth();
        int h = browser.getRenderer().getTextureHeight();
        if (w <= 0 || h <= 0) return;
        long now = System.nanoTime();
        int fps = film != null ? projection.fps() : 60;
        int capacity = film == null ? SLOT_COUNT : PresentationHistory.capacity(fps);
        if (source != liveTex || slots != capacity || texW != w || texH != h) {
            releaseOnRenderThread();
            source = liveTex;
            slots = capacity;
            texW = w;
            texH = h;
        }
        if (history.due(now)) {
            try {
                int slot = history.slot();
                if (slotTex[slot] == 0) slotTex[slot] = allocateSlot(w, h);
                if (!copyTexture(liveTex, slotTex[slot], w, h)) return;
                history.copied(now, slots, fps);
            } catch (RuntimeException | LinkageError failure) {
                logError("capture", failure);
                return;
            }
        }
        // Resolve the clock once. All tiles in this frame must sample the same texture.
        int selected = history.select(now, delayMs);
        if (selected >= 0) {
            displayTexture = slotTex[selected];
            presented = liveTex;
        }
    }

    /** Operators and unrelated screens continue to use their live texture. */
    public int resolveWorldDisplayTexture(int liveTex) {
        return liveTex > 0 && liveTex == presented ? displayTexture : liveTex;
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
                    GlStateManager._deleteTexture(slotTex[i]);
                } catch (Throwable ignored) {
                }
                slotTex[i] = 0;
            }
        }
        history.clear();
        texW = texH = source = presented = displayTexture = 0;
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

    // One allocation per captured frame. Match RinkuDirectTexture's storage exactly:
    // mixing unsized RGBA and RGBA8 is not copy-compatible on all OpenGL drivers.
    private static int allocateSlot(int w, int h) {
        int previous = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        int id = GL11.glGenTextures();
        try {
            TextureUtil.prepareImage(id, w, h);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
            return id;
        } catch (RuntimeException | Error failure) {
            GlStateManager._deleteTexture(id);
            throw failure;
        } finally {
            GlStateManager._bindTexture(previous);
        }
    }

    private boolean copyTexture(int src, int dst, int w, int h) {
        if (copyImageAvailable) {
            try {
                if (GL11.glGetError() != GL11.GL_NO_ERROR) return copyViaFboBlit(src, dst, w, h);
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

            try {
                GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, fboRead);
                GL30.glFramebufferTexture2D(GL30.GL_READ_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0,
                        GL11.GL_TEXTURE_2D, src, 0);
                GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, fboDraw);
                GL30.glFramebufferTexture2D(GL30.GL_DRAW_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0,
                        GL11.GL_TEXTURE_2D, dst, 0);

                int rs = GL30.glCheckFramebufferStatus(GL30.GL_READ_FRAMEBUFFER);
                int ds = GL30.glCheckFramebufferStatus(GL30.GL_DRAW_FRAMEBUFFER);
                if (rs != GL30.GL_FRAMEBUFFER_COMPLETE || ds != GL30.GL_FRAMEBUFFER_COMPLETE) {
                    return false;
                }

                GL30.glBlitFramebuffer(0, 0, w, h, 0, 0, w, h,
                        GL11.GL_COLOR_BUFFER_BIT, GL11.GL_NEAREST);

                return true;
            } finally {
                GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, prevRead);
                GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, prevDraw);
            }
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
        MiningQwQMod.LOGGER.debug("[StagePresentationDelay] {}: {}", stage, MediaDiagnostics.failure(t));
    }
}
