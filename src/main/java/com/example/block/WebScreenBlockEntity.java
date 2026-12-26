package com.example.block;

import com.example.util.MediaDiagnostics;
import com.example.util.SafeUrlPolicy;
import com.example.util.LoadedWorldAccess;
import de.keksuccino.rinku.RinkuBrowser;
import com.example.MiningQwQMod;
import com.example.audio.StageAudioResolver;
import com.example.client.CefMouseBridge;
import com.example.client.LiveWebUrlSync;
import com.example.client.StageBrowserHub;
import com.example.network.SetWebScreenUrlPacket;
import com.example.screen.ScreenDisplayMode;
import net.minecraft.block.BlockState;
import net.minecraft.block.entity.BlockEntity;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.network.listener.ClientPlayPacketListener;
import net.minecraft.network.packet.Packet;
import net.minecraft.network.packet.s2c.play.BlockEntityUpdateS2CPacket;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.World;
import org.jetbrains.annotations.Nullable;

import java.util.Objects;

public class WebScreenBlockEntity extends BlockEntity {
    private static final int MAX_URL_LENGTH = 2048;
    /**
     * 浏览器画布固定 16:9（内容比例），再由渲染侧按集群包围盒做 cover 裁切铺满。
     * 浏览器保持 16:9；实际本地分辨率由 ClientPerformanceMode 在 1280×720 / 1600×900 /
     * 1920×1080 间选择。
     */
    private static final int BASE_BROWSER_WIDTH = 16;
    private static final int BASE_BROWSER_HEIGHT = 9;
    /** 内容画幅宽高比（与浏览器 resize 一致，供 BER cover 使用） */
    public static final float CONTENT_ASPECT = BASE_BROWSER_WIDTH / (float) BASE_BROWSER_HEIGHT;
    private static final long AUDIO_POLICY_REFRESH_MS = 8000L;
    private static final long TIMEBASE_ALIGN_REFRESH_MS = 4000L;
    private static final long MEDIA_PROBE_REFRESH_MS = 6000L;
    /** 同一客户端帧内只跑一次浏览器维护（巨幕 N 格 BER 会反复调用） */
    private static final long LIFECYCLE_MIN_INTERVAL_NS = 250_000_000L; // 4Hz 维护；纹理显示仍逐渲染帧
    /**
     * 强制静音（仅音乐模式防双响）。带 Observer 会锁死 muted——用户在页面上拉音量也会被拉回。
     */
    private static final String AUDIO_MUTE_ON_JS = "(function(){"
            + "window.__mqScreenMute=true;"
            + "var apply=function(){document.querySelectorAll('audio,video').forEach(function(el){"
            + "  try{el.muted=true;el.volume=0;}catch(e){}"
            + "});};"
            + "apply();"
            + "if(window.__mqMuteObs){try{window.__mqMuteObs.disconnect();}catch(e){}}"
            + "window.__mqMuteObs=new MutationObserver(apply);"
            + "try{window.__mqMuteObs.observe(document.documentElement||document.body,{childList:true,subtree:true});}catch(e){}"
            + "})();";

    /**
     * 释放静音锁：断开 Observer，并一次性取消 muted。
     * 之后不再碰 volume/muted，用户可在 B 站 UI 自由调节。
     */
    private static final String AUDIO_MUTE_OFF_JS = "(function(){"
            + "window.__mqScreenMute=false;"
            + "if(window.__mqMuteObs){try{window.__mqMuteObs.disconnect();}catch(e){}window.__mqMuteObs=null;}"
            + "document.querySelectorAll('audio,video').forEach(function(el){"
            + "  try{el.muted=false;if(!(el.volume>0))el.volume=1;}catch(e){}"
            + "});"
            + "})();";

    private String url = "";

    // 集群信息（N×M 巨幕）。若未成簇，origin=self, cellX=cellY=0, w=h=1。
    @Nullable
    private BlockPos clusterOrigin;
    private int cellX = 0;
    private int cellY = 0;
    private int clusterW = 1;
    private int clusterH = 1;
    @Nullable
    private Direction clusterFacing;

    // 由主控控制台推送的显示模式与静音策略（仅 origin 才处理输入）。
    // 巨幕默认 CINEMA（只看）。
    private ScreenDisplayMode displayMode = ScreenDisplayMode.CINEMA;
    /** 默认不强制静音：B 站等视频需要网页出声；音乐模式推流时再由控制台设 true */
    private boolean muteWebAudio = false;
    private BlockPos stageOwner;
    public BlockPos stageOwner() { return stageOwner; }
    public void assignStage(BlockPos owner) {
        if (Objects.equals(owner, stageOwner)) return;
        stageOwner=owner;
        markDirty();
        if (world!=null && !world.isClient()) world.updateListeners(pos,getCachedState(),getCachedState(),2);
    }
    private void routeAudio() {
        com.example.audio.StageCefAudioBridge.get().route(stageOwner,muteWebAudio);
    }

    /** 客户端展示状态（不持久化）。 */
    public enum ClientDisplayState {
        EMPTY,
        CREATING,
        LOADING,
        READY,
        FAILED
    }

