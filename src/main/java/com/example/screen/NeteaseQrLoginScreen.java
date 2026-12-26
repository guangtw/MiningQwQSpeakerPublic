package com.example.screen;

import com.example.MiningQwQMod;
import com.example.audio.NeteaseAudioSourceConfig;
import com.example.audio.NeteaseQrLoginClient;
import com.example.audio.NeteaseQrLoginClient.QrCheckResult;
import com.example.audio.NeteaseQrLoginClient.QrSession;
import com.example.audio.NeteaseQrLoginClient.Status;
import com.example.audio.NeteaseSourceMode;
import com.example.screen.console.ConsoleTheme;
import com.example.screen.console.NeteaseQrLoginLayout;
import com.example.screen.console.NeteaseQrLoginLayout.Rect;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.client.render.RenderLayer;
import net.minecraft.client.texture.NativeImage;
import net.minecraft.client.texture.NativeImageBackedTexture;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;
import org.lwjgl.glfw.GLFW;

import java.io.ByteArrayInputStream;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 网易云扫码登录界面：生成二维码 → 轮询 → 成功写入 Cookie 并切换到账号桥接。
 */
public class NeteaseQrLoginScreen extends Screen {
    private static final Identifier QR_TEXTURE_ID = Identifier.of(MiningQwQMod.MOD_ID, "dynamic/netease_qr_login");
    private static final int POLL_INTERVAL_TICKS = 30; // 1.5s @ 20tps

    private final Screen parent;

    private ButtonWidget refreshBtn;
    private ButtonWidget backBtn;

    private String statusText = "正在生成二维码…";
    private int statusColor = ConsoleTheme.TEXT_DIM;
    private boolean success;
    private int sessionRequest;
    private boolean closed;

    private String unikey;
    private Identifier boundTextureId;
    private NativeImageBackedTexture texture;
    private int textureW;
    private int textureH;
    private int pollCooldown;
    private final AtomicBoolean checkInFlight = new AtomicBoolean(false);
    private CompletableFuture<?> activeTask;

    public NeteaseQrLoginScreen(Screen parent) {
        super(Text.literal("网易云扫码登录"));
        this.parent = parent;
    }

    @Override
    protected void init() {
        NeteaseQrLoginLayout layout = currentLayout();
        Rect refresh = layout.refreshButton();
        Rect back = layout.backButton();

        refreshBtn = ButtonWidget.builder(Text.literal("刷新二维码"), b -> startSession())
                .position(refresh.x(), refresh.y())
                .size(refresh.width(), refresh.height())
                .build();
        addDrawableChild(refreshBtn);

        backBtn = ButtonWidget.builder(Text.literal("返回"), b -> close())
                .position(back.x(), back.y())
                .size(back.width(), back.height())
                .build();
        addDrawableChild(backBtn);

        refreshBtn.active = activeTask == null || activeTask.isDone();
        if (unikey == null && !success && activeTask == null) {
            startSession();
        }
    }

    private NeteaseQrLoginLayout currentLayout() {
        return NeteaseQrLoginLayout.calculate(width, height, textureW, textureH);
    }

    private void startSession() {
        int request = ++sessionRequest;
        success = false;
        unikey = null;
        pollCooldown = 20;
        clearTexture();
        setStatus("正在生成二维码…", ConsoleTheme.TEXT_DIM);
        if (refreshBtn != null) {
            refreshBtn.active = false;
        }

        if (activeTask != null) {
            activeTask.cancel(true);
        }

        activeTask = NeteaseQrLoginClient.startSessionAsync().whenComplete((session, error) -> {
            MinecraftClient client = MinecraftClient.getInstance();
            if (client == null) {
                return;
            }
            client.execute(() -> {
                if (closed || sessionRequest != request) {
                    return;
                }
                if (refreshBtn != null) {
                    refreshBtn.active = true;
                }
                if (error != null) {
                    Throwable cause = error.getCause() != null ? error.getCause() : error;
                    setStatus("生成失败: " + cause.getMessage(), ConsoleTheme.ERROR);
                    MiningQwQMod.LOGGER.warn("[NeteaseQr] start failed", error);
                    return;
                }
                applySession(session);
            });
        });
    }

