package com.example.screen;

import de.keksuccino.rinku.RinkuBrowser;
import com.example.MiningQwQMod;
import com.example.audio.StageCefAudioBridge;
import com.example.client.CefInputMapper;
import com.example.client.CefMouseBridge;
import com.example.client.LiveWebUrlSync;
import com.example.client.StageBrowserHub;
import com.example.screen.console.ConsoleTheme;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.client.gui.widget.TextFieldWidget;
import net.minecraft.client.gl.ShaderProgramKeys;
import net.minecraft.client.render.BufferBuilder;
import net.minecraft.client.render.BufferRenderer;
import net.minecraft.client.render.Tessellator;
import net.minecraft.client.render.VertexFormat;
import net.minecraft.client.render.VertexFormats;
import net.minecraft.text.Text;
import com.mojang.blaze3d.systems.RenderSystem;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.opengl.GL11;

import java.util.function.Consumer;

/**
 * 巨幕远程操控台（不是独立预览会话）。
 * <p>
 * 与世界巨幕共用 {@link StageBrowserHub} 唯一浏览器：实时同一画面，
 * 鼠标点击 / 滚轮 / 键盘直接接管页面（登录 B 站、取消静音、搜片等）。
 * 「采用当前页」只把当前 URL 写回控制台以便推流绑定，不会新建浏览器。
 */
public class StagePreviewScreen extends Screen {
    private static final int BAR_H = 34;
    private static final int FOOTER_H = 20;
    private static final int PAD = 12;
    /** 默认首页：必应搜索（比复杂门户首页更适合 OSR 键鼠） */
    public static final String DEFAULT_HOME = "https://www.bing.com";

    private final Screen parent;
    private final Consumer<String> onAdopt;
    private final String openUrl;
    private TextFieldWidget urlField;
    private long statusUntil;
    private void feedback(String message) {
        status=message;
        statusUntil=System.currentTimeMillis()+2600;
    }
    public void navigationError(String message) { feedback(message); }
    private String status = "连接舞台浏览器…";
    private RinkuBrowser browser;
    private int browserPixelW = StageBrowserHub.STAGE_WIDTH;
    private int browserPixelH = StageBrowserHub.STAGE_HEIGHT;
    private int viewX0;
    private int viewY0;
    private int viewX1;
    private int viewY1;
    /** 按浏览器画布比例 letterbox 后的内容区（居中，防止横向拉伸变形） */
    private int contentX0;
    private int contentY0;
    private int contentX1;
    private int contentY1;
    private boolean mouseDown;
    private int mouseButton;
    private long mouseDownAtMs;
    private int mouseDownPx;
    private int mouseDownPy;
    private long lastFocusNudgeMs;
    private final LiveWebUrlSync liveUrlSync = new LiveWebUrlSync();
    private final net.minecraft.util.math.BlockPos consolePos;
    private String lastSyncedUrl;
    private static final long CLICK_MAX_MS = 280L;
    private static final int CLICK_MAX_MOVE_PX = 8;
    private static final long FOCUS_NUDGE_MS = 500L;

    public StagePreviewScreen(Screen parent, String initialUrl, Consumer<String> onAdopt) {
        this(parent, initialUrl, onAdopt, null);
    }

    public StagePreviewScreen(Screen parent, String initialUrl, Consumer<String> onAdopt,
            net.minecraft.util.math.BlockPos consolePos) {
        super(Text.literal("巨幕远程操控"));
        this.parent = parent;
        this.onAdopt = onAdopt;
        this.consolePos = consolePos;
        // 优先：已有舞台会话 URL（巨幕正在播）→ 传入的地址栏 URL
        String live = StageBrowserHub.currentUrlOr("");
        String passed = StageBrowserHub.normalizeUrl(initialUrl);
        if (!passed.isEmpty()) {
            this.openUrl = passed;
        } else if (!live.isEmpty()) {
            this.openUrl = live;
        } else {
            this.openUrl = DEFAULT_HOME;
        }
        this.lastSyncedUrl = this.openUrl;
        if (this.consolePos != null) {
            com.example.client.StagePlaybackDirector.arm(this.consolePos);
        }
    }