    // 客户端运行时状态（不持久化）。
    private transient RinkuBrowser browser;
    private transient String clientLoadedUrl = "";
    private transient long nextAudioPolicyInjectAtMs = 0L;
    private transient long nextTimebaseAlignAtMs = 0L;
    private transient long nextMediaProbeAtMs = 0L;
    private transient long nextBrowserErrorLogAtMs = 0L;
    private transient long lastLifecycleNanos = 0L;
    private transient long currentTimebaseStartMs = 0L;
    private transient boolean videoPerfInjected = false;
    private transient StageAudioResolver.VideoCrop clientVideoCrop = StageAudioResolver.VideoCrop.fullFrame();
    private transient ClientDisplayState clientDisplayState = ClientDisplayState.EMPTY;
    private transient long loadStartedAtMs = 0L;
    private final transient LiveWebUrlSync liveUrlSync = new LiveWebUrlSync();

    // 拖拽状态（Ctrl+右键两段式）
    private transient long dragLastActivatedAtMs = 0L;
    private transient int dragStartPx = -1;
    private transient int dragStartPy = -1;

    public WebScreenBlockEntity(BlockPos pos, BlockState state) {
        super(ModBlocks.WEB_SCREEN_BLOCK_ENTITY, pos, state);
    }

    public String getUrl() {
        return url;
    }

    public StageAudioResolver.VideoCrop getClientVideoCrop() {
        if (!isClusterOrigin()) {
            WebScreenBlockEntity origin = resolveClientOriginEntity();
            return origin != null ? origin.getClientVideoCrop() : StageAudioResolver.VideoCrop.fullFrame();
        }
        return clientVideoCrop != null ? clientVideoCrop : StageAudioResolver.VideoCrop.fullFrame();
    }

    public void applyClientVideoCrop(StageAudioResolver.VideoCrop crop) {
        if (world == null || !world.isClient() || !isClusterOrigin()) {
            return;
        }
        clientVideoCrop = crop != null ? crop : StageAudioResolver.VideoCrop.fullFrame();
    }

    public void setUrlAndSync(String newUrl) {
        String sanitized = sanitizeUrl(newUrl);
        if (Objects.equals(url, sanitized)) {
            return;
        }

        url = sanitized;
        clientVideoCrop = StageAudioResolver.VideoCrop.fullFrame();
        markDirty();

        if (world != null) {
            BlockState state = world.getBlockState(pos);
            world.updateListeners(pos, state, state, 3);
            if (world instanceof ServerWorld serverWorld) {
                serverWorld.getChunkManager().markForUpdate(pos);
            }
        }

        if (url.isEmpty()) {
            // URL 为空时保持客户端 EMPTY 占位态（未设置地址提示），并重置探针节流，避免“右键后黑屏”。
            if (world != null && world.isClient()) {
                nextMediaProbeAtMs = 0L;
            }
        } else {
            // 变更 URL 时重置探针节流，便于尽早抽取 audioUrl。
            nextMediaProbeAtMs = 0L;
        }
    }

    public String sanitizeUrl(String value) {
        return SafeUrlPolicy.screen(value, MAX_URL_LENGTH, true);
    }

    // ================== 集群数据 ==================

    /**
     * 设置/更新集群元数据（服务端调用，客户端通过 NBT 同步读入）。
     * origin == null 或 equals(this.pos) 表示此方块即 origin。
     */
    public void applyClusterLayout(@Nullable BlockPos origin, int cellX, int cellY, int clusterW, int clusterH,
            @Nullable Direction facing) {
        BlockPos safeOrigin = origin != null ? origin : pos;
        int safeW = clampClusterSpan(clusterW);
        int safeH = clampClusterSpan(clusterH);
        int safeCellX = Math.max(0, Math.min(cellX, safeW - 1));
        int safeCellY = Math.max(0, Math.min(cellY, safeH - 1));

        boolean changed = !Objects.equals(this.clusterOrigin, safeOrigin)
                || this.cellX != safeCellX
                || this.cellY != safeCellY
                || this.clusterW != safeW
                || this.clusterH != safeH
                || this.clusterFacing != facing;

        this.clusterOrigin = safeOrigin;
        this.cellX = safeCellX;
        this.cellY = safeCellY;
        this.clusterW = safeW;
        this.clusterH = safeH;
        this.clusterFacing = facing;

        if (changed) {
            markDirty();
            if (world != null && !world.isClient()) {
                world.updateListeners(pos, getCachedState(), getCachedState(), 3);
                if (world instanceof ServerWorld serverWorld) {
                    serverWorld.getChunkManager().markForUpdate(pos);
                }
            }

            if (!isClusterOrigin() && world != null && world.isClient()) {
                // 子块不持有 browser，回收自己的实例（如果之前是 origin 的话）。
                closeClientBrowser();
            }
        }
    }

    public BlockPos getClusterOrigin() {
        return clusterOrigin != null ? clusterOrigin : pos;
    }

    public boolean isClusterOrigin() {
        return clusterOrigin == null || clusterOrigin.equals(pos);
    }

    public int getCellX() {
        return cellX;
    }

    public int getCellY() {
        return cellY;
    }

