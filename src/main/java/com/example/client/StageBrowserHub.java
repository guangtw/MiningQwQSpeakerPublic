package com.example.client;

import com.example.util.MediaDiagnostics;
import com.example.util.SafeUrlPolicy;
import de.keksuccino.rinku.Rinku;
import de.keksuccino.rinku.RinkuBrowser;
import com.example.MiningQwQMod;
import org.jetbrains.annotations.Nullable;

/**
 * 舞台唯一浏览器实例。
 * <p>
 * 「网页预览」不是独立预览会话，而是操控巨幕内容的远程桌面：
 * GUI 与世界巨幕采样<strong>同一张 CEF 贴图</strong>，键鼠输入直接打进同一实例。
 * 因此登录、Cookie、静音、播放进度天然一致。
 */
public final class StageBrowserHub {
    public static final int STAGE_WIDTH = 1920;
    public static final int STAGE_HEIGHT = 1080;
    public static final float STAGE_ASPECT = STAGE_WIDTH / (float) STAGE_HEIGHT;

    private static volatile RinkuBrowser browser;
    private static String loadedUrl = "";
    private static long navigationTicket;
    private static String pending = "";
    private static String rejected = "";
    private static long retryAfter;
    private static final java.util.concurrent.ThreadPoolExecutor DNS = new java.util.concurrent.ThreadPoolExecutor(
            1, 1, 30, java.util.concurrent.TimeUnit.SECONDS, new java.util.concurrent.ArrayBlockingQueue<>(1),
            job -> {
                Thread thread = new Thread(job, "MiningQwQ-StageDNS");
                thread.setDaemon(true);
                return thread;
            }, new java.util.concurrent.ThreadPoolExecutor.DiscardOldestPolicy());
    private static int pixelW = STAGE_WIDTH;
    private static int pixelH = STAGE_HEIGHT;
    private static long lastVisibilityNudgeMs = 0L;
    /** 控制台远程操控打开时为 true（操作画面必须低延迟） */
    private static volatile boolean interactiveFocus;
    /** 弹窗守卫是否已注册（OSR 下原生会取消一切弹窗，需 JS 层拦截 target=_blank / window.open） */
    private static boolean popupGuardInstalled = false;

    /**
     * 每个新文档注入一次：把 target="_blank" 链接与 window.open 改为同页导航。
     * 否则在 OSR（无窗口渲染）模式下原生 LifeSpanHandler 会直接取消弹窗，
     * 导致 Bing/B站/百度等门户上「所有超链接点了都没反应」。
     */
    private static final String POPUP_GUARD_JS = """
            (function(){
              if (window.__mqPopupGuard) return;
              window.__mqPopupGuard = 1;
              try {
                document.addEventListener('click', function(e){
                  var a = e.target;
                  while (a && a !== document && (a.tagName || '').toUpperCase() !== 'A') { a = a.parentElement; }
                  if (!a || a.tagName !== 'A' || !a.href) return;
                  if ((a.getAttribute('target') || '').toLowerCase() === '_blank') {
                    e.preventDefault();
                    e.stopPropagation();
                    try { window.location.href = a.href; } catch (err) {}
                  }
                }, true);
              } catch (e) {}
              try {
                var orig = window.open;
                if (orig) {
                  window.open = function(u){
                    if (u) { try { window.location.href = u; } catch (e) {} }
                    return window;
                  };
                }
              } catch (e) {}
            })();
            """;

    private StageBrowserHub() {
    }

    @Nullable
    public static RinkuBrowser peek() {
        return browser;
    }

    /** The stage belongs to the world, while the Rinku profile owns persistent website logins. */
    public static void closeWorldSession() {
        RinkuBrowser previous;
        synchronized (StageBrowserHub.class) {
            navigationTicket++;
            pending = rejected = "";
            DNS.getQueue().clear();
            previous = browser;
            browser = null;
            loadedUrl = "";
            interactiveFocus = false;
            lastVisibilityNudgeMs = 0L;
        }
        if (previous != null) {
            try {
                if (previous.isValid()) previous.setFocus(false);
            } catch (RuntimeException | LinkageError ignored) {
            } finally {
                BrowserRetirement.retire(previous,false);
            }
        }
    }


    public static synchronized int getPixelWidth() {
        return pixelW;
    }

    public static synchronized int getPixelHeight() {
        return pixelH;
    }