    @Override
    protected void init() {
        int barY = 8;
        int navW = 18;
        String draft=urlField==null ? null : urlField.getText();
        boolean focus=draft!=null && urlField.isFocused();
        int btnW = width<410 ? 31 : 44;
        int adoptW=width<330 ? 62 : 89;
        // ◀ ▶ ↻ 导航键占位，其余给地址栏与操作按钮
        int fieldX = PAD + navW * 3 + 10;
        int fieldW = Math.max(28,width-PAD-fieldX-2*btnW-adoptW-12);

        addDrawableChild(ButtonWidget.builder(Text.literal("◀"), b -> historyBack())
                .position(PAD, barY).size(navW, 18).build());
        addDrawableChild(ButtonWidget.builder(Text.literal("▶"), b -> historyForward())
                .position(PAD + navW + 2, barY).size(navW, 18).build());
        addDrawableChild(ButtonWidget.builder(Text.literal("↻"), b -> historyReload())
                .position(PAD + (navW + 2) * 2, barY).size(navW, 18).build());

        urlField = new TextFieldWidget(textRenderer, fieldX, barY, fieldW, 18, Text.literal("URL"));
        urlField.setMaxLength(4096);
        urlField.setText(draft==null ? openUrl : draft);
        addDrawableChild(urlField);

        addDrawableChild(ButtonWidget.builder(Text.literal("前往"), b -> navigate(urlField.getText()))
                .position(fieldX + fieldW + 4, barY).size(btnW, 18).build());
        addDrawableChild(ButtonWidget.builder(Text.literal(width<330 ? "确认上屏" : "确认上屏并返回"), b -> adoptCurrent())
                .position(fieldX + fieldW + 8 + btnW, barY).size(adoptW, 18).build());
        addDrawableChild(ButtonWidget.builder(Text.literal("关闭"), b -> close())
                .position(width - btnW - PAD, barY).size(btnW, 18).build());

        recomputeViewRect();
        if (draft==null) {
            boolean separate=parent instanceof MusicConsoleScreen desk && desk.rig()!=null && !desk.rig().audio().isBlank();
            StageCefAudioBridge.get().route(consolePos,separate);
            if (!StageBrowserHub.urlEquals(openUrl,StageBrowserHub.currentUrlOr("")))
                StageBrowserHub.navigate(openUrl);
        }
        browser=StageBrowserHub.peek();
        if (focus) setFocused(urlField);
        syncPixelSize();
        if (browser != null) {
            StageBrowserHub.setInteractiveFocus(true);
            CefMouseBridge.clearButtonMask(browser);
            status = "远程操控 · 左/右/中键 · 滚轮 · 键盘 · Esc 退出";
        } else {
            status = "Rinku/CEF 未就绪 · 无法操控";
        }
    }

    private void historyBack() {
        ensureBrowserRef();
        if (browser == null) {
            return;
        }
        try {
            if (browser.canGoBack()) {
                liveUrlSync.arm(System.currentTimeMillis());
                browser.goBack();
                feedback("后退…");
                syncUrlFieldFromBrowserSoon();
            } else {
                feedback("没有上一页");
            }
        } catch (Throwable t) {
            feedback("后退失败");
            MiningQwQMod.LOGGER.debug("[StageRemote] goBack: {}", t.getClass().getSimpleName());
        }
    }

    private void historyForward() {
        ensureBrowserRef();
        if (browser == null) {
            return;
        }
        try {
            if (browser.canGoForward()) {
                liveUrlSync.arm(System.currentTimeMillis());
                browser.goForward();
                feedback("前进…");
                syncUrlFieldFromBrowserSoon();
            } else {
                feedback("没有下一页");
            }
        } catch (Throwable t) {
            feedback("前进失败");
            MiningQwQMod.LOGGER.debug("[StageRemote] goForward: {}", t.getClass().getSimpleName());
        }
    }