    public int getClusterW() {
        return Math.max(1, clusterW);
    }

    public int getClusterH() {
        return Math.max(1, clusterH);
    }

    public Direction getClusterFacing() {
        if (clusterFacing != null) {
            return clusterFacing;
        }

        return getCachedState().contains(WebScreenBlock.FACING)
                ? getCachedState().get(WebScreenBlock.FACING)
                : Direction.NORTH;
    }

    public int getBrowserPixelWidth() {
        // 与 StageBrowserHub 共用画布；巨幕不再各自 new 浏览器
        if (StageBrowserHub.isAlive()) {
            return StageBrowserHub.getPixelWidth();
        }
        return StageBrowserHub.STAGE_WIDTH;
    }

    public int getBrowserPixelHeight() {
        if (StageBrowserHub.isAlive()) {
            return StageBrowserHub.getPixelHeight();
        }
        return StageBrowserHub.STAGE_HEIGHT;
    }

    /**
     * 只读已有浏览器，不触发 resize/JS 注入。供 BER 非 origin 格使用。
     */
    @Nullable
    public RinkuBrowser getClientBrowser() {
        return browser != null ? browser : StageBrowserHub.peek();
    }

    public void setDisplayMode(ScreenDisplayMode mode) {
        ScreenDisplayMode safe = mode != null ? mode : ScreenDisplayMode.CINEMA;
        if (this.displayMode == safe) {
            return;
        }
        this.displayMode = safe;
        markDirty();
        if (world != null && !world.isClient()) {
            world.updateListeners(pos, getCachedState(), getCachedState(), 3);
        }
    }

    public ScreenDisplayMode getDisplayMode() {
        return displayMode != null ? displayMode : ScreenDisplayMode.CINEMA;
    }

    public ClientDisplayState getClientDisplayState() {
        if (world == null || !world.isClient()) {
            return ClientDisplayState.EMPTY;
        }
        if (!isClusterOrigin()) {
            WebScreenBlockEntity origin = resolveClientOriginEntity();
            return origin != null ? origin.getClientDisplayState() : ClientDisplayState.EMPTY;
        }
        if (url == null || url.isEmpty()) {
            return ClientDisplayState.EMPTY;
        }
        if (clientDisplayState == null) {
            return ClientDisplayState.LOADING;
        }
        // 加载超时 → FAILED
        if (clientDisplayState == ClientDisplayState.LOADING || clientDisplayState == ClientDisplayState.CREATING) {
            if (loadStartedAtMs > 0L && System.currentTimeMillis() - loadStartedAtMs > 45_000L) {
                clientDisplayState = ClientDisplayState.FAILED;
            }
        }
        return clientDisplayState;
    }

    /** 客户端请求重新加载当前 URL（简控面板「刷新」）。 */
    public void clientForceReload() {
        if (world == null || !world.isClient() || !isClusterOrigin()) {
            return;
        }
        clientDisplayState = url.isEmpty() ? ClientDisplayState.EMPTY : ClientDisplayState.LOADING;
        loadStartedAtMs = System.currentTimeMillis();
        clientLoadedUrl = "";
        videoPerfInjected = false;
        clientVideoCrop = StageAudioResolver.VideoCrop.fullFrame();
        nextMediaProbeAtMs = 0L;
        nextAudioPolicyInjectAtMs = 0L;
        lastLifecycleNanos = 0L;
        getOrCreateBrowser();
    }

    public void setMuteWebAudio(boolean mute) {
        if (this.muteWebAudio == mute) {
            return;
        }
        this.muteWebAudio = mute;
        markDirty();
        if (world != null && !world.isClient()) {
            world.updateListeners(pos, getCachedState(), getCachedState(), 3);
        }

        // 客户端侧立即刷新 JS 的 mute 变量。
        if (world != null && world.isClient()) {
            nextAudioPolicyInjectAtMs = 0L;
            injectMutePolicyIfNeeded(true);
        }
    }

    /**
     * 控制台在 SCREEN 模式下把 timelineStart 推给 origin，用于同步画面 video.currentTime。
     * epoch 参数保留：MusicConsoleBlockEntity 调用侧仍传参（受保护文件，留待范围扩展）。
     */
    public void applyTimebase(long timelineStartMs, long epoch) {
        this.currentTimebaseStartMs = timelineStartMs;
        this.nextTimebaseAlignAtMs = 0L;
    }

    // ================== 浏览器 / 渲染 ==================