    public static synchronized boolean isAlive() {
        return browser != null;
    }

    /**
     * 巨幕投屏附着：已有会话则<strong>绝不 loadURL</strong>，只返回实例。
     * 控制台是唯一导航权威；巨幕只显示，不抢播、不刷新。
     *
     * @param seedUrl 仅在浏览器尚未创建时用作首次打开地址
     */
    @Nullable
    public static synchronized RinkuBrowser attachForDisplay(@Nullable String seedUrl) {
        try {
            if (browser != null) {
                applyPerformanceMode();
                syncLoadedUrlFromBrowser();
                return browser;
            }
            String seed = normalizeUrl(seedUrl);
            if (seed.isEmpty()) {
                return null;
            }
            if (pending.isEmpty()) navigate(seed);
            return browser;
        } catch (Throwable t) {
            MiningQwQMod.LOGGER.warn("[StageBrowser] attach failed: {}", MediaDiagnostics.failure(t));
            return browser;
        }
    }

    /** 控制台 / 远程操控明确导航（推流、地址栏「前往」）。唯一允许 loadURL 的入口。 */
    public static synchronized void navigate(@Nullable String url) {
        String target = normalizeUrl(url);
        if (target.isEmpty() || target.equals(pending)) return;
        if (target.equals(rejected) && System.nanoTime() - retryAfter < 0) return;
        long ticket = ++navigationTicket;
        pending = "";
        if ("about:blank".equals(target)) {
            openChecked(target);
            return;
        }
        if (browser != null && urlEquals(loadedUrl, target)) return;
        pending = target;
        DNS.execute(() -> {
            String reason;
            try {
                SafeUrlPolicy.resolve(target);
                reason = null;
            } catch (java.net.UnknownHostException failure) {
                reason = "域名解析失败，请检查地址或代理设置";
            } catch (java.io.IOException failure) {
                reason = failure.getMessage() == null ? "地址被网络策略拦截" : failure.getMessage();
            } catch (RuntimeException failure) {
                reason = "网页地址不可用";
            }
            String error = reason;
            net.minecraft.client.MinecraftClient.getInstance().execute(() -> {
                synchronized (StageBrowserHub.class) {
                    if (ticket != navigationTicket) return;
                    pending = "";
                    if (error == null) openChecked(target);
                    else {
                        var client = net.minecraft.client.MinecraftClient.getInstance();
                        if (client.player != null) client.player.sendMessage(net.minecraft.text.Text.literal(error), false);
                        if (client.currentScreen instanceof com.example.screen.StagePreviewScreen preview)
                            preview.navigationError(error);
                        rejected = target;
                        retryAfter = System.nanoTime() + 10_000_000_000L;
                    }
                }
            });
        });
    }

    // Only the local lyric renderer supplies this content. Never accept a URL from a packet here.
    static synchronized void showLyrics(byte[] document, java.nio.file.Path generated) {
        navigationTicket++;
        pending = "";
        String data = "data:text/html;charset=utf-8;base64," + java.util.Base64.getEncoder().encodeToString(document);
        openChecked(data.length() < 380_000 ? data : generated.toAbsolutePath().toUri() + "?t=" + navigationTicket);
    }

    private static void openChecked(String target) {
        try {
            if (browser == null) {
                createBrowser(target, desiredWidth(), desiredHeight());
                return;
            }
            String live = "";
            try {
                if (browser.getURL() != null) {
                    live = browser.getURL();
                }
            } catch (Throwable ignored) {
            }
            // 与当前真实 URL 相同则不刷（避免推流重复 load 打断暂停）
            if (urlEquals(live, target) || urlEquals(loadedUrl, target)) {
                loadedUrl = !live.isBlank() ? live : target;
                return;
            }
            StagePlaybackPresenter.cancelNavigationClock();
            browser.loadURL(target);
            loadedUrl = target;
            MiningQwQMod.LOGGER.debug("[StageBrowser] navigated");
            nudgeVisible(true);
        } catch (Throwable t) {
            MiningQwQMod.LOGGER.warn("[StageBrowser] navigate failed: {}", MediaDiagnostics.failure(t));
        }
    }