    private void historyReload() {
        ensureBrowserRef();
        if (browser == null) {
            return;
        }
        try {
            browser.reload();
            feedback("刷新中…");
            syncUrlFieldFromBrowserSoon();
        } catch (Throwable t) {
            feedback("刷新失败");
            MiningQwQMod.LOGGER.debug("[StageRemote] reload: {}", t.getClass().getSimpleName());
        }
    }

    private void syncUrlFieldFromBrowserSoon() {
        // 导航后 URL 异步更新，下一 tick 再读
        if (client != null) {
            client.execute(() -> {
                try {
                    String live = StageBrowserHub.currentUrlOr("");
                    if (urlField != null && live != null && !live.isBlank()) {
                        urlField.setText(live);
                    }
                } catch (Throwable ignored) {
                }
            });
        }
    }

    private void recomputeViewRect() {
        viewX0 = PAD;
        viewY0 = BAR_H + 2;
        viewX1 = width - PAD;
        viewY1 = height - FOOTER_H;

        // 保持浏览器画布 16:9 比例，居中放缩；窄边贴合，宽边留黑边
        int viewW = Math.max(1, viewX1 - viewX0);
        int viewH = Math.max(1, viewY1 - viewY0);
        int bw = Math.max(1, browserPixelW);
        int bh = Math.max(1, browserPixelH);
        double aspect = bw / (double) bh;
        double viewAspect = viewW / (double) viewH;

        if (viewAspect > aspect) {
            int w = (int) Math.round(viewH * aspect);
            contentX0 = viewX0 + (viewW - w) / 2;
            contentX1 = contentX0 + w;
            contentY0 = viewY0;
            contentY1 = viewY1;
        } else {
            int h = (int) Math.round(viewW / aspect);
            contentY0 = viewY0 + (viewH - h) / 2;
            contentY1 = contentY0 + h;
            contentX0 = viewX0;
            contentX1 = viewX1;
        }
        if (contentX1 <= contentX0) {
            contentX1 = contentX0 + 1;
        }
        if (contentY1 <= contentY0) {
            contentY1 = contentY0 + 1;
        }
    }

    private void syncPixelSize() {
        browserPixelW = Math.max(1, StageBrowserHub.getPixelWidth());
        browserPixelH = Math.max(1, StageBrowserHub.getPixelHeight());
    }

    /** 始终跟 hub 对齐，避免字段过期导致点了没反应 */
    private void ensureBrowserRef() {
        browser = StageBrowserHub.peek();
        if (browser == null && urlField != null) {
            browser = StageBrowserHub.attachForDisplay(urlField.getText());
        }
        syncPixelSize();
        recomputeViewRect();
        // 仅在焦点丢失时补上，避免 mouseMoved 每帧刷 setFocus
        if (browser != null && (urlField==null || !urlField.isFocused()) && !StageBrowserHub.isInteractiveFocus()) {
            StageBrowserHub.setInteractiveFocus(true);
        }
    }

    private void navigate(String raw) {
        String u = ConsoleInput.web(raw);
        if (u.isEmpty()) {
            feedback("地址无效，请检查网址或网络白名单"); return;
        }
        if (urlField != null) {
            urlField.setText(u);
        }
        // 仅地址栏/前往：明确导航（控制台权威）
        liveUrlSync.arm(System.currentTimeMillis());
        setFocused(null);
        urlField.setFocused(false);
        StageBrowserHub.navigate(u);
        browser = StageBrowserHub.peek();
        syncPixelSize();
        feedback("已导航（巨幕同步）…");
    }

    private void adoptCurrent() {
        String u = StageBrowserHub.currentUrlOr(urlField != null ? urlField.getText() : "");
        u = StageBrowserHub.normalizeUrl(u);
        if (urlField != null && !u.isEmpty()) {
            urlField.setText(u);
        }
        if (onAdopt != null && !u.isEmpty()) {
            lastSyncedUrl = u;
            onAdopt.accept(u);
        }
        // 不销毁浏览器，返回控制台后巨幕继续播同一会话
        close();
    }