    @Nullable
    public RinkuBrowser getOrCreateBrowser() {
        if (world == null || !world.isClient() || !isClusterOrigin()) {
            return null;
        }

        // 巨幕每格 BER 都会点到 origin：同一帧只做一次维护
        long nowNs = System.nanoTime();
        if (browser != null && (nowNs - lastLifecycleNanos) < LIFECYCLE_MIN_INTERVAL_NS) {
            return browser;
        }
        lastLifecycleNanos = nowNs;

        try {
            if (url == null || url.isEmpty()) {
                clientDisplayState = ClientDisplayState.EMPTY;
                browser = StageBrowserHub.peek();
                clientLoadedUrl = "";
                return null;
            }

            String desired = StageBrowserHub.normalizeUrl(url);
            boolean first = browser == null;
            if (first) {
                clientDisplayState = ClientDisplayState.CREATING;
                loadStartedAtMs = System.currentTimeMillis();
            }

            // 巨幕只投屏：attach，绝不因存档 URL 与站内跳转不一致而 loadURL 刷新
            if (!StageBrowserHub.isAlive()) routeAudio();
            browser = StageBrowserHub.attachForDisplay(desired);
            if (browser == null) {
                clientDisplayState = ClientDisplayState.FAILED;
                return null;
            }

            String live = StageBrowserHub.currentUrlOr(desired);
            boolean sessionJustBound = first || clientLoadedUrl.isEmpty();
            clientLoadedUrl = live;
            reportLiveNavigationIfNeeded(live);

            if (sessionJustBound) {
                nextAudioPolicyInjectAtMs = 0L;
                nextMediaProbeAtMs = 0L;
                injectMutePolicyIfNeeded(true);
                injectVideoPerfIfNeeded(true);
            }

            // 低频策略注入；禁止任何自动 play/reload
            injectMutePolicyIfNeeded(false);
            injectMediaProbeIfNeeded();
            injectTimebaseAlignIfNeeded();

            try {
                if (browser.getRenderer() != null && browser.getRenderer().getTextureID() > 0) {
                    clientDisplayState = ClientDisplayState.READY;
                } else if (clientDisplayState != ClientDisplayState.FAILED) {
                    clientDisplayState = ClientDisplayState.LOADING;
                }
            } catch (Throwable ignored) {
                clientDisplayState = ClientDisplayState.LOADING;
            }

            return browser;
        } catch (Throwable t) {
            clientDisplayState = ClientDisplayState.FAILED;
            long now = System.currentTimeMillis();
            if (now >= nextBrowserErrorLogAtMs) {
                nextBrowserErrorLogAtMs = now + 5000L;
                MiningQwQMod.LOGGER.warn("[WebScreen] Failed to create/update browser at {}: {}", pos, MediaDiagnostics.failure(t));
            }
            return null;
        }
    }

    public void closeClientBrowser() {
        // 不销毁共用 hub（远程 GUI / 其它 origin 可能仍在用）；仅断开本 BE 引用
        browser = null;
        clientLoadedUrl = "";
        nextAudioPolicyInjectAtMs = 0L;
        nextTimebaseAlignAtMs = 0L;
        nextMediaProbeAtMs = 0L;
        lastLifecycleNanos = 0L;
        videoPerfInjected = false;
        clientVideoCrop = StageAudioResolver.VideoCrop.fullFrame();
    }

    // ================== 世界交互：左键/右键菜单/拖拽 ==================

    public enum InteractionKind {
        CLICK,
        CONTEXT_MENU,
        DRAG,
        OPEN_CONFIG
    }

    public void clientHandleUseHit(Vec3d hitPos, InteractionKind kind) {
        if (hitPos == null || world == null || !world.isClient()) {
            return;
        }

        WebScreenBlockEntity origin = resolveClientOriginEntity();
        if (origin == null) {
            return;
        }

        if (!origin.getDisplayMode().allowsInteraction()) {
            return;
        }

        int[] pixel = origin.mapWorldHitToPixel(pos, hitPos);
        if (pixel == null) {
            return;
        }

        RinkuBrowser activeBrowser = origin.getOrCreateBrowser();
        if (activeBrowser == null) {
            return;
        }

        int px = pixel[0];
        int py = pixel[1];

        try {
            // 只有实际在本机操作巨幕的玩家才有资格反向上报随后发生的站内跳转；
            // 被动加载服务端 URL 的客户端不会 arm，避免旧页面互相抢写权威状态。
            origin.liveUrlSync.arm(System.currentTimeMillis());
            if (kind != InteractionKind.OPEN_CONFIG
                    && activeBrowser == com.example.client.StageBrowserHub.peek()) {
                com.example.audio.StageCefAudioBridge.get().recordUserGesture();
            }
            switch (kind) {
                case CLICK -> {
                    activeBrowser.sendMouseMove(px, py);
                    // 必须走 CefMouseBridge：MCEF 原生 sendMousePress(0) 会被 JCEF 当成 NOBUTTON
                    CefMouseBridge.press(activeBrowser, px, py, 0);
                    CefMouseBridge.release(activeBrowser, px, py, 0);
                }
                case CONTEXT_MENU -> {
                    activeBrowser.sendMouseMove(px, py);
                    CefMouseBridge.press(activeBrowser, px, py, 1);
                    CefMouseBridge.release(activeBrowser, px, py, 1);
                }
                case DRAG -> origin.clientHandleDragPoint(px, py, activeBrowser);
                case OPEN_CONFIG -> {
                    // 由 WebScreenBlock 在客户端统一处理打开配置界面。
                }
            }
        } catch (Throwable t) {
            MiningQwQMod.LOGGER.debug("[WebScreen] Browser input failed at {} ({})", pos, MediaDiagnostics.failure(t));
        }
    }