    private void applySession(QrSession session) {
        if (session == null) {
            setStatus("生成失败: 空会话", ConsoleTheme.ERROR);
            return;
        }
        this.unikey = session.unikey();
        try {
            bindQrTexture(session.pngBytes());
            setStatus("请使用网易云 App 扫码", ConsoleTheme.CYAN);
            pollCooldown = 10;
        } catch (Exception e) {
            setStatus("二维码显示失败: " + e.getMessage(), ConsoleTheme.ERROR);
            MiningQwQMod.LOGGER.warn("[NeteaseQr] texture failed", e);
        }
    }

    private void bindQrTexture(byte[] pngBytes) throws Exception {
        clearTexture();
        if (pngBytes == null || pngBytes.length == 0) {
            throw new IllegalStateException("二维码字节为空");
        }
        NativeImage image;
        try (ByteArrayInputStream in = new ByteArrayInputStream(pngBytes)) {
            image = NativeImage.read(in);
        }
        textureW = image.getWidth();
        textureH = image.getHeight();
        texture = new NativeImageBackedTexture(image);
        // 最近邻采样：二维码是像素块，线性过滤会像「高斯糊」
        try {
            texture.setFilter(false, false);
        } catch (Throwable ignored) {
        }
        MinecraftClient.getInstance().getTextureManager().registerTexture(QR_TEXTURE_ID, texture);
        boundTextureId = QR_TEXTURE_ID;
        try {
            texture.setFilter(false, false);
        } catch (Throwable ignored) {
        }
    }

    private void clearTexture() {
        if (boundTextureId != null && client != null) {
            try {
                client.getTextureManager().destroyTexture(boundTextureId);
            } catch (Exception ignored) {
            }
        } else if (texture != null) {
            try {
                texture.close();
            } catch (Exception ignored) {
            }
        }
        texture = null;
        boundTextureId = null;
        textureW = 0;
        textureH = 0;
    }

    @Override
    public void tick() {
        super.tick();
        if (closed || success || unikey == null || unikey.isBlank()) {
            return;
        }
        if (pollCooldown > 0) {
            pollCooldown--;
            return;
        }
        pollCooldown = POLL_INTERVAL_TICKS;
        if (!checkInFlight.compareAndSet(false, true)) {
            return;
        }
        final String key = unikey;
        NeteaseQrLoginClient.checkAsync(key).whenComplete((result, error) -> {
            MinecraftClient mc = MinecraftClient.getInstance();
            if (mc == null) {
                checkInFlight.set(false);
                return;
            }
            mc.execute(() -> {
                checkInFlight.set(false);
                if (closed || success) {
                    return;
                }
                // 已刷新成新 key 则忽略旧结果
                if (unikey == null || !unikey.equals(key)) {
                    return;
                }
                if (error != null) {
                    setStatus("检查失败: " + error.getMessage(), ConsoleTheme.WARN);
                    return;
                }
                handleCheckResult(result);
            });
        });
    }

    private void handleCheckResult(QrCheckResult result) {
        if (result == null) {
            return;
        }
        Status st = result.status();
        if (st == Status.WAITING) {
            setStatus("等待扫码…", ConsoleTheme.TEXT_DIM);
            return;
        }
        if (st == Status.SCANNED) {
            setStatus("已扫码，请在手机上确认登录", ConsoleTheme.WARN);
            return;
        }
        if (st == Status.EXPIRED) {
            setStatus("二维码已过期，请点击刷新", ConsoleTheme.ERROR);
            unikey = null;
            return;
        }
        if (st == Status.SUCCESS && result.isSuccess()) {
            onLoginSuccess(result);
            return;
        }
        if (st == Status.SUCCESS) {
            setStatus(result.message() != null ? result.message() : "登录成功但 Cookie 无效", ConsoleTheme.ERROR);
            return;
        }
        setStatus(result.message() != null ? result.message() : "未知状态", ConsoleTheme.WARN);
    }