    @Override
    public void resize(MinecraftClient client, int width, int height) {
        super.resize(client, width, height);
        recomputeViewRect();
    }

    @Override
    public void renderBackground(DrawContext context, int mouseX, int mouseY, float delta) {
        context.fill(0, 0, width, height, 0xFF0D1117);
    }

    @Override
    protected void applyBlur() {
    }

    @Override
    public void render(DrawContext context, int mouseX, int mouseY, float delta) {
        context.fill(0, 0, width, height, 0xFF0D1117);
        context.fill(0, 0, width, BAR_H, ConsoleTheme.BG);
        browser = StageBrowserHub.peek();
        if (browser == null && urlField != null) {
            // 渲染帧绝不隐式 navigate，避免打断暂停
            browser = StageBrowserHub.attachForDisplay(urlField.getText());
        }
        syncPixelSize();
        recomputeViewRect();
        context.draw();

        if (browser != null) {
            try {
                int tex = browser.getRenderer() != null ? browser.getRenderer().getTextureID() : 0;
                if (tex > 0) {
                    // 必须用实时 CEF 贴图：音画补偿只作用于世界巨幕，操控画面不能高延迟
                    if (System.currentTimeMillis()>=statusUntil) status = "远程 " + browserPixelW + "×" + browserPixelH
                            + " · 实时操控 · 巨幕可延迟对齐音箱 · Esc 返回";
                    RenderSystem.disableDepthTest();
                    RenderSystem.enableBlend();
                    RenderSystem.defaultBlendFunc();
                    RenderSystem.setShader(ShaderProgramKeys.POSITION_TEX_COLOR);
                    RenderSystem.setShaderTexture(0, tex);
                    RenderSystem.setShaderColor(1f, 1f, 1f, 1f);
                    var matrix = context.getMatrices().peek().getPositionMatrix();
                    BufferBuilder buffer = Tessellator.getInstance().begin(VertexFormat.DrawMode.QUADS,
                            VertexFormats.POSITION_TEXTURE_COLOR);
                    // 16:9 画布按比例放进内容区 → 桌面站完整可见（含右上角），不横向拉伸
                    float x0 = contentX0, y0 = contentY0, x1 = contentX1, y1 = contentY1;
                    buffer.vertex(matrix, x0, y1, 0).texture(0, 1).color(255, 255, 255, 255);
                    buffer.vertex(matrix, x1, y1, 0).texture(1, 1).color(255, 255, 255, 255);
                    buffer.vertex(matrix, x1, y0, 0).texture(1, 0).color(255, 255, 255, 255);
                    buffer.vertex(matrix, x0, y0, 0).texture(0, 0).color(255, 255, 255, 255);
                    BufferRenderer.drawWithGlobalProgram(buffer.end());
                    RenderSystem.disableBlend();
                    RenderSystem.enableDepthTest();
                } else {
                    if (System.currentTimeMillis()>=statusUntil) status = "页面加载中…";
                    context.drawCenteredTextWithShadow(textRenderer, Text.literal("页面加载中…"),
                            width / 2, height / 2, ConsoleTheme.WARN);
                }
            } catch (Throwable t) {
                status = "渲染失败";
                MiningQwQMod.LOGGER.debug("[StageRemote] render: {}", t.getClass().getSimpleName());
            }
        } else {
            context.drawCenteredTextWithShadow(textRenderer, Text.literal(status),
                    width / 2, height / 2, ConsoleTheme.ERROR);
        }

        context.drawText(textRenderer, Text.literal(status), PAD, height - 14, ConsoleTheme.TEXT_DIM, false);

        for (var child : this.children()) {
            if (child instanceof net.minecraft.client.gui.Drawable drawable) {
                drawable.render(context, mouseX, mouseY, delta);
            }
        }
    }