    private void reportLiveNavigationIfNeeded(String liveUrl) {
        if (world == null || !world.isClient() || !isClusterOrigin()) {
            return;
        }
        String candidate = liveUrlSync.observe(liveUrl, url, System.currentTimeMillis());
        if (!candidate.isEmpty()) {
            SetWebScreenUrlPacket.send(pos, candidate);
            // URL 可能含站点查询参数；日志只记录 origin，避免把会话信息写入 latest.log。
            MiningQwQMod.LOGGER.debug("[WebScreen] reported live navigation at {}", pos);
        }
    }

    private void clientHandleDragPoint(int px, int py, RinkuBrowser activeBrowser) {
        long now = System.currentTimeMillis();
        if (dragStartPx < 0 || (now - dragLastActivatedAtMs) > 6000L) {
            dragStartPx = px;
            dragStartPy = py;
            dragLastActivatedAtMs = now;
            return;
        }

        try {
            activeBrowser.sendMouseMove(dragStartPx, dragStartPy);
            CefMouseBridge.press(activeBrowser, dragStartPx, dragStartPy, 0);
            activeBrowser.sendMouseMove((dragStartPx + px) / 2, (dragStartPy + py) / 2);
            activeBrowser.sendMouseMove(px, py);
            CefMouseBridge.release(activeBrowser, px, py, 0);
        } finally {
            dragStartPx = -1;
            dragStartPy = -1;
            dragLastActivatedAtMs = 0L;
        }
    }

    /**
     * 通过控制台的键盘接管 Screen 传来的事件：在 origin 本地通过 JS 派发键盘事件。
     */
    public void clientHandleKeyboardText(String text) {
        if (!isClusterOrigin() || text == null || text.isEmpty()) {
            return;
        }

        RinkuBrowser activeBrowser = getOrCreateBrowser();
        if (activeBrowser == null || !getDisplayMode().allowsInteraction()) {
            return;
        }

        String escaped = escapeForJsString(text);
        String js = "(function(){try{var el=document.activeElement||document.body;"
                + "var s='" + escaped + "';"
                + "if(el && (el.tagName==='INPUT'||el.tagName==='TEXTAREA'||el.isContentEditable)){"
                + "  var setter=Object.getOwnPropertyDescriptor(window.HTMLInputElement.prototype,'value');"
                + "  if(el.tagName==='TEXTAREA'){setter=Object.getOwnPropertyDescriptor(window.HTMLTextAreaElement.prototype,'value');}"
                + "  if(el.isContentEditable){el.textContent=(el.textContent||'')+s;}"
                + "  else {setter.set.call(el,(el.value||'')+s);}"
                + "  el.dispatchEvent(new Event('input',{bubbles:true}));"
                + "}"
                + "for(var i=0;i<s.length;i++){var ch=s[i];"
                + "  el.dispatchEvent(new KeyboardEvent('keydown',{key:ch,bubbles:true}));"
                + "  el.dispatchEvent(new KeyboardEvent('keypress',{key:ch,bubbles:true}));"
                + "  el.dispatchEvent(new KeyboardEvent('keyup',{key:ch,bubbles:true}));"
                + "}}catch(e){}})();";
        try {
            activeBrowser.executeJavaScript(js, clientLoadedUrl != null ? clientLoadedUrl : "", 0);
        } catch (Throwable t) {
            MiningQwQMod.LOGGER.debug("[WebScreen] Keyboard text inject failed at {} ({})", pos, MediaDiagnostics.failure(t));
        }
    }

    /**
     * 特殊按键（Backspace/Enter/Tab/Arrow 等）通过 JS 按键事件派发。
     */
    public void clientHandleSpecialKey(String key) {
        if (!isClusterOrigin() || key == null || key.isEmpty()) {
            return;
        }

        RinkuBrowser activeBrowser = getOrCreateBrowser();
        if (activeBrowser == null || !getDisplayMode().allowsInteraction()) {
            return;
        }

        String safeKey = escapeForJsString(key);
        String js = "(function(){try{var el=document.activeElement||document.body;"
                + "var ev={key:'" + safeKey + "',bubbles:true,cancelable:true};"
                + "el.dispatchEvent(new KeyboardEvent('keydown',ev));"
                + "if('" + safeKey + "'==='Backspace'){"
                + "  if(el.tagName==='INPUT'||el.tagName==='TEXTAREA'){el.value=(el.value||'').slice(0,-1);el.dispatchEvent(new Event('input',{bubbles:true}));}"
                + "  else if(el.isContentEditable){el.textContent=(el.textContent||'').slice(0,-1);}"
                + "}"
                + "el.dispatchEvent(new KeyboardEvent('keyup',ev));}catch(e){}})();";
        try {
            activeBrowser.executeJavaScript(js, clientLoadedUrl != null ? clientLoadedUrl : "", 0);
        } catch (Throwable t) {
            MiningQwQMod.LOGGER.debug("[WebScreen] Special key inject failed at {} ({})", pos, MediaDiagnostics.failure(t));
        }
    }