    /**
     * 给 MCEF 客户端挂上 onLoadEnd → 每个新页面注入弹窗守卫。
     * 幂等：只注册一次；已存在的浏览器立即补注入。
     */
    private static synchronized void installPopupGuard() {
        if (popupGuardInstalled) {
            injectPopupGuard(browser);
            return;
        }
        if (!Rinku.isInitialized()) {
            return;
        }
        popupGuardInstalled = true;
        try {
            Rinku.getClient().addLoadHandler(new org.cef.handler.CefLoadHandler() {
                @Override
                public void onLoadingStateChange(org.cef.browser.CefBrowser b, boolean isLoading, boolean canGoBack,
                        boolean canGoForward) {
                }

                @Override
                public void onLoadStart(org.cef.browser.CefBrowser b, org.cef.browser.CefFrame frame,
                        org.cef.network.CefRequest.TransitionType transitionType) {
                }

                @Override
                public void onLoadEnd(org.cef.browser.CefBrowser b, org.cef.browser.CefFrame frame, int httpStatusCode) {
                    if (frame != null && frame.isMain() && b instanceof RinkuBrowser mb && mb == peek()) {
                        injectPopupGuard(mb);
                        String url = frame.getURL();
                        net.minecraft.client.MinecraftClient.getInstance().execute(
                                () -> StagePlaybackPresenter.onMainFrameLoaded(mb, url));
                    }
                }

                @Override
                public void onLoadError(org.cef.browser.CefBrowser b, org.cef.browser.CefFrame frame,
                        org.cef.handler.CefLoadHandler.ErrorCode errorCode, String errorText, String failedUrl) {
                }
            });
        } catch (Throwable t) {
            MiningQwQMod.LOGGER.warn("[StageBrowser] popup guard install failed: {}", MediaDiagnostics.failure(t));
        }
        injectPopupGuard(browser);
    }

    private static void injectPopupGuard(RinkuBrowser b) {
        if (b == null) {
            return;
        }
        try {
            b.executeJavaScript(POPUP_GUARD_JS, b.getURL() != null ? b.getURL() : "", 0);
        } catch (Throwable ignored) {
        }
    }

    @Nullable
    private static RinkuBrowser createBrowser(String target, int wantW, int wantH) {
        if (target == null || target.isEmpty()) {
            return null;
        }
        if (!Rinku.isInitialized()) {
            return null;
        }
        ScreenMediaProbeClient.tryRegisterDisplayHandler();
        int w = clamp(wantW > 0 ? wantW : STAGE_WIDTH, 640, 1920);
        int h = Math.round(w / STAGE_ASPECT);
        h = clamp(h, 360, 1080);

        browser = Rinku.createBrowser(target, false, w, h);
        browser.useBrowserControls(false);
        browser.setWindowlessFrameRate(60);
        try {
            browser.setZoomLevel(0.0);
        } catch (Throwable ignored) {
        }
        nudgeVisible(true);
        // 远程操控已打开时新建会话：立刻补上 focus，否则键鼠会静默失效
        if (interactiveFocus) {
            try {
                browser.setFocus(true);
            } catch (Throwable ignored) {
            }
        }
        loadedUrl = target;
        pixelW = w;
        pixelH = h;
        MiningQwQMod.LOGGER.info("[StageBrowser] created {}x{}", w, h);
        installPopupGuard();
        if (!com.example.audio.StageCefAudioBridge.get().isStreamLive()) {
            releaseForcedMute(browser);
        }
        com.example.audio.StageCefAudioBridge.get().tryRegister();
        return browser;
    }

    /** 画质切换只 resize 本地 OSR 画布，不导航、不刷新，也不写入联机状态。 */
    public static synchronized void applyPerformanceMode() {
        int wantW = desiredWidth();
        int wantH = desiredHeight();
        if (pixelW == wantW && pixelH == wantH) {
            return;
        }
        pixelW = wantW;
        pixelH = wantH;
        if (browser == null) {
            return;
        }
        try {
            browser.resize(wantW, wantH);
            MiningQwQMod.LOGGER.info("[StageBrowser] local canvas resized {}x{} ({})",
                    wantW, wantH, ClientPerformanceConfig.mode().name().toLowerCase());
        } catch (Throwable t) {
            MiningQwQMod.LOGGER.warn("[StageBrowser] resize failed: {}", MediaDiagnostics.failure(t));
        }
    }

    private static int desiredWidth() {
        return ClientPerformanceConfig.mode().browserWidth();
    }

    private static int desiredHeight() {
        return ClientPerformanceConfig.mode().browserHeight();
    }