    private boolean inView(double mouseX, double mouseY) {
        recomputeViewRect();
        return mouseY >= contentY0 && mouseY < contentY1 && mouseX >= contentX0 && mouseX < contentX1
                && browserPixelW > 0 && browserPixelH > 0;
    }

    private int[] mapToBrowserPixel(double mouseX, double mouseY) {
        int viewW = Math.max(1, contentX1 - contentX0);
        int viewH = Math.max(1, contentY1 - contentY0);
        int bw = Math.max(1, browserPixelW);
        int bh = Math.max(1, browserPixelH);
        int px = (int) Math.floor((mouseX - contentX0) / viewW * bw);
        int py = (int) Math.floor((mouseY - contentY0) / viewH * bh);
        px = Math.max(0, Math.min(bw - 1, px));
        py = Math.max(0, Math.min(bh - 1, py));
        return new int[] { px, py };
    }

    private void focusBrowser() {
        if (browser == null) {
            return;
        }
        StageBrowserHub.setInteractiveFocus(true);
        try {
            browser.setWindowVisibility(true);
        } catch (Throwable ignored) {
        }
    }

    private int mapModifiers(int modifiers) {
        int m = 0;
        if ((modifiers & 0x1) != 0) {
            m |= 0x1; // shift
        }
        if ((modifiers & 0x2) != 0) {
            m |= 0x2; // ctrl
        }
        if ((modifiers & 0x4) != 0) {
            m |= 0x4; // alt
        }
        return m;
    }

    /**
     * 仅辅助聚焦：CEF 原生 click 已完整派发，禁止再合成 click（否则 toggle 控件会被拨两次，像失灵）。
     * 短按左键松开时调用，帮助输入框获得 document 焦点以便后续键盘输入。
     */
    private void jsFocusOnly(int px, int py) {
        if (browser == null) {
            return;
        }
        String js = "(function(){try{"
                + "var x=" + px + ",y=" + py + ";"
                + "var el=document.elementFromPoint(x,y);if(!el)return;"
                + "var tag=(el.tagName||'').toUpperCase();"
                + "if(tag==='IFRAME'||tag==='FRAME')return;"
                + "var cur=el;"
                + "while(cur){"
                + "  var t=(cur.tagName||'').toUpperCase();"
                + "  if(t==='INPUT'||t==='TEXTAREA'||t==='SELECT'||t==='BUTTON'||t==='A'"
                + "     ||cur.isContentEditable){el=cur;break;}"
                + "  cur=cur.parentElement;}"
                + "try{if(typeof el.scrollIntoViewIfNeeded==='function')el.scrollIntoViewIfNeeded();"
                + "  else if(typeof el.scrollIntoView==='function')el.scrollIntoView({block:'nearest'});}catch(e){}"
                + "try{if(typeof el.focus==='function')el.focus({preventScroll:true});}catch(e){"
                + "  try{el.focus();}catch(e2){}}"
                + "}catch(e){}})();";
        try {
            browser.executeJavaScript(js, browser.getURL() != null ? browser.getURL() : "", 0);
        } catch (Throwable t) {
            MiningQwQMod.LOGGER.debug("[StageRemote] js focus: {}", t.getClass().getSimpleName());
        }
    }

