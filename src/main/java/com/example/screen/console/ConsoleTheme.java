package com.example.screen.console;

import net.minecraft.client.font.TextRenderer;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.text.Text;

/**
 * MiningQwQ 控制台统一视觉语言：深色舞台 + 青绿强调，贴近音响/音源双路径功能。
 */
public final class ConsoleTheme {
    private ConsoleTheme() {
    }

    // 布局
    public static final int WINDOW_W = 720;
    public static final int WINDOW_H = 420;
    public static final int SIDEBAR_W = 96;
    public static final int PAD = 10;

    // 色彩
    public static final int SCRIM = 0xE0080A0F;
    public static final int BG = 0xFF111113;
    public static final int BG_ELEVATED = 0xFF19191D;
    public static final int PANEL = 0xFF202024;
    public static final int BORDER = 0xFF35353B;
    public static final int BORDER_SOFT = 0xFF29292E;
    public static final int TEXT = 0xFFF5F5F7;
    public static final int TEXT_DIM = 0xFFA7A7AE;
    public static final int TEXT_MUTED = 0xFF77777F;
    public static final int ACCENT = 0xFF4A9EFF;
    public static final int ACCENT_SOFT = 0x334A9EFF;
    public static final int CYAN = 0xFF63B3FF;
    public static final int CYAN_FILL = 0xFF398BEB;
    public static final int FAVORITE = 0xFFFF375F;
    public static final int WARN = 0xFFD29922;
    public static final int ERROR = 0xFFF85149;
    public static final int PATH_REMOTE = 0xFFA371F7; // 中转紫
    public static final int PATH_DIRECT = 0xFF3FB950; // 直连绿
    public static final int SIDEBAR = 0xFF17171A;
    public static final int PROGRESS_BG = 0xFF3A3A40;
    public static final int PROGRESS_FILL = 0xFF4A9EFF;
    public static final int PLAYER_BUTTON = 0xFF25252B;
    public static final int PLAYER_BUTTON_HOVER = 0xFF34343C;
    public static final int PLAYER_BUTTON_DISABLED = 0xFF1E1E22;
    public static final int PLAYER_PRIMARY = 0xFF398BEB;
    public static final int PLAYER_PRIMARY_HOVER = 0xFF4A9EFF;
    public static final int ROW_SELECTED = 0x444A9EFF;

    public static void fillScrim(DrawContext ctx, int width, int height) {
        ctx.fill(0, 0, width, height, SCRIM);
    }

    public static void panel(DrawContext ctx, int x, int y, int w, int h) {
        ctx.fill(x, y, x + w, y + h, PANEL);
        ctx.drawBorder(x, y, w, h, BORDER);
    }

    public static void window(DrawContext ctx, int x, int y, int w, int h) {
        ctx.fill(x, y, x + w, y + h, BG);
        ctx.drawBorder(x, y, w, h, BORDER);
        // 顶栏强调线
        ctx.fill(x, y, x + w, y + 2, CYAN_FILL);
    }

    public static void label(DrawContext ctx, TextRenderer tr, String text, int x, int y, int color) {
        ctx.drawText(tr, Text.literal(text), x, y, color, false);
    }

    public static void badge(DrawContext ctx, TextRenderer tr, String text, int x, int y, int bg, int fg) {
        int tw = tr.getWidth(text);
        ctx.fill(x, y, x + tw + 10, y + 12, bg);
        ctx.drawText(tr, Text.literal(text), x + 5, y + 2, fg, false);
    }
}