    private static void syncLoadedUrlFromBrowser() {
        try {
            if (browser != null && browser.getURL() != null && !browser.getURL().isBlank()) {
                loadedUrl = browser.getURL();
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * 从浏览器读当前真实 URL（可能因站内跳转与初始地址不同）。
     */
    public static synchronized String currentUrlOr(String fallback) {
        syncLoadedUrlFromBrowser();
        if (loadedUrl != null && !loadedUrl.isEmpty()) {
            return loadedUrl;
        }
        return fallback != null ? fallback : "";
    }

    /**
     * 仅保持 OSR 可见/继续 paint。
     * <strong>禁止</strong>在这里 setFocus(true)：巨幕后台播视频时若周期性抢焦点，
     * 会偶发干扰 GLFW 鼠标捕获，表现为视角只能转约 270°、转不过去。
     */
    private static void nudgeVisible(boolean force) {
        if (browser == null) {
            return;
        }
        long now = System.currentTimeMillis();
        if (!force && now - lastVisibilityNudgeMs < 4000L) {
            return;
        }
        lastVisibilityNudgeMs = now;
        try {
            browser.setWindowVisibility(true);
        } catch (Throwable ignored) {
        }
        // 不在游戏视角中 setFocus(true)
    }

    /**
     * 远程操控 GUI 打开时要 true；关闭 GUI / 回到第一人称时必须 false，
     * 否则 CEF 可能占着焦点导致鼠标视角异常。
     * <p>
     * 状态未变时仍对 browser 重申 setFocus（廉价），但跳过无 browser 时的无意义写入。
     * 调用方应用 {@link #isInteractiveFocus()} 避免每 tick 无脑刷 false。
     */
    public static synchronized void setInteractiveFocus(boolean focused) {
        boolean was = interactiveFocus;
        interactiveFocus = focused;
        if (focused) StagePlaybackPresenter.cancelNavigationClock();
        if (browser == null) {
            return;
        }
        try {
            browser.setFocus(focused);
        } catch (Throwable ignored) {
        }
        if (!focused) {
            try {
                // 部分 CEF 绑定在失焦时仍保持 window visible，这没问题
                browser.setWindowVisibility(true);
            } catch (Throwable ignored) {
            }
        } else if (!was) {
            MiningQwQMod.LOGGER.debug("[StageBrowser] interactive focus gained");
        }
    }

    /**
     * 控制台远程操控是否占用交互焦点。
     * 为 true 时操作画面走实时贴图；巨幕仍可用显示侧延迟对齐音箱。
     */
    public static boolean isInteractiveFocus() {
        return interactiveFocus;
    }

    /** 拆掉旧版「强制静音 Observer」，避免视频 muted 被反复写回。 */
    private static void releaseForcedMute(RinkuBrowser b) {
        if (b == null) {
            return;
        }
        String js = "(function(){try{"
                + "window.__mqScreenMute=false;"
                + "if(window.__mqMuteObs){try{window.__mqMuteObs.disconnect();}catch(e){}window.__mqMuteObs=null;}"
                + "document.querySelectorAll('audio,video').forEach(function(el){"
                + "  try{el.muted=false;if(!(el.volume>0))el.volume=1;}catch(e){}"
                + "});"
                + "}catch(e){}})();";
        try {
            b.executeJavaScript(js, b.getURL() != null ? b.getURL() : "", 0);
        } catch (Throwable ignored) {
        }
    }

    public static String normalizeUrl(@Nullable String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        raw = raw.trim();
        if ("about:blank".equals(raw)) return raw;
        String safe = SafeUrlPolicy.screen(raw, 4096, true);
        return com.example.util.StageLyricsUrls.isLyricsUrl(safe) ? "about:blank" : safe;
    }

    public static boolean urlEquals(@Nullable String a, @Nullable String b) {
        String na = stripSlash(normalizeUrl(a));
        String nb = stripSlash(normalizeUrl(b));
        return !na.isEmpty() && na.equals(nb);
    }

    private static String stripSlash(String u) {
        while (u.endsWith("/") && u.length() > 8) {
            u = u.substring(0, u.length() - 1);
        }
        return u;
    }

    private static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    private static String trim(String s, int max) {
        if (s == null) {
            return "";
        }
        return s.length() <= max ? s : s.substring(0, max) + "…";
    }
}