    /**
     * 滚轮：通过 JS 模拟，不依赖 MCEF 是否暴露 sendMouseWheelEvent。
     */
    public void clientHandleScroll(double verticalAmount) {
        if (!isClusterOrigin()) {
            return;
        }

        RinkuBrowser activeBrowser = getOrCreateBrowser();
        if (activeBrowser == null || !getDisplayMode().allowsInteraction()) {
            return;
        }

        int deltaY = (int) Math.round(-verticalAmount * 120.0);
        if (deltaY == 0) {
            return;
        }

        if (activeBrowser == com.example.client.StageBrowserHub.peek()) {
            com.example.audio.StageCefAudioBridge.get().recordUserGesture();
        }

        String js = "(function(){try{window.scrollBy({top:" + deltaY + ",left:0,behavior:'auto'});"
                + "var el=document.activeElement;"
                + "if(el&&el.scrollBy){el.scrollBy(0," + deltaY + ");}"
                + "}catch(e){}})();";
        try {
            activeBrowser.executeJavaScript(js, clientLoadedUrl != null ? clientLoadedUrl : "", 0);
        } catch (Throwable t) {
            MiningQwQMod.LOGGER.debug("[WebScreen] Scroll inject failed at {} ({})", pos, MediaDiagnostics.failure(t));
        }
    }

    // ================== 坐标映射：世界 hit → 集群像素 ==================

    /**
     * 把"在 hitBlockPos 上的世界坐标 hitPos"映射到 origin 的集群像素坐标。
     * 调用者必须在 origin 身上调用（或通过 resolveClientOriginEntity 找到 origin 再调用）。
     */
    @Nullable
    public int[] mapWorldHitToPixel(BlockPos hitBlockPos, Vec3d hitPos) {
        if (hitBlockPos == null || hitPos == null) {
            return null;
        }

        Direction facing = getClusterFacing();
        BlockPos originPos = isClusterOrigin() ? pos : getClusterOrigin();

        // 相对 origin 的块偏移
        int blockDx = hitBlockPos.getX() - originPos.getX();
        int blockDy = hitBlockPos.getY() - originPos.getY();
        int blockDz = hitBlockPos.getZ() - originPos.getZ();

        // 块内局部坐标
        double localX = hitPos.x - hitBlockPos.getX();
        double localY = hitPos.y - hitBlockPos.getY();
        double localZ = hitPos.z - hitBlockPos.getZ();

        // origin 是真实存在的成员，异形画布缺少左下角时它的 cellX/cellY 可以非 0。
        // 把 origin 自身单元格 + hit block 相对 origin 的位置折合成集群 u,v。
        int hitCellX = ScreenClusterRegistry.computeCellXFromOffset(
                facing, getCellX(), blockDx, blockDz);
        int hitCellY = getCellY() + blockDy;

        double inCellU;

        switch (facing) {
            case NORTH -> {
                inCellU = 1.0 - localX;
            }
            case SOUTH -> {
                inCellU = localX;
            }
            case WEST -> {
                inCellU = localZ;
            }
            case EAST -> {
                inCellU = 1.0 - localZ;
            }
            default -> {
                inCellU = localX;
            }
        }

        int w = getClusterW();
        int h = getClusterH();

        if (hitCellX < 0 || hitCellX >= w || hitCellY < 0 || hitCellY >= h) {
            return null;
        }

        if (inCellU < 0.0 || inCellU > 1.0 || localY < 0.0 || localY > 1.0) {
            return null;
        }

        int pixelW = getBrowserPixelWidth();
        int pixelH = getBrowserPixelHeight();
        float[] uv = WebScreenProjection.coverCroppedCellUv(w, h, hitCellX, hitCellY,
                pixelW / (float) Math.max(1, pixelH), getClientVideoCrop());
        return WebScreenProjection.pixelAt(uv, inCellU, localY, pixelW, pixelH);
    }

    /**
     * 客户端解析：获取 origin 方块实体（若自己就是 origin 则返回 this）。
     */
    @Nullable
    public WebScreenBlockEntity resolveClientOriginEntity() {
        if (world == null) {
            return null;
        }
        if (isClusterOrigin()) {
            return this;
        }
        BlockEntity be = LoadedWorldAccess.getBlockEntity(world, getClusterOrigin());
        return (be instanceof WebScreenBlockEntity origin) ? origin : null;
    }

    // ================== JS 注入辅助 ==================

    private void injectMutePolicyIfNeeded(boolean force) {
        if (browser == null) {
            return;
        }

        // 网页声正在走音箱桥时，不要再注入 MUTE_OFF 抢控制
        try {
            if (com.example.audio.StageCefAudioBridge.get().isStreamLive()) {
                return;
            }
        } catch (Throwable ignored) {
        }

        long now = System.currentTimeMillis();
        if (!force && now < nextAudioPolicyInjectAtMs) {
            return;
        }

        // 未静音时：释放锁并拉长间隔，绝不能持续 forEach 改 muted（否则用户拉音量会被打回）
        String js = muteWebAudio ? AUDIO_MUTE_ON_JS : AUDIO_MUTE_OFF_JS;
        try {
            browser.executeJavaScript(js, clientLoadedUrl != null ? clientLoadedUrl : "", 0);
        } catch (Throwable ignored) {
        }

        nextAudioPolicyInjectAtMs = now + (muteWebAudio ? AUDIO_POLICY_REFRESH_MS : AUDIO_POLICY_REFRESH_MS * 4);
    }