    /** 关闭/卸载时若仍按着键，强制 release，避免 CEF 侧按钮卡住导致后续点击失灵。 */
    private void forceMouseReleaseIfDown() {
        if (!mouseDown) {
            return;
        }
        try {
            browser = StageBrowserHub.peek();
            if (browser != null) {
                browser.sendMouseMove(mouseDownPx, mouseDownPy);
                CefMouseBridge.release(browser, mouseDownPx, mouseDownPy, mouseButton);
            }
        } catch (Throwable t) {
            MiningQwQMod.LOGGER.debug("[StageRemote] force release: {}", t.getClass().getSimpleName());
        }
        mouseDown = false;
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        ensureBrowserRef();
        // 画面区优先：按下只 press，松开再 release（真实时序）
        // button 保持 MC/GLFW 编号（0左 1右 2中），由 CefMouseBridge 做 AWT 映射
        if (browser != null && inView(mouseX, mouseY)) {
            try {
                int[] p = mapToBrowserPixel(mouseX, mouseY);
                liveUrlSync.arm(System.currentTimeMillis());
                StageCefAudioBridge.get().recordUserGesture();
                focusBrowser();
                browser.sendMouseMove(p[0], p[1]);
                CefMouseBridge.press(browser, p[0], p[1], button);
                mouseDown = true;
                mouseButton = button;
                mouseDownAtMs = System.currentTimeMillis();
                mouseDownPx = p[0];
                mouseDownPy = p[1];
                if (urlField != null) {
                    urlField.setFocused(false);
                }
                setFocused(null);
                String btnName = button == 0 ? "左" : button == 1 ? "右" : button == 2 ? "中" : String.valueOf(button);
                status = "远程 " + browserPixelW + "×" + browserPixelH
                        + " · " + btnName + "键 (" + p[0] + "," + p[1] + ")";
                return true;
            } catch (Throwable t) {
                feedback("点击失败: " + t.getClass().getSimpleName());
                MiningQwQMod.LOGGER.debug("[StageRemote] click press failed: {}", t.getClass().getSimpleName());
            }
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseReleased(double mouseX, double mouseY, int button) {
        if (mouseDown) {
            ensureBrowserRef();
            if (browser != null) {
                try {
                    int[] p = inView(mouseX, mouseY)
                            ? mapToBrowserPixel(mouseX, mouseY)
                            : new int[] { mouseDownPx, mouseDownPy };
                    focusBrowser();
                    browser.sendMouseMove(p[0], p[1]);
                    // 用按下时记录的键释放，避免对调/错键导致 btnMask 卡住
                    int releaseBtn = mouseButton;
                    CefMouseBridge.release(browser, p[0], p[1], releaseBtn);
                    // 短按左键：只 focus，不再二次合成 click（避免 toggle 双拨）
                    long held = System.currentTimeMillis() - mouseDownAtMs;
                    int dist = Math.abs(p[0] - mouseDownPx) + Math.abs(p[1] - mouseDownPy);
                    if (releaseBtn == 0 && held <= CLICK_MAX_MS && dist <= CLICK_MAX_MOVE_PX) {
                        jsFocusOnly(p[0], p[1]);
                    }
                    MiningQwQMod.LOGGER.debug("[StageRemote] release btn={} at {},{} held={}ms dist={}",
                            releaseBtn, p[0], p[1], held, dist);
                } catch (Throwable t) {
                    MiningQwQMod.LOGGER.debug("[StageRemote] click release failed: {}", t.getClass().getSimpleName());
                }
            }
            mouseDown = false;
            return true;
        }
        return super.mouseReleased(mouseX, mouseY, button);
    }

    @Override
    public void mouseMoved(double mouseX, double mouseY) {
        super.mouseMoved(mouseX, mouseY);
        ensureBrowserRef();
        if (browser != null && !urlField.isFocused() && inView(mouseX, mouseY) && !mouseDown) {
            try {
                int[] p = mapToBrowserPixel(mouseX, mouseY);
                browser.sendMouseMove(p[0], p[1]);
            } catch (Throwable ignored) {
            }
        }
    }

    @Override
    public boolean mouseDragged(double mouseX, double mouseY, int button, double deltaX, double deltaY) {
        ensureBrowserRef();
        if (browser != null && mouseDown) {
            try {
                // 拖出内容区仍跟踪最后映射点（钳在内容区边界）
                double cx = Math.max(contentX0, Math.min(contentX1 - 0.001, mouseX));
                double cy = Math.max(contentY0, Math.min(contentY1 - 0.001, mouseY));
                int[] p = mapToBrowserPixel(cx, cy);
                browser.sendMouseMove(p[0], p[1]);
                return true;
            } catch (Throwable ignored) {
            }
        }
        return super.mouseDragged(mouseX, mouseY, button, deltaX, deltaY);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double horizontalAmount, double verticalAmount) {
        ensureBrowserRef();
        if (browser != null && inView(mouseX, mouseY)
                && Math.abs(verticalAmount) + Math.abs(horizontalAmount) > 1.0e-4) {
            try {
                int[] p = mapToBrowserPixel(mouseX, mouseY);
                liveUrlSync.arm(System.currentTimeMillis());
                StageCefAudioBridge.get().recordUserGesture();
                focusBrowser();
                browser.sendMouseMove(p[0], p[1]);
                double wheelY = verticalAmount;
                if (wheelY > 0) {
                    wheelY = Math.max(1.0, Math.ceil(wheelY));
                } else if (wheelY < 0) {
                    wheelY = Math.min(-1.0, Math.floor(wheelY));
                }
                if (Math.abs(wheelY) > 0) {
                    browser.sendMouseWheel(p[0], p[1], wheelY, 0);
                }
                return true;
            } catch (Throwable t) {
                MiningQwQMod.LOGGER.debug("[StageRemote] scroll: {}", t.getClass().getSimpleName());
            }
        }
        return super.mouseScrolled(mouseX, mouseY, horizontalAmount, verticalAmount);
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        // Esc：只关 GUI，绝不进页面
        if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
            close();
            return true;
        }

        if (urlField != null && urlField.isFocused()) {
            if (keyCode == GLFW.GLFW_KEY_ENTER || keyCode == GLFW.GLFW_KEY_KP_ENTER) {
                navigate(urlField.getText());
                return true;
            }
            if (getFocused() != null && getFocused().keyPressed(keyCode, scanCode, modifiers)) {
                return true;
            }
        }

        ensureBrowserRef();
        // 非地址栏：仅走 CEF 原生键通道（禁止 CEF+JS 双发，否则空格暂停等 toggle 像失灵）
        if (browser != null && (urlField == null || !urlField.isFocused())) {
            try {
                StageCefAudioBridge.get().recordUserGesture();
                liveUrlSync.arm(System.currentTimeMillis());
                focusBrowser();
                int mods = mapModifiers(modifiers);
                int vk = keyCode;
                if (vk != 0) {
                    browser.sendKeyPress(vk, scanCode, mods);
                }
                MiningQwQMod.LOGGER.debug("[StageRemote] keyPress vk={} glfw={}", vk, keyCode);
                return true;
            } catch (Throwable t) {
                MiningQwQMod.LOGGER.debug("[StageRemote] keyPress: {}", t.getClass().getSimpleName());
            }
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override
    public boolean keyReleased(int keyCode, int scanCode, int modifiers) {
        if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
            return true;
        }
        if (urlField != null && urlField.isFocused()) {
            return super.keyReleased(keyCode, scanCode, modifiers);
        }
        ensureBrowserRef();
        if (browser != null) {
            try {
                int mods = mapModifiers(modifiers);
                int vk = keyCode;
                if (vk != 0) {
                    browser.sendKeyRelease(vk, scanCode, mods);
                }
                return true;
            } catch (Throwable ignored) {
            }
        }
        return super.keyReleased(keyCode, scanCode, modifiers);
    }

    @Override
    public boolean charTyped(char chr, int modifiers) {
        if (urlField != null && urlField.isFocused()) {
            return super.charTyped(chr, modifiers);
        }
        ensureBrowserRef();
        if (browser != null && chr >= 32) {
            try {
                StageCefAudioBridge.get().recordUserGesture();
                liveUrlSync.arm(System.currentTimeMillis());
                focusBrowser();
                browser.sendKeyTyped(chr, mapModifiers(modifiers));
                return true;
            } catch (Throwable ignored) {
            }
        }
        return super.charTyped(chr, modifiers);
    }

    @Override
    public void tick() {
        super.tick();
        // 低频重申 CEF 焦点，对抗页面导航后丢焦
        long now = System.currentTimeMillis();
        if ((urlField == null || !urlField.isFocused()) && now - lastFocusNudgeMs >= FOCUS_NUDGE_MS) {
            lastFocusNudgeMs = now;
            ensureBrowserRef();
            if (browser != null) {
                focusBrowser();
            }
        }

        String live = StageBrowserHub.currentUrlOr("");
        String probedPage = com.example.audio.StageAudioResolver.parsePageUrlFromTitle(
                com.example.client.ScreenMediaProbeClient.lastProbeText());
        String syncUrl = com.example.client.LiveWebUrlSync.canonicalWatchPageUrl(
                !probedPage.isEmpty() ? probedPage : live);
        String candidate = liveUrlSync.observe(
                !syncUrl.isEmpty() ? syncUrl : live, lastSyncedUrl, now);
        if (!candidate.isEmpty()) {
            lastSyncedUrl = candidate;
            if (urlField != null && !urlField.isFocused()) {
                urlField.setText(candidate);
            }
            // Only the confirmation button publishes this draft to the venue.
        }
        reportPlaybackClock(!syncUrl.isEmpty() ? syncUrl : live);
    }

    private long lastClockAt;
    private String lastClockUrl;
    private boolean lastPlaying;

    private void reportPlaybackClock(String liveUrl) {
        if (consolePos == null) {
            return;
        }
        com.example.client.StagePlaybackDirector.arm(consolePos);
        com.example.audio.StageAudioResolver.MediaClock clock =
                com.example.audio.StageAudioResolver.parseMediaClockFromTitle(
                        com.example.client.ScreenMediaProbeClient.lastProbeText());
        String syncUrl = com.example.client.LiveWebUrlSync.canonicalWatchPageUrl(liveUrl);
        // Preview navigation and login redirects are private. Report a clock only
        // for the link already published by the server at this console.
        if (syncUrl.isEmpty() || client==null || client.world==null) return;
        var console = com.example.util.LoadedWorldAccess.getBlockEntity(
                client.world,consolePos,com.example.block.MusicConsoleBlockEntity.class);
        if (console==null || !syncUrl.equals(console.getStageScreenUrl())) return;
        long now = System.currentTimeMillis();
        boolean playing = !clock.detected() || clock.playing();
        if (now - lastClockAt < 1000 && lastPlaying == playing && java.util.Objects.equals(lastClockUrl, liveUrl)) return;
        lastClockAt = now;
        lastClockUrl = liveUrl;
        lastPlaying = playing;
        com.example.network.StagePlaybackReportPacket.send(
                consolePos,
                syncUrl,
                !clock.detected() || clock.playing(),
                clock.positionSec());
    }

    @Override
    public void close() {
        // 不断开舞台浏览器 — 巨幕继续播放；但必须交还焦点/鼠标
        forceMouseReleaseIfDown();
        CefMouseBridge.clearButtonMask(StageBrowserHub.peek());
        StageBrowserHub.setInteractiveFocus(false);
        browser = null;
        if (client != null) {
            client.setScreen(parent);
            // 若回到游戏（无 GUI），立刻重新抓鼠
            if (parent == null) {
                try {
                    client.mouse.lockCursor();
                } catch (Throwable ignored) {
                }
            }
        } else {
            super.close();
        }
    }

    @Override
    public void removed() {
        com.example.client.StagePlaybackDirector.arm(null);
        forceMouseReleaseIfDown();
        CefMouseBridge.clearButtonMask(StageBrowserHub.peek());
        StageBrowserHub.setInteractiveFocus(false);
        browser = null;
        super.removed();
        // parent 关闭链结束后若已在游戏内，补一次 lock
        try {
            MinecraftClient mc = MinecraftClient.getInstance();
            if (mc != null && mc.currentScreen == null && mc.mouse != null) {
                mc.mouse.lockCursor();
            }
        } catch (Throwable ignored) {
        }
    }

    @Override
    public boolean shouldPause() {
        return false;
    }

    @Override
    public boolean shouldCloseOnEsc() {
        return true;
    }
}