    private void onLoginSuccess(QrCheckResult result) {
        success = true;
        unikey = null;

        NeteaseAudioSourceConfig config = NeteaseAudioSourceConfig.get().copy();
        config.setMode(NeteaseSourceMode.ACCOUNT_BRIDGE);
        config.setCookie(result.cookieHeader());
        NeteaseAudioSourceConfig.save(config);

        String who = result.nickname() != null && !result.nickname().isBlank()
                ? result.nickname()
                : "网易云账号";
        setStatus("登录成功（" + who + "），已切换到账号桥接", ConsoleTheme.ACCENT);
        MiningQwQMod.LOGGER.info("[NeteaseQr] Login success, cookie length={}",
                result.cookieHeader() != null ? result.cookieHeader().length() : 0);
        com.example.audio.NeteaseAccountProfile.refreshAsyncIfNeeded(true);
    }

    private void setStatus(String text, int color) {
        this.statusText = text != null ? text : "";
        this.statusColor = color;
    }

    @Override
    public void close() {
        closed = true;
        if (activeTask != null) {
            activeTask.cancel(true);
        }
        clearTexture();
        if (client != null) {
            client.setScreen(parent);
        }
    }

    @Override
    public void removed() {
        closed = true;
        clearTexture();
        super.removed();
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
            close();
            return true;
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    /**
     * 禁止原版菜单高斯模糊。
     * 1.21 的 {@link Screen#renderBackground} 会 {@code applyBlur()}：若先画二维码/文字再
     * 走 super.render→renderBackground，会把整层 GUI 糊成「罩了一层毛玻璃」。
     */
    @Override
    public void renderBackground(DrawContext context, int mouseX, int mouseY, float delta) {
        context.fill(0, 0, width, height, 0xFF0D1117);
    }

    @Override
    protected void applyBlur() {
        // no-op：二维码与说明文字必须保持锐利
    }

    @Override
    public void render(DrawContext context, int mouseX, int mouseY, float delta) {
        // 不调用会 blur 的 renderBackground 链；纯色底 + 面板
        context.fill(0, 0, width, height, 0xFF0D1117);

        NeteaseQrLoginLayout layout = currentLayout();
        Rect panel = layout.panel();
        Rect qr = layout.qr();

        ConsoleTheme.window(context, panel.x(), panel.y(), panel.width(), panel.height());

        context.drawCenteredTextWithShadow(textRenderer, title, width / 2, panel.y() + 10, ConsoleTheme.TEXT);
        context.drawCenteredTextWithShadow(textRenderer,
                Text.literal("网易账号登录 · 使用网易云音乐 App 扫码"),
                width / 2, panel.y() + 26, ConsoleTheme.TEXT_DIM);

        context.fill(qr.x() - 6, qr.y() - 6, qr.right() + 6, qr.bottom() + 6, 0xFFFFFFFF);

        if (boundTextureId != null && texture != null && textureW > 0 && textureH > 0) {
            try {
                texture.setFilter(false, false);
            } catch (Throwable ignored) {
            }
            // textureWidth/Height = 贴图真实像素；width/height = 屏幕绘制区域
            context.drawTexture(RenderLayer::getGuiTextured, boundTextureId,
                    qr.x(), qr.y(), 0f, 0f, qr.width(), qr.height(), textureW, textureH, textureW, textureH);
        } else {
            context.drawCenteredTextWithShadow(textRenderer, Text.literal("…"),
                    width / 2, qr.y() + qr.height() / 2 - 4, ConsoleTheme.TEXT_MUTED);
        }

        context.drawCenteredTextWithShadow(textRenderer, Text.literal(statusText),
                width / 2, layout.statusY(), statusColor);

        context.drawCenteredTextWithShadow(textRenderer,
                Text.literal("成功后自动写入 Cookie 并启用「账号桥接」"),
                width / 2, layout.hintY(), ConsoleTheme.TEXT_DIM);

        if (success) {
            context.drawCenteredTextWithShadow(textRenderer,
                    Text.literal("可以点击返回继续使用"),
                    width / 2, layout.successY(), ConsoleTheme.ACCENT);
        }

        // 只渲染子控件，避免 Screen.render → renderBackground → applyBlur 再次糊化
        for (var child : this.children()) {
            if (child instanceof net.minecraft.client.gui.Drawable drawable) {
                drawable.render(context, mouseX, mouseY, delta);
            }
        }
    }

    @Override
    public boolean shouldPause() {
        return false;
    }
}