    /**
     * OSR 兼容：伪装前台 + playsinline。
     * <strong>禁止</strong>自动 play / 定时 kick——否则用户暂停后会被巨幕侧脚本强行续播。
     */
    private void injectVideoPerfIfNeeded(boolean force) {
        if (browser == null || url.isEmpty()) {
            return;
        }
        if (!force && videoPerfInjected) {
            return;
        }
        String js = "(function(){try{"
                + "if(window.__mqVidPerf)return;"
                + "window.__mqVidPerf=1;"
                + "try{Object.defineProperty(document,'hidden',{get:function(){return false;},configurable:true});"
                + "Object.defineProperty(document,'visibilityState',{get:function(){return 'visible';},configurable:true});"
                + "}catch(e){}"
                + "try{if(typeof document.hasFocus==='function'){"
                + "Object.defineProperty(document,'hasFocus',{value:function(){return true;},configurable:true});}}catch(e){}"
                + "var style=document.createElement('style');"
                + "style.setAttribute('data-mq-vid','1');"
                + "style.textContent='video,canvas{transform:translateZ(0);will-change:transform;}';"
                + "try{(document.head||document.documentElement).appendChild(style);}catch(e){}"
                + "document.querySelectorAll('video').forEach(function(v){"
                + "  try{v.playsInline=true;v.setAttribute('playsinline','');}catch(e){}"
                + "});"
                + "}catch(e){}})();";
        try {
            browser.executeJavaScript(js, clientLoadedUrl != null ? clientLoadedUrl : "", 0);
            videoPerfInjected = true;
        } catch (Throwable ignored) {
            videoPerfInjected = false;
        }
    }

    private void injectMediaProbeIfNeeded() {
        if (browser == null || url.isEmpty()) {
            return;
        }

        long now = System.currentTimeMillis();
        if (now < nextMediaProbeAtMs) {
            return;
        }

        try {
            browser.executeJavaScript(com.example.client.ScreenMediaProbeClient.probe(pos), clientLoadedUrl != null ? clientLoadedUrl : "", 0);
        } catch (Throwable ignored) {
        }

        nextMediaProbeAtMs = now + MEDIA_PROBE_REFRESH_MS;
    }

    private void injectTimebaseAlignIfNeeded() {
        if (browser == null || currentTimebaseStartMs <= 0L || url.isEmpty()) {
            return;
        }

        long now = System.currentTimeMillis();
        if (now < nextTimebaseAlignAtMs) {
            return;
        }

        long elapsed = Math.max(0L, now - currentTimebaseStartMs);
        double expectedSec = elapsed / 1000.0;
        // 阈值放宽到 2.5s，减少 seek 打断解码
        String js = "(function(){try{var target=" + expectedSec + ";"
                + "document.querySelectorAll('video').forEach(function(v){"
                + "  if(isFinite(v.duration)&&v.duration>target&&Math.abs((v.currentTime||0)-target)>2.5){"
                + "    try{v.currentTime=target;}catch(e){}"
                + "  }"
                + "});}catch(e){}})();";
        try {
            browser.executeJavaScript(js, clientLoadedUrl != null ? clientLoadedUrl : "", 0);
        } catch (Throwable ignored) {
        }

        nextTimebaseAlignAtMs = now + TIMEBASE_ALIGN_REFRESH_MS;
    }

    private static String escapeForJsString(String input) {
        StringBuilder sb = new StringBuilder(input.length() + 4);
        for (int i = 0; i < input.length(); i++) {
            char c = input.charAt(i);
            switch (c) {
                case '\\' -> sb.append("\\\\");
                case '\'' -> sb.append("\\'");
                case '"' -> sb.append("\\\"");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                case '<' -> sb.append("\\x3c");
                case '>' -> sb.append("\\x3e");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        return sb.toString();
    }

    private static int clampClusterSpan(int value) {
        if (value < 1) {
            return 1;
        }
        // 与 ScreenClusterRegistry 共用一个上限，避免两处常量漂移导致大圆环组簇被二次夹断
        return Math.min(ScreenClusterRegistry.MAX_CLUSTER_SPAN, value);
    }

    // ================== NBT ==================

    @Override
    protected void writeNbt(NbtCompound nbt, net.minecraft.registry.RegistryWrapper.WrapperLookup registryLookup) {
        super.writeNbt(nbt, registryLookup);
        nbt.putString("WebUrl", url);

        if (clusterOrigin != null) {
            nbt.putInt("ClusterOriginX", clusterOrigin.getX());
            nbt.putInt("ClusterOriginY", clusterOrigin.getY());
            nbt.putInt("ClusterOriginZ", clusterOrigin.getZ());
        }
        nbt.putInt("ClusterCellX", cellX);
        nbt.putInt("ClusterCellY", cellY);
        nbt.putInt("ClusterW", clusterW);
        nbt.putInt("ClusterH", clusterH);
        if (clusterFacing != null) {
            nbt.putInt("ClusterFacingIdx", clusterFacing.getId());
        }
        nbt.putString("DisplayMode", getDisplayMode().name());
        if (stageOwner!=null) nbt.putLong("StageOwner",stageOwner.asLong());
        nbt.putBoolean("MuteWebAudio", muteWebAudio);
    }

    @Override
    public void readNbt(NbtCompound nbt, net.minecraft.registry.RegistryWrapper.WrapperLookup registryLookup) {
        super.readNbt(nbt, registryLookup);
        String previousUrl = this.url;
        url = sanitizeUrl(nbt.getString("WebUrl"));
        if (!Objects.equals(previousUrl, url)) {
            clientVideoCrop = StageAudioResolver.VideoCrop.fullFrame();
        }

        if (nbt.contains("ClusterOriginX") && nbt.contains("ClusterOriginY") && nbt.contains("ClusterOriginZ")) {
            clusterOrigin = new BlockPos(
                    nbt.getInt("ClusterOriginX"),
                    nbt.getInt("ClusterOriginY"),
                    nbt.getInt("ClusterOriginZ"));
        } else {
            clusterOrigin = null;
        }
        cellX = nbt.contains("ClusterCellX") ? nbt.getInt("ClusterCellX") : 0;
        cellY = nbt.contains("ClusterCellY") ? nbt.getInt("ClusterCellY") : 0;
        clusterW = clampClusterSpan(nbt.contains("ClusterW") ? nbt.getInt("ClusterW") : 1);
        clusterH = clampClusterSpan(nbt.contains("ClusterH") ? nbt.getInt("ClusterH") : 1);

        if (nbt.contains("ClusterFacingIdx")) {
            int idx = nbt.getInt("ClusterFacingIdx");
            Direction[] all = Direction.values();
            if (idx >= 0 && idx < all.length) {
                clusterFacing = all[idx];
            }
        } else {
            clusterFacing = null;
        }

        displayMode = ScreenDisplayMode.fromString(nbt.contains("DisplayMode") ? nbt.getString("DisplayMode") : "");
        BlockPos previousOwner=stageOwner;
        boolean wasMuted=muteWebAudio;
        stageOwner=nbt.contains("StageOwner") ? BlockPos.fromLong(nbt.getLong("StageOwner")) : null;
        muteWebAudio=stageOwner!=null && nbt.getBoolean("MuteWebAudio");
        if (world!=null && world.isClient() && isClusterOrigin()
                && (!Objects.equals(previousOwner,stageOwner) || wasMuted!=muteWebAudio || !Objects.equals(previousUrl,url))) {
            if (!url.isEmpty()) routeAudio();
            else if (!previousUrl.isEmpty() && StageBrowserHub.urlEquals(previousUrl,StageBrowserHub.currentUrlOr("")))
                com.example.audio.StageCefAudioBridge.get().stopAll();
        }

        if (world != null && world.isClient() && !isClusterOrigin()) {
            closeClientBrowser();
        }

        // 仅当服务端/控制台<strong>明确改写</strong>了舞台 URL 时才导航（推流权威）
        if (world != null && world.isClient() && isClusterOrigin()
                && !Objects.equals(previousUrl, url) && !url.isEmpty()) {
            StageBrowserHub.navigate(url);
            videoPerfInjected = false;
            clientLoadedUrl = "";
        }

        if (world != null && world.isClient()) {
            nextAudioPolicyInjectAtMs = 0L;
        }
    }

    @Nullable
    @Override
    public Packet<ClientPlayPacketListener> toUpdatePacket() {
        return BlockEntityUpdateS2CPacket.create(this);
    }

    @Override
    public NbtCompound toInitialChunkDataNbt(net.minecraft.registry.RegistryWrapper.WrapperLookup registryLookup) {
        return createNbt(registryLookup);
    }

    /** 存盘窗口禁止脏写 — docs/save-corruption-lessons.md §3.2 */
    @Override
    public void markDirty() {
        if (!com.example.util.SaveSafety.isDirtyWriteAllowed(world)) {
            return;
        }
        super.markDirty();
    }

    /**
     * 退档/卸载也会调用：客户端只关浏览器；服务端禁止 dissolve 集群。
     * 否则一次退出会对所有屏幕 rewrite 布局并 markDirty → 极易半截档/空世界。
     * 真正拆除走 {@link WebScreenBlock#onStateReplaced} → {@link #onBlockBroken()}。
     */
    @Override
    public void markRemoved() {
        if (world != null && world.isClient()) {
            closeClientBrowser();
        }
        ScreenClusterRegistry.track(world, pos, false);
        super.markRemoved();
    }

    /** 方块被真正拆除时：解散/重建集群。 */
    public void onBlockBroken() {
        if (world == null || world.isClient()) {
            return;
        }
        try {
            ScreenClusterRegistry.onWebScreenRemoved(this);
        } catch (Throwable t) {
            MiningQwQMod.LOGGER.error("[WebScreen] onBlockBroken cluster cleanup failed: " + MediaDiagnostics.failure(t));
        }
    }

    @Override
    public void setWorld(World world) {
        super.setWorld(world);
        ScreenClusterRegistry.track(world, pos, true);
        if (world == null || !world.isClient() || !url.isEmpty()) {
            return;
        }

        closeClientBrowser();
    }
}
